package com.smartscanner.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.View
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/** Engine-free transport. Controls run on main; frames and cleanup share one worker. */
class CameraCaptureController(
    context: Context,
    private val options: CaptureOptions = CaptureOptions(),
    private val shouldAnalyze: () -> Boolean = { true },
    private val onFrame: (CameraFrame) -> Unit = {},
    private val onError: (Throwable) -> Unit = {},
    private val onReady: (Boolean) -> Unit = {},
    private val onInvalidated: () -> Unit = {},
    private val releaseOnWorker: () -> Unit = {},
) : Closeable {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val executor = ContextCompat.getMainExecutor(app)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "smartscanner-capture") }
    private val epoch = CaptureEpoch()
    private val viewport = CaptureViewport()
    private var layoutRebind: Runnable? = null
    private var awaitingLayout: Long? = null

    @Volatile private var geometryReady = false
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var capture: ImageCapture? = null
    private var owner: LifecycleOwner? = null
    private var view: PreviewView? = null

    @Volatile private var closed = false

    @Volatile var viewWidth = 0
        private set

    @Volatile var viewHeight = 0
        private set

    @Volatile private var bindVersion = 0L
    private var lastFrame = Long.MIN_VALUE
    private var lastDiagnostic = Long.MIN_VALUE
    private var torch = false
    private var ready = false
    @Volatile private var startup: CaptureStartupTrace? = null
    private var pending: (() -> Unit)? = null
    private val layout =
        View.OnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            layoutChanged(r - l, b - t)
        }
    private val stream = Observer<PreviewView.StreamState> {
        if (it == PreviewView.StreamState.STREAMING) startup?.mark("preview_streaming")
        updateReady()
    }
    private val observer =
        LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> invalidate()
                Lifecycle.Event.ON_DESTROY -> close()
                else -> Unit
            }
            updateReady()
        }

    private fun layoutChanged(
        width: Int,
        height: Int,
    ) {
        if (viewWidth == width && viewHeight == height) {
            // A requested layout can finish without changing the last measured dimensions.
            if (camera == null) bindWhenReady(bindVersion)
            return
        }
        viewWidth = width
        viewHeight = height
        geometryReady = camera != null && viewport.matches(width, height)
        cancelLayoutRebind()
        val token = bindVersion
        invalidate()
        if (!bound(token)) return
        updateReady()
        if (!bound(token) || width <= 0 || height <= 0) return
        if (camera == null) {
            bindWhenReady(token)
            return
        }
        if (geometryReady) return
        val currentOwner = owner ?: return
        val currentView = view ?: return
        val rebind =
            Runnable {
                layoutRebind = null
                if (bound(token) && this.owner === currentOwner && view === currentView &&
                    viewWidth > 0 && viewHeight > 0 && !viewport.matches(viewWidth, viewHeight)
                ) {
                    bind(currentOwner, currentView)
                }
            }
        layoutRebind = rebind
        main.postDelayed(rebind, LAYOUT_SETTLE_MILLIS)
    }

    private fun cancelLayoutRebind() {
        layoutRebind?.let { main.removeCallbacks(it) }
        layoutRebind = null
    }

    fun bind(
        owner: LifecycleOwner,
        view: PreviewView,
    ) {
        checkMain()
        check(!closed)
        require(owner.lifecycle.currentState != Lifecycle.State.DESTROYED)
        // Repeated host updates must not tear down an already bound (or pending) session.
        // A changed aspect still takes the layout rebind path so photo/analysis crops stay aligned.
        if (this.owner === owner && this.view === view &&
            (camera == null || viewport.matches(view.width, view.height))
        ) return
        stop()
        check(!closed)
        startup = CaptureStartupTrace().also { it.mark("bind_requested") }
        this.owner = owner
        this.view = view
        viewWidth = view.width
        viewHeight = view.height
        owner.lifecycle.addObserver(observer)
        view.addOnLayoutChangeListener(layout)
        view.previewStreamState.observe(owner, stream)
        val token = ++bindVersion
        val future = ProcessCameraProvider.getInstance(app)
        future.addListener({
            if (!bound(token)) return@addListener
            try {
                provider = future.get()
                startup?.mark("provider_ready")
                awaitingLayout = token
                view.doOnLayout { bindWhenReady(token) }
            } catch (error: Exception) {
                bindingFailed(error)
            }
        }, executor)
    }

    private fun bindWhenReady(token: Long) {
        if (!bound(token) || awaitingLayout != token) return
        val currentOwner = owner ?: return
        val currentView = view ?: return
        // A completed layout can still be zero-sized. Keep the persistent listener until valid.
        if (!currentView.isLaidOut || currentView.isLayoutRequested || currentView.width <= 0 || currentView.height <= 0) return
        awaitingLayout = null
        startup?.mark("layout_ready")
        try {
            bindLaidOut(currentOwner, currentView, token)
        } catch (error: Exception) {
            bindingFailed(error)
        }
    }

    private fun bindLaidOut(
        owner: LifecycleOwner,
        view: PreviewView,
        token: Long,
    ) {
        val rotation = view.display?.rotation ?: Surface.ROTATION_0
        startup?.mark("session_configuring")
        val selector = CameraSelector.Builder().requireLensFacing(options.lensFacing).build()
        val cameraProvider = checkNotNull(provider)
        val info = selector.filter(cameraProvider.availableCameraInfos).first()
        val policy = ScannerResolutionPolicy(view.width, view.height, info.getSensorRotationDegrees(rotation))
        val pr =
            Preview
                .Builder()
                .setResolutionSelector(scannerResolutionSelector(policy, policy.previewPixels))
                .setTargetRotation(rotation)
                .build()
                .also { it.setSurfaceProvider(view.surfaceProvider) }
        preview = pr
        val analyzer =
            if (options.analysisEnabled) {
                ImageAnalysis
                    .Builder()
                    .setResolutionSelector(scannerResolutionSelector(policy, options.analysisTargetPixels))
                    .setTargetRotation(rotation)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
            } else {
                null
            }
        analysis = analyzer
        analyzer?.setAnalyzer(worker) { image -> analyze(image, token) }
        capture =
            if (options.stillPhotos) {
                ImageCapture
                    .Builder()
                    .setTargetRotation(rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(photoResolutionSelector(policy, options.photoSizeLimit))
                    .build()
            } else {
                null
            }
        camera =
            cameraProvider.bindToLifecycle(
                owner,
                selector,
                scannerUseCaseGroup(view, *listOfNotNull(pr, analyzer, capture).toTypedArray()),
            )
        viewport.bound(view.width, view.height)
        startup?.mark("session_bound")
        geometryReady = true
        camera?.cameraInfo?.zoomState?.value?.let { zoom ->
            camera?.cameraControl?.setZoomRatio(1f.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
        }
        setTorch(torch)
        updateReady()
        Log.i("ScannerGeometry", "view=${view.width}x${view.height} preferredAspect=${policy.preferredAspectRatio}")
        listOf("Preview" to preview?.resolutionInfo, "Analysis" to analysis?.resolutionInfo, "Photo" to capture?.resolutionInfo)
            .forEach { (name, resolution) ->
                resolution?.let {
                    Log.i(
                        "ScannerGeometry",
                        "$name size=${it.resolution} crop=${it.cropRect} rotation=${it.rotationDegrees}",
                    )
                }
            }
    }

    private fun analyze(
        image: ImageProxy,
        bind: Long,
    ) {
        var bitmap: Bitmap? = null
        val ticket = epoch.ticket()
        val startup = this.startup
        try {
            if (!bound(bind) || !geometryReady || !epoch.canAnalyze(ticket) || !shouldAnalyze()) return
            val now = SystemClock.elapsedRealtime()
            if (lastFrame != Long.MIN_VALUE && now - lastFrame < options.analysisIntervalMillis) return
            lastFrame = now
            startup?.mark("first_analysis_frame")
            val started = SystemClock.elapsedRealtimeNanos()
            bitmap = uprightScannerFrame(image)
            val converted = SystemClock.elapsedRealtimeNanos()
            if (!bound(bind) || !geometryReady || !epoch.canAnalyze(ticket)) return
            onFrame(CameraFrame(bitmap, image.imageInfo.timestamp, ticket))
            startup?.mark("first_frame_processed")
            if (Log.isLoggable("ScannerCapture", Log.DEBUG) &&
                (lastDiagnostic == Long.MIN_VALUE || now - lastDiagnostic >= 2000)
            ) {
                lastDiagnostic = now
                Log.d(
                    "ScannerCapture",
                    "size=${bitmap.width}x${bitmap.height} stride=${image.planes.first().rowStride} " +
                        "rotation=${image.imageInfo.rotationDegrees} convertMs=${(converted - started) / 1000000} " +
                        "clientMs=${(SystemClock.elapsedRealtimeNanos() - converted) / 1000000}",
                )
            }
        } catch (error: Exception) {
            postIfCurrent(ticket) { onError(error) }
        } catch (error: LinkageError) {
            postIfCurrent(ticket) { onError(error) }
        } finally {
            bitmap?.recycle()
            image.close()
        }
    }

    fun ticket(): Long = epoch.ticket()

    fun postIfCurrent(
        ticket: Long,
        action: () -> Unit,
    ) {
        main.post {
            if (epoch.accepts(ticket) && owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true) action()
        }
    }

    fun execute(work: () -> Unit) {
        checkMain()
        if (!closed) worker.execute(work)
    }

    fun invalidate() {
        checkMain()
        if (closed) return
        epoch.invalidate()
        val cancel = pending
        pending = null
        val ticket = epoch.ticket()
        worker.execute {
            try {
                onInvalidated()
                lastFrame = Long.MIN_VALUE
                epoch.cleaned(ticket)
            } catch (error: Exception) {
                postIfCurrent(ticket) { onError(error) }
            } catch (error: LinkageError) {
                postIfCurrent(ticket) { onError(error) }
            }
        }
        cancel?.invoke()
    }

    fun setTargetRotation(rotation: Int) {
        checkMain()
        require(rotation in Surface.ROTATION_0..Surface.ROTATION_270)
        invalidate()
        preview?.targetRotation = rotation
        analysis?.targetRotation = rotation
        capture?.targetRotation = rotation
    }

    fun setTorch(enabled: Boolean) {
        checkMain()
        torch = enabled
        val ticket = epoch.ticket()
        camera?.cameraControl?.enableTorch(enabled)?.let { future ->
            future.addListener({
                try {
                    future.get()
                } catch (error: Exception) {
                    postIfCurrent(ticket) { onError(error) }
                }
            }, executor)
        }
    }

    fun hasTorch() = camera?.cameraInfo?.hasFlashUnit() == true

    /** One still in flight. Explicit failure, never timeout-to-success fallback. */
    fun takePhoto(
        onPhoto: (CapturedPhoto?) -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        checkMain()
        val useCase = capture
        if (closed || !geometryReady || camera == null || useCase == null || pending != null) {
            onPhoto(null)
            return
        }
        val ticket = epoch.ticket()
        val request =
            CaptureRequest<CapturedPhoto>(
                valid = { canDeliverPhoto(ticket) },
                release = { it.close() },
                success = {
                    pending = null
                    onPhoto(it)
                },
                failure = {
                    pending = null
                    onPhoto(null)
                },
                cancelled = {
                    pending = null
                    onCancelled()
                },
            )
        pending = { request.cancel() }
        try {
            // Admit callbacks on main so close() cannot shut down the worker between the check and enqueue.
            useCase.takePicture(
                executor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        if (closed) {
                            image.close()
                            return
                        }
                        worker.execute {
                            val photo =
                                try {
                                    if (epoch.accepts(ticket)) {
                                        CapturedPhoto(uprightScannerStill(image, options.photoSizeLimit), System.currentTimeMillis())
                                    } else {
                                        null
                                    }
                                } catch (_: Exception) {
                                    null
                                } finally {
                                    image.close()
                                }
                            main.post { request.complete(photo) }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        request.complete(null)
                    }
                },
            )
        } catch (_: Exception) {
            request.complete(null)
        }
    }

    /** Direct CameraX JPEG save. The app never decodes or re-encodes this file. */
    fun savePhoto(
        target: File,
        onSaved: () -> Unit,
        onFailed: () -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        checkMain()
        val useCase = capture
        if (closed || !geometryReady || camera == null || useCase == null || pending != null) {
            onFailed()
            return
        }
        val staged =
            try {
                File.createTempFile("smartscanner-", ".jpg", target.absoluteFile.parentFile)
            } catch (_: Exception) {
                onFailed()
                return
            }
        val ticket = epoch.ticket()
        val request =
            CaptureRequest<File>(
                valid = { canDeliverPhoto(ticket) },
                release = { it.delete() },
                success = {
                    pending = null
                    if (it.renameTo(target)) {
                        onSaved()
                    } else {
                        it.delete()
                        onFailed()
                    }
                },
                failure = {
                    pending = null
                    staged.delete()
                    onFailed()
                },
                cancelled = {
                    pending = null
                    staged.delete()
                    onCancelled()
                },
            )
        pending = { request.cancel() }
        try {
            useCase.takePicture(
                ImageCapture.OutputFileOptions.Builder(staged).build(),
                executor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        request.complete(staged)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        staged.delete()
                        request.complete(null)
                    }
                },
            )
        } catch (_: Exception) {
            staged.delete()
            request.complete(null)
        }
    }

    fun savePhoto(
        output: PhotoOutput,
        onSaved: () -> Unit,
        onFailed: () -> Unit,
        onCancelled: () -> Unit = {},
    ) {
        val discard = {
            runCatching { output.discard() }
            Unit
        }
        takePhoto(onPhoto = { photo ->
            if (photo == null) {
                discard()
                onFailed()
            } else {
                val ticket = epoch.ticket()
                val request =
                    CaptureRequest<Boolean>(
                        valid = { canDeliverPhoto(ticket) },
                        release = { discard() },
                        success = {
                            pending = null
                            onSaved()
                        },
                        failure = {
                            pending = null
                            discard()
                            onFailed()
                        },
                        cancelled = {
                            pending = null
                            discard()
                            onCancelled()
                        },
                    )
                pending = { request.cancel() }
                worker.execute {
                    val saved =
                        try {
                            if (!epoch.accepts(ticket)) {
                                null
                            } else {
                                checkNotNull(output.open()).use { check(photo.bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                                true
                            }
                        } catch (_: Exception) {
                            null
                        } finally {
                            photo.close()
                            if (!epoch.accepts(ticket)) discard()
                        }
                    main.post { request.complete(saved) }
                }
            }
        }, onCancelled = {
            discard()
            onCancelled()
        })
    }

    fun stop() {
        checkMain()
        if (closed) return
        bindVersion++
        awaitingLayout = null
        cancelLayoutRebind()
        geometryReady = false
        viewport.clear()
        invalidate()
        analysis?.clearAnalyzer()
        val useCases = listOfNotNull(preview, analysis, capture)
        if (useCases.isNotEmpty()) provider?.unbind(*useCases.toTypedArray())
        preview = null
        analysis = null
        capture = null
        camera = null
        view?.previewStreamState?.removeObserver(stream)
        view?.removeOnLayoutChangeListener(layout)
        view = null
        owner?.lifecycle?.removeObserver(observer)
        owner = null
        startup = null
        updateReady()
    }

    override fun close() {
        checkMain()
        if (closed) return
        stop()
        if (closed) return // A cancellation callback may have closed the controller reentrantly.
        closed = true
        epoch.close()
        worker.execute(releaseOnWorker)
        worker.shutdown()
        provider = null
    }

    private fun canDeliverPhoto(ticket: Long) =
        geometryReady && epoch.accepts(ticket) && owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true

    private fun updateReady() {
        val next =
            !closed && geometryReady && owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true &&
                view?.previewStreamState?.value == PreviewView.StreamState.STREAMING
        if (ready != next) {
            ready = next
            onReady(next)
        }
    }

    private fun bindingFailed(error: Throwable) {
        stop()
        onError(error)
    }

    private fun bound(token: Long) = !closed && bindVersion == token

    private companion object {
        const val LAYOUT_SETTLE_MILLIS = 150L
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "Call camera methods on main" }
}
