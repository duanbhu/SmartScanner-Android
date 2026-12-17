package com.smartscanner.capture

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import com.google.common.util.concurrent.ListenableFuture
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Real controller and layout listeners, with only Android services and the CameraX bind boundary mocked. */
class CameraCaptureLayoutTest {
    private var subject: CameraCaptureController? = null

    @After fun release() {
        subject?.close()
        subject = null
        unmockkAll()
    }

    @Test fun completedZeroLayoutWaitsAndBindsOnceWhenPositive() {
        val fixture = fixture()
        val view = PreviewState()
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        assertTrue(fixture.bindings.isEmpty())
        assertTrue(fixture.errors.isEmpty())
        view.layout(1080, 2400)
        view.layout(1080, 2400)
        assertEquals(listOf(view.view), fixture.bindings)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun zeroFirstLayoutDoesNotConsumeThePendingBind() {
        val fixture = fixture()
        val view = PreviewState(laidOut = false)
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        view.layout(0, 0)
        assertTrue(fixture.bindings.isEmpty())
        assertTrue(fixture.errors.isEmpty())
        view.layout(900, 1600)
        assertEquals(listOf(view.view), fixture.bindings)
    }

    @Test fun requestedLayoutCanFinishWithUnchangedPositiveDimensions() {
        val fixture = fixture()
        val view = PreviewState()
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        view.layout(1080, 2400, requested = true)
        assertTrue(fixture.bindings.isEmpty())
        view.layout(1080, 2400)
        assertEquals(listOf(view.view), fixture.bindings)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun positiveLayoutBeforeProviderCompletionStillBindsOnce() {
        val fixture = fixture()
        val view = PreviewState()
        fixture.controller.bind(fixture.owner, view.view)
        view.layout(1080, 2400)
        assertTrue(fixture.bindings.isEmpty())
        fixture.providerReady()
        assertEquals(listOf(view.view), fixture.bindings)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun stopCancelsPendingZeroLayoutBind() {
        val fixture = fixture()
        val view = PreviewState(laidOut = false)
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        fixture.controller.stop()
        // The one-shot doOnLayout callback may still arrive after the persistent listener is removed.
        view.layout(1080, 2400)
        assertTrue(fixture.bindings.isEmpty())
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun closeCancelsPendingZeroLayoutBind() {
        val fixture = fixture()
        val view = PreviewState(laidOut = false)
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        fixture.controller.close()
        view.layout(1080, 2400)
        assertTrue(fixture.bindings.isEmpty())
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun rebindIgnoresOldViewsDelayedLayoutCallback() {
        val fixture = fixture()
        val old = PreviewState(laidOut = false)
        fixture.controller.bind(fixture.owner, old.view)
        fixture.providerReady()
        val current = PreviewState()
        fixture.controller.bind(fixture.owner, current.view)
        old.layout(1080, 2400)
        assertTrue(fixture.bindings.isEmpty())
        current.layout(1080, 1800)
        assertEquals(listOf(current.view), fixture.bindings)
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun stoppingBeforeProviderCompletionCannotReviveWaitingBind() {
        val fixture = fixture()
        val view = PreviewState()
        fixture.controller.bind(fixture.owner, view.view)
        fixture.controller.stop()
        view.layout(1080, 2400)
        fixture.providerReady()
        assertTrue(fixture.bindings.isEmpty())
        assertTrue(fixture.errors.isEmpty())
    }

    @Test fun repeatedBindForSameOwnerAndViewKeepsPendingProviderAndLayout() {
        val fixture = fixture()
        val view = PreviewState(laidOut = false)
        fixture.controller.bind(fixture.owner, view.view)
        fixture.controller.bind(fixture.owner, view.view)
        fixture.providerReady()
        fixture.controller.bind(fixture.owner, view.view)
        view.layout(1080, 2400)
        assertEquals(listOf(view.view), fixture.bindings)
        assertTrue(fixture.errors.isEmpty())
    }

    private fun fixture(): Fixture {
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        val looper = mockk<Looper>()
        mockkStatic(Looper::class, ContextCompat::class)
        every { Looper.getMainLooper() } returns looper
        every { Looper.myLooper() } returns looper
        every { ContextCompat.getMainExecutor(any()) } returns Executor { it.run() }
        mockkConstructor(Handler::class)
        every { anyConstructed<Handler>().post(any()) } answers {
            firstArg<Runnable>().run()
            true
        }
        val future = ProviderFuture()
        mockkObject(ProcessCameraProvider.Companion)
        every { ProcessCameraProvider.getInstance(any()) } returns future
        val owner = mockk<LifecycleOwner>()
        val lifecycle = mockk<Lifecycle>(relaxed = true)
        every { owner.lifecycle } returns lifecycle
        every { lifecycle.currentState } returns Lifecycle.State.RESUMED
        val errors = mutableListOf<Throwable>()
        val bindings = mutableListOf<PreviewView>()
        mockkConstructor(CameraCaptureController::class, recordPrivateCalls = true)
        every { anyConstructed<CameraCaptureController>()["bindLaidOut"](any<LifecycleOwner>(), any<PreviewView>(), any<Long>()) } answers {
            val view = secondArg<PreviewView>()
            check(view.width > 0 && view.height > 0) { "Zero-sized camera binding" }
            bindings.add(view)
            Unit
        }
        val controller = CameraCaptureController(context, onError = { errors.add(it) })
        subject = controller
        return Fixture(controller, owner, future, bindings, errors)
    }

    private class Fixture(
        val controller: CameraCaptureController,
        val owner: LifecycleOwner,
        val future: ProviderFuture,
        val bindings: List<PreviewView>,
        val errors: List<Throwable>,
    ) {
        fun providerReady() {
            future.complete(mockk(relaxed = true))
        }
    }

    private class ProviderFuture : ListenableFuture<ProcessCameraProvider> {
        private val future = CompletableFuture<ProcessCameraProvider>()

        fun complete(provider: ProcessCameraProvider) {
            future.complete(provider)
        }

        override fun addListener(
            listener: Runnable,
            executor: Executor,
        ) {
            future.whenComplete { _, _ -> executor.execute(listener) }
        }

        override fun cancel(mayInterruptIfRunning: Boolean) = future.cancel(mayInterruptIfRunning)

        override fun isCancelled() = future.isCancelled

        override fun isDone() = future.isDone

        override fun get(): ProcessCameraProvider = future.get()

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): ProcessCameraProvider = future.get(timeout, unit)
    }

    private class PreviewState(
        private var width: Int = 0,
        private var height: Int = 0,
        private var laidOut: Boolean = true,
    ) {
        val view = mockk<PreviewView>(relaxed = true)
        private val listeners = mutableListOf<View.OnLayoutChangeListener>()
        private var layoutRequested = false

        init {
            every { view.width } answers { width }
            every { view.height } answers { height }
            every { view.isLaidOut } answers { laidOut }
            every { view.isLayoutRequested } answers { layoutRequested }
            every { view.previewStreamState } returns mockk<LiveData<PreviewView.StreamState>>(relaxed = true)
            every { view.addOnLayoutChangeListener(any()) } answers {
                listeners.add(firstArg())
                Unit
            }
            every { view.removeOnLayoutChangeListener(any()) } answers {
                listeners.remove(firstArg())
                Unit
            }
        }

        fun layout(
            width: Int,
            height: Int,
            requested: Boolean = false,
        ) {
            val oldWidth = this.width
            val oldHeight = this.height
            this.width = width
            this.height = height
            laidOut = true
            layoutRequested = requested
            listeners.toList().forEach { it.onLayoutChange(view, 0, 0, width, height, 0, 0, oldWidth, oldHeight) }
        }
    }
}
