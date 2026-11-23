package com.smartscanner.core
import java.nio.ByteBuffer
/** Packs plane pixels without reading row padding or assuming tightly packed camera buffers. */
object RgbaPixels {
 @JvmStatic fun pack(source:ByteBuffer,width:Int,height:Int,rowStride:Int,pixelStride:Int):ByteBuffer {
  require(width>0&&height>0&&pixelStride>=4&&rowStride.toLong()>=(width-1L)*pixelStride+4)
  require(source.limit().toLong()>=(height-1L)*rowStride+(width-1L)*pixelStride+4)
  if(pixelStride==4&&rowStride==width*4)return source.duplicate().apply{position(0);limit(width*height*4)}
  val packed=ByteBuffer.allocate(width*height*4)
  if(pixelStride==4){for(y in 0 until height){val row=source.duplicate();row.position(y*rowStride);row.limit(y*rowStride+width*4);packed.put(row)}}
  else{for(y in 0 until height)for(x in 0 until width){val offset=y*rowStride+x*pixelStride;for(c in 0..3)packed.put(source.get(offset+c))}}
  packed.rewind();return packed
 }
}
