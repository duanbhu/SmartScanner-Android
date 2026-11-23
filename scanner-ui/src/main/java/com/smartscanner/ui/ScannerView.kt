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
 private val overlay=object:View(context){val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.GREEN;strokeWidth=2*resources.displayMetrics.density;style=Paint.Style.STROKE};override fun onDraw(canvas:Canvas){val r=roi();paint.style=Paint.Style.FILL;paint.color=0x66000000;canvas.drawRect(0f,0f,width.toFloat(),r.top,paint);canvas.drawRect(0f,r.bottom,width.toFloat(),height.toFloat(),paint);canvas.drawRect(0f,r.top,r.left,r.bottom,paint);canvas.drawRect(r.right,r.top,width.toFloat(),r.bottom,paint);paint.style=Paint.Style.STROKE;paint.color=Color.GREEN;canvas.drawRect(r,paint)}}
 private var controller:CameraController?=null
 private var session:ScanSession?=null
 private var previousKeepScreenOn=false
 private var customROI:RectF?=null
 init{addView(preview,LayoutParams(-1,-1));addView(overlay,LayoutParams(-1,-1))}
 fun bind(owner:LifecycleOwner,session:ScanSession){unbind();this.session=session;previousKeepScreenOn=keepScreenOn;keepScreenOn=true;controller=CameraController(context,preview,owner,session);updateROI()}
 fun unbind(){controller?.close();controller=null;session=null;keepScreenOn=previousKeepScreenOn}
 /** Normalized screen coordinates. Changes start a fresh confirmation generation. */
 fun setScanRegion(region:RectF){require(region.left>=0&&region.top>=0&&region.right<=1&&region.bottom<=1&&region.width()>0&&region.height()>0);customROI=RectF(region);session?.rescanCurrentTarget();updateROI();overlay.invalidate()}
 fun setTorch(enabled:Boolean){controller?.setTorch(enabled)}
 fun hasTorch()=controller?.hasTorch()==true
 private fun roi():RectF {customROI?.let{return RectF(it.left*width,it.top*height,it.right*width,it.bottom*height)};val d=resources.displayMetrics.density;return RectF(22*d,height*.32f,width-22*d,height*.32f+82*d)}
 private fun updateROI(){if(width<=0||height<=0)return;val r=roi();controller?.normalizedROI=RectF(r.left/width,r.top/height,r.right/width,r.bottom/height)}
 override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){super.onSizeChanged(w,h,oldw,oldh);if(oldw>0&&oldh>0&&(w!=oldw||h!=oldh)){session?.rescanCurrentTarget();updateROI();controller?.refreshViewport()}else updateROI()}
 override fun onDetachedFromWindow(){unbind();super.onDetachedFromWindow()}
}
