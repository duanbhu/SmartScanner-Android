package com.smartscanner.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class LuminanceFrameTest {
    private fun values(frame:LuminanceFrame)=frame.pixels.map{it.toInt()and 255}
    @Test fun cropHonorsPositionPaddingPixelStrideAndLastUnpaddedRow(){
        val source=ByteBuffer.allocateDirect(40).apply{position(3);limit(34)}
        for(y in 0..2)for(x in 0..3)source.put(3+y*12+x*2,(y*4+x).toByte())
        val frame=LuminanceFrame.fromPlane(source,4,3,12,2,1,1,3,2)
        assertEquals(listOf(5,6,7,9,10,11),values(frame))
        assertEquals(3,source.position());assertEquals(34,source.limit())
    }
    @Test fun allSensorRotationsKeepUprightPixelOrder(){
        val source=ByteBuffer.wrap(byteArrayOf(0,1,2,3,4,5))
        val expected=mapOf(0 to listOf(0,1,2,3,4,5),90 to listOf(3,0,4,1,5,2),
            180 to listOf(5,4,3,2,1,0),270 to listOf(2,5,1,4,0,3))
        for((rotation,pixels)in expected){
            val frame=LuminanceFrame.fromPlane(source,3,2,3,1,rotation=rotation)
            assertEquals(pixels,values(frame))
            assertEquals(if(rotation%180==0)3 else 2,frame.width)
            assertEquals(if(rotation%180==0)2 else 3,frame.height)
        }
    }
    @Test fun rotatedViewportDoesNotIncludePixelsOutsideCrop(){
        val source=ByteBuffer.wrap(ByteArray(20){it.toByte()})
        val frame=LuminanceFrame.fromPlane(source,5,4,5,1,1,1,3,2,90)
        assertEquals(listOf(11,6,12,7,13,8),values(frame))
    }
    @Test fun copiedFrameSurvivesCameraBufferReuse(){
        val source=ByteBuffer.wrap(byteArrayOf(1,2,3,4))
        val frame=LuminanceFrame.fromPlane(source,2,2,2,1)
        source.put(0,99.toByte())
        assertEquals(listOf(1,2,3,4),values(frame))
    }
    @Test fun fingerprintRespectsROIAndDetectsSceneChange(){
        val old=LuminanceFrame(32,16,ByteArray(512)).fingerprint()
        val bright=LuminanceFrame(32,16,ByteArray(512){if(it%32<16)0 else 255.toByte()})
        assertFalse(bright.fingerprint(0.0,0.0,.5,1.0).differsFrom(old))
        assertTrue(bright.fingerprint(.5,0.0,1.0,1.0).differsFrom(old))
    }
    @Test fun invalidPlanesAndCropsFailBeforeReading(){
        val source=ByteBuffer.wrap(ByteArray(12))
        val calls=listOf<()->Unit>(
            {LuminanceFrame.fromPlane(source,4,3,3,1)},
            {LuminanceFrame.fromPlane(source,4,4,4,1)},
            {LuminanceFrame.fromPlane(source,4,3,4,1,3,0,2,3)},
            {LuminanceFrame.fromPlane(source,4,3,4,1,rotation=45)},
            {LuminanceFrame(2,3,ByteArray(5))},
        )
        for(call in calls)try{call();fail("Invalid frame accepted")}catch(_:IllegalArgumentException){}
    }
}
