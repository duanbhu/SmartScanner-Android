package com.smartscanner.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Size
import android.util.Log
import android.view.MotionEvent
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.TimeUnit
import com.smartscanner.capture.ScannerResolutionPolicy
import com.smartscanner.capture.scannerResolutionSelector

/** One controller per attached view. The retained ScanSession owns no UI references. */
@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
class CameraController(private val context:Context,private val preview:PreviewView,private val owner:LifecycleOwner,private val session:ScanSession):DefaultLifecycleObserver,AutoCloseable {
 var normalizedROI=RectF(.06f,.32f,.94f,.44f)
 private var provider:ProcessCameraProvider?=null
 private var analysis:ImageAnalysis?=null
 private var previewUseCase:Preview?=null
 private var imageCapture:ImageCapture?=null
 private var camera:Camera?=null
 private var closed=false
 private var bindGeneration=0L
 private var sensorRealtime=false
 private var timestampOffset:Double?=null
 private val executor=ContextCompat.getMainExecutor(context)
 private val inputChanged:()->Unit={refreshViewport()}
 init {
  preview.scaleType=PreviewView.ScaleType.FILL_CENTER;preview.implementationMode=PreviewView.ImplementationMode.COMPATIBLE
  preview.setOnTouchListener{view,event->
   if(!session.isCodeOnly||closed)false else {
    if(event.action==MotionEvent.ACTION_UP){view.performClick();focus(event.x,event.y)}
    true
   }
  }
  session.cameraInputChanged=inputChanged
  owner.lifecycle.addObserver(this)
 }
 override fun onStart(owner:LifecycleOwner){session.foreground(true);bind()}
 override fun onStop(owner:LifecycleOwner){session.foreground(false);unbind()}
 override fun onDestroy(owner:LifecycleOwner){close()}
 private fun bind() {
  if(closed||analysis!=null)return
  val generation=++bindGeneration
  val future=ProcessCameraProvider.getInstance(context)
  future.addListener({
   if(closed||generation!=bindGeneration||!owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))return@addListener
   try {
    val p=future.get();provider=p
    preview.doOnLayout {
     if(closed||generation!=bindGeneration)return@doOnLayout
     val viewport=preview.viewPort?:return@doOnLayout
     val rotation=preview.display.rotation
     val codeOnly=session.isCodeOnly
     val directY=session.usesDirectLuminance
     val previewBuilder=Preview.Builder().setTargetRotation(rotation)
     val analysisBuilder=ImageAnalysis.Builder().setTargetRotation(rotation)
     if(codeOnly){
      val info=CameraSelector.DEFAULT_BACK_CAMERA.filter(p.availableCameraInfos).first()
      val policy=ScannerResolutionPolicy(preview.width,preview.height,info.getSensorRotationDegrees(rotation))
      previewBuilder.setResolutionSelector(scannerResolutionSelector(policy,1920L*1080))
      analysisBuilder.setResolutionSelector(scannerResolutionSelector(policy,1920L*1080))
     }else if(session.adaptivePhone){
      // 以传感器方向选取 16:9，保留低分辨率回退，避免竖屏协商到超大正方形帧。
      val selector=ResolutionSelector.Builder()
       .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
       .setResolutionStrategy(ResolutionStrategy(Size(1920,1080),ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
       .build()
      previewBuilder.setResolutionSelector(selector)
      analysisBuilder.setResolutionSelector(selector)
     }else{previewBuilder.setTargetResolution(Size(1280,720));analysisBuilder.setTargetResolution(Size(1280,720))}
     val pr=previewBuilder.build().also{it.setSurfaceProvider(preview.surfaceProvider)}
     val a=analysisBuilder.setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).setOutputImageFormat(if(directY)ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888 else ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
     val photo=ImageCapture.Builder().setTargetRotation(rotation).setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
     var dimensionsLogged=false
     a.setAnalyzer(executor){image->
      if(!dimensionsLogged){dimensionsLogged=true;Log.i("SmartScannerCamera","codeOnly=$codeOnly directY=$directY input=${image.width}x${image.height} crop=${image.cropRect.width()}x${image.cropRect.height()} rotation=${image.imageInfo.rotationDegrees}")}
      val sensor=image.imageInfo.timestamp/1000000.0
      val now=android.os.SystemClock.elapsedRealtimeNanos()/1000000.0
      if(timestampOffset==null)timestampOffset=if(sensorRealtime)0.0 else now-sensor
      // Some HALs (including the emulator) report future sensor times. Bound the
      // mapped capture time by acquisition; genuinely old frames keep their age.
      val captured=minOf(sensor+timestampOffset!!,now)
      val roi=RectF(normalizedROI)
      if(directY)session.tryLuminanceFrame(captured,{
       val r=image.cropRect;val plane=image.planes[0]
       val gray=com.smartscanner.core.LuminanceFrame.fromPlane(plane.buffer,image.width,image.height,plane.rowStride,plane.pixelStride,r.left,r.top,r.width(),r.height(),image.imageInfo.rotationDegrees)
       ScanSession.LuminanceInput(gray,gray.fingerprint(roi.left.toDouble(),roi.top.toDouble(),roi.right.toDouble(),roi.bottom.toDouble()))
      },{image.close()})else session.tryFrame(captured,{convert(image,roi)},{image.close()})
     }
     val group=UseCaseGroup.Builder().setViewPort(viewport).addUseCase(pr).addUseCase(a).addUseCase(photo).build()
     camera=p.bindToLifecycle(owner,CameraSelector.DEFAULT_BACK_CAMERA,group)
     sensorRealtime=androidx.camera.camera2.interop.Camera2CameraInfo.from(camera!!.cameraInfo).getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)==android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
     timestampOffset=null;analysis=a;previewUseCase=pr;imageCapture=photo
     session.photoCapture={callback->
      val dir=File(context.cacheDir,"smartscanner").apply{mkdirs()};val file=File(dir,"photo.jpg")
      photo.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),executor,object:ImageCapture.OnImageSavedCallback {
       override fun onImageSaved(output:ImageCapture.OutputFileResults){callback(FileProvider.getUriForFile(context,session.fileProviderAuthority,file))}
       override fun onError(exception:ImageCaptureException){callback(null)}
      })
     }
    }
   }catch(e:Exception){session.statusListener?.onStatus("cameraUnavailable: ${e.javaClass.simpleName}")}
  },executor)
 }
 fun hasTorch()=camera?.cameraInfo?.hasFlashUnit()==true
 private fun focus(x:Float,y:Float){
  val current=camera?:return
  try{
   val point=preview.meteringPointFactory.createPoint(x,y)
   val action=FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).setAutoCancelDuration(3,TimeUnit.SECONDS).build()
   val future=current.cameraControl.startFocusAndMetering(action)
   future.addListener({try{Log.d("SmartScannerCamera","tapFocus success=${future.get().isFocusSuccessful}")}catch(_:Exception){Log.d("SmartScannerCamera","tapFocus unavailable")}},executor)
  }catch(_:Exception){Log.d("SmartScannerCamera","tapFocus unsupported")}
 }
 fun setTorch(enabled:Boolean){if(hasTorch())camera?.cameraControl?.enableTorch(enabled)}
 private fun unbind(){bindGeneration++;analysis?.clearAnalyzer();listOfNotNull(analysis,previewUseCase,imageCapture).forEach {provider?.unbind(it)};analysis=null;previewUseCase=null;imageCapture=null;camera=null;session.photoCapture=null}
 override fun close(){if(closed)return;closed=true;if(session.cameraInputChanged===inputChanged)session.cameraInputChanged=null;preview.setOnTouchListener(null);unbind();session.foreground(false);owner.lifecycle.removeObserver(this)}
 fun refreshViewport(){if(closed)return;unbind();if(owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))bind()}
 companion object {
  /** Explicit row/pixel stride and shared viewport crop, then sensor rotation, then screen ROI. */
  internal fun convert(image:ImageProxy,roi:RectF):ScanSession.BitmapFrame {
   val plane=image.planes[0]
   val packed=com.smartscanner.core.RgbaPixels.pack(plane.buffer,image.width,image.height,plane.rowStride,plane.pixelStride)
   packed.rewind();val sensor=Bitmap.createBitmap(image.width,image.height,Bitmap.Config.ARGB_8888)
   sensor.copyPixelsFromBuffer(packed)
   var portrait:Bitmap?=null
   try {
    val r=image.cropRect;portrait=Bitmap.createBitmap(sensor,r.left,r.top,r.width(),r.height(),Matrix().apply{postRotate(image.imageInfo.rotationDegrees.toFloat())},false)
    val full=if(portrait===sensor)sensor.copy(Bitmap.Config.ARGB_8888,false)else portrait
    val x=(full.width*roi.left).toInt().coerceIn(0,full.width-1);val y=(full.height*roi.top).toInt().coerceIn(0,full.height-1)
    val w=(full.width*roi.width()).toInt().coerceIn(1,full.width-x);val h=(full.height*roi.height()).toInt().coerceIn(1,full.height-y)
    val crop=Bitmap.createBitmap(full,x,y,w,h)
    return ScanSession.BitmapFrame(crop, full, x, y)
   }catch(e:Throwable){if(portrait!==sensor)portrait?.recycle();throw e}finally{sensor.recycle()}
  }
 }
}
