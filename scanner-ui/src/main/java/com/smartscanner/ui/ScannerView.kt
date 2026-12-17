package com.smartscanner.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.smartscanner.camera.*

/** Fullscreen camera preview for continuous host callbacks. Call bind again after view recreation. */
class ScannerView @JvmOverloads constructor(context:Context,attrs:AttributeSet?=null):FrameLayout(context,attrs) {
 private val preview=PreviewView(context)
 private val overlay = object : View(context) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2 * resources.displayMetrics.density }
  override fun onDraw(canvas: Canvas) {
   val region = roi()
   if (region == RectF(0f, 0f, width.toFloat(), height.toFloat())) return
   if (shadesOutsideScanRegion) {
    paint.style = Paint.Style.FILL
    paint.color = 0x66000000
    canvas.drawRect(0f, 0f, width.toFloat(), region.top, paint)
    canvas.drawRect(0f, region.bottom, width.toFloat(), height.toFloat(), paint)
    canvas.drawRect(0f, region.top, region.left, region.bottom, paint)
    canvas.drawRect(region.right, region.top, width.toFloat(), region.bottom, paint)
   }
   if (!showsScanRegionBorder) return
   paint.style = Paint.Style.STROKE
   paint.color = Color.GREEN
   canvas.drawRect(region, paint)
  }
 }
 var shadesOutsideScanRegion: Boolean = true
  set(value) { field = value; overlay.invalidate() }
 /** Hide the default outline when the host draws its own guide. Does not change the OCR crop. */
 var showsScanRegionBorder: Boolean = true
  set(value) { field = value; overlay.invalidate() }
 private var controller:CameraController?=null
 private var session:ScanSession?=null
 private var previousKeepScreenOn=false
 private var customROI:RectF?=null
 private var defaultVerticalOffsetDp = 0f
 init{addView(preview,LayoutParams(-1,-1));addView(overlay,LayoutParams(-1,-1))}
 fun bind(owner:LifecycleOwner,session:ScanSession){unbind();this.session=session;previousKeepScreenOn=keepScreenOn;keepScreenOn=true;controller=CameraController(context,preview,owner,session);updateROI()}
 fun unbind(){controller?.close();controller=null;session=null;keepScreenOn=previousKeepScreenOn}
 /** Normalized OCR rectangle. Codes are decoded across the preview. */
 fun setScanRegion(region:RectF){require(region.left>=0&&region.top>=0&&region.right<=1&&region.bottom<=1&&region.width()>0&&region.height()>0);customROI=RectF(region);session?.rescanCurrentTarget();updateROI();overlay.invalidate()}
 @JvmOverloads fun useDefaultScanRegion(verticalOffsetDp: Float = 0f) {
  require(verticalOffsetDp.isFinite())
  if (customROI == null && defaultVerticalOffsetDp == verticalOffsetDp) return
  customROI = null
  defaultVerticalOffsetDp = verticalOffsetDp
  updateROI()
  session?.rescanCurrentTarget()
  overlay.invalidate()
 }
 fun setTorch(enabled:Boolean){controller?.setTorch(enabled)}
 fun hasTorch()=controller?.hasTorch()==true
 private fun roi(): RectF {
  customROI?.let { return RectF(it.left * width, it.top * height, it.right * width, it.bottom * height) }
  val density = resources.displayMetrics.density
  val inset = minOf(22 * density, width * .2f)
  val boxHeight = minOf(82 * density, height.toFloat())
  val top = (height * .32f + defaultVerticalOffsetDp * density).coerceIn(0f, height - boxHeight)
  return RectF(inset, top, width - inset, top + boxHeight)
 }
 private fun updateROI(){if(width<=0||height<=0)return;val r=roi();controller?.normalizedROI=RectF(r.left/width,r.top/height,r.right/width,r.bottom/height)}
 override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);if(oldw>0&&oldh>0&&(w!=oldw||h!=oldh)){session?.rescanCurrentTarget();updateROI();controller?.refreshViewport()}else updateROI()}
 override fun onDetachedFromWindow(){unbind();super.onDetachedFromWindow()}
}
