package com.smartscanner.core

import java.nio.ByteBuffer

/** Tightly packed upright Y pixels, owned by the current worker invocation. */
class LuminanceFrame(val width:Int,val height:Int,val pixels:ByteArray) {
    init { require(width>0&&height>0&&width.toLong()*height==pixels.size.toLong()) }

    /** Samples the same normalized preview ROI used by the Bitmap path for scene reset. */
    fun fingerprint(left:Double=0.0,top:Double=0.0,right:Double=1.0,bottom:Double=1.0):SceneFingerprint {
        require(left>=0&&top>=0&&right<=1&&bottom<=1&&left<right&&top<bottom)
        return SceneFingerprint(DoubleArray(128){i->
            val x=((left+(i%16+.5)/16*(right-left))*width).toInt().coerceIn(0,width-1)
            val y=((top+(i/16+.5)/8*(bottom-top))*height).toInt().coerceIn(0,height-1)
            (pixels[y*width+x].toInt()and 255)/255.0
        })
    }

    companion object {
        /** Honors row/pixel stride, buffer position, viewport crop and all sensor rotations.
         * Copies Y only; the caller can release ImageProxy immediately after this returns.
         */
        @JvmStatic fun fromPlane(source:ByteBuffer,sensorWidth:Int,sensorHeight:Int,rowStride:Int,pixelStride:Int,
            left:Int=0,top:Int=0,cropWidth:Int=sensorWidth,cropHeight:Int=sensorHeight,rotation:Int=0):LuminanceFrame {
            require(sensorWidth>0&&sensorHeight>0&&pixelStride>0)
            require(rowStride.toLong()>=(sensorWidth-1L)*pixelStride+1)
            require(left>=0&&top>=0&&cropWidth>0&&cropHeight>0&&left.toLong()+cropWidth<=sensorWidth&&top.toLong()+cropHeight<=sensorHeight)
            require(rotation in listOf(0,90,180,270))
            require(cropWidth.toLong()*cropHeight<=Int.MAX_VALUE)
            val base=source.position()
            val last=base.toLong()+(top+cropHeight-1L)*rowStride+(left+cropWidth-1L)*pixelStride
            require(last<source.limit())
            val swap=rotation==90||rotation==270
            val w=if(swap)cropHeight else cropWidth;val h=if(swap)cropWidth else cropHeight
            val out=ByteArray(w*h);val row=ByteArray(cropWidth);val buffer=source.duplicate()
            for(y in 0 until cropHeight){
                val offset=base+(top+y)*rowStride+left*pixelStride
                if(pixelStride==1){buffer.position(offset);buffer.get(row)}
                else for(x in 0 until cropWidth)row[x]=buffer.get(offset+x*pixelStride)
                when(rotation){
                    0->row.copyInto(out,y*w)
                    90->for(x in 0 until cropWidth)out[x*w+cropHeight-1-y]=row[x]
                    180->for(x in 0 until cropWidth)out[(cropHeight-1-y)*w+cropWidth-1-x]=row[x]
                    270->for(x in 0 until cropWidth)out[(cropWidth-1-x)*w+y]=row[x]
                }
            }
            return LuminanceFrame(w,h,out)
        }
    }
}
