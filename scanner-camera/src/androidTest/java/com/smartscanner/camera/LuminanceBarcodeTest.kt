package com.smartscanner.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.smartscanner.barcode.BarcodeDecoder
import com.smartscanner.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LuminanceBarcodeTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val app get()=ApplicationProvider.getApplicationContext<Context>()
    private fun config()=ScanConfiguration().apply{kinds=setOf(ScanKind.barcode,ScanKind.qrcode);recognitionIntervalMs=1.0;maxFrameAgeMs=30000.0}
    private fun image(value:String="DIRECT-Y-123",format:BarcodeFormat=BarcodeFormat.CODE_128):LuminanceFrame {
        val w=if(format==BarcodeFormat.QR_CODE)360 else 900
        val h=if(format==BarcodeFormat.QR_CODE)360 else 180
        val bits=MultiFormatWriter().encode(value,format,w,h)
        return LuminanceFrame(bits.width,bits.height,ByteArray(bits.width*bits.height){i->if(bits[i%bits.width,i/bits.width])0 else 255.toByte()})
    }
    private fun frame(session:ScanSession,image:LuminanceFrame,releases:AtomicInteger){
        val done=CountDownLatch(1)
        instrumentation.runOnMainSync{
            session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}}
            session.statusListener=ScanStatusListener{if(it=="frameFailed"||it.startsWith("failed"))done.countDown()}
        }
        session.tryLuminanceFrame(SystemClock.elapsedRealtime().toDouble(),{ScanSession.LuminanceInput(image,image.fingerprint())},{releases.incrementAndGet()})
        assertTrue(done.await(15,TimeUnit.SECONDS));instrumentation.waitForIdleSync()
        assertNull(session.lastError?.stackTraceToString(),session.lastError)
    }
    @Test fun directYReturnsOneFrameWithFormatPositionAndActualDeliveryDiagnostics(){
        lateinit var session:ScanSession;val results=mutableListOf<ScanResult>();val metrics=mutableListOf<Map<String,Double>>();val released=AtomicInteger()
        instrumentation.runOnMainSync{
            session=ScanSession(app);session.configureForTest(config(),OcrEngine.MLKIT,BarcodeEngine.ZXING_CPP)
            session.resultListener=ScanResultListener{assertEquals(Looper.getMainLooper(),Looper.myLooper());results.add(it)}
            session.performanceListener={metrics.add(it)}
        }
        try{
            frame(session,image(),released)
            assertEquals("DIRECT-Y-123",results.single().barcode);assertEquals(1,results.single().confirmationCount)
            val delivered=metrics.last();assertEquals(1.0,delivered.getValue("callbackDelivered"),0.0)
            assertEquals(1.0,delivered.getValue("barcodeDirectY"),0.0);assertEquals(0.0,delivered.getValue("barcodeGrayMs"),0.0)
            assertEquals(BarcodeFormat.CODE_128.ordinal.toDouble(),delivered.getValue("barcodeFormatCode"),0.0)
            assertTrue(delivered.getValue("barcodePointCount")>=2);assertTrue(delivered.getValue("barcodePointRight")>delivered.getValue("barcodePointLeft"))
            assertEquals(4.0,delivered.getValue("deliveryStateCode"),0.0)
            frame(session,image(),released);assertEquals(1,results.size);assertEquals(3.0,metrics.last().getValue("deliveryStateCode"),0.0)
            frame(session,image("DIRECT-QR",BarcodeFormat.QR_CODE),released);assertEquals("DIRECT-QR",results.last().qrcode)
            assertEquals(BarcodeFormat.QR_CODE.ordinal.toDouble(),metrics.last().getValue("barcodeFormatCode"),0.0)
            assertEquals(3,released.get())
        }finally{instrumentation.runOnMainSync{session.close()}}
    }
    @Test fun mixedOCRMLKitAndSnapshotModesDoNotEnterGrayInputAndRequestRebinding(){
        lateinit var session:ScanSession;var changed=0
        instrumentation.runOnMainSync{
            session=ScanSession(app);session.cameraInputChanged={changed++}
            assertFalse(session.usesDirectLuminance)
            session.configureForTest(config());assertTrue(session.usesDirectLuminance)
            session.configureForTest(config().apply{includeROISnapshot=true});assertFalse(session.usesDirectLuminance)
            session.configureForTest(config(),barcodeEngine=BarcodeEngine.MLKIT);assertFalse(session.usesDirectLuminance)
            session.configureForTest(ScanConfiguration().apply{kinds=setOf(ScanKind.phone,ScanKind.barcode);requiresOrderNumber=true},barcodeEngine=BarcodeEngine.ZXING_CPP)
            assertFalse(session.usesDirectLuminance);assertFalse(session.isCodeOnly)
            session.configureForTest(config());assertTrue(session.usesDirectLuminance)
            session.configureForTest(ScanConfiguration());assertFalse(session.usesDirectLuminance)
            assertEquals(5,changed)
        }
        try{
            val released=CountDownLatch(1)
            session.tryLuminanceFrame(SystemClock.elapsedRealtime().toDouble(),{fail("OCR must not consume gray barcode input");ScanSession.LuminanceInput(image(),image().fingerprint())},{released.countDown()})
            assertTrue(released.await(5,TimeUnit.SECONDS))
        }finally{instrumentation.runOnMainSync{session.cameraInputChanged=null;session.close()}}
    }
    @Test fun switchingToMixedModeRejectsInFlightGrayResultAndReleasesOnce(){
        lateinit var session:ScanSession;val results=mutableListOf<ScanResult>();val released=AtomicInteger()
        val entered=CountDownLatch(1);val proceed=CountDownLatch(1);val done=CountDownLatch(1)
        instrumentation.runOnMainSync{session=ScanSession(app);session.configureForTest(config());session.resultListener=ScanResultListener{results.add(it)}}
        try{
            session.tryLuminanceFrame(SystemClock.elapsedRealtime().toDouble(),{
                entered.countDown();check(proceed.await(10,TimeUnit.SECONDS));val value=image();ScanSession.LuminanceInput(value,value.fingerprint())
            },{released.incrementAndGet();done.countDown()})
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            instrumentation.runOnMainSync{session.configureForTest(ScanConfiguration().apply{kinds=setOf(ScanKind.phone,ScanKind.barcode);requiresOrderNumber=true})}
            proceed.countDown();assertTrue(done.await(10,TimeUnit.SECONDS));instrumentation.waitForIdleSync()
            assertTrue(results.isEmpty());assertEquals(1,released.get())
        }finally{proceed.countDown();instrumentation.runOnMainSync{session.close()}}
    }
    @Test fun paddedYPlane1080pTimingAndNoRetention(){
        val code=image();val stride=1936;val bytes=ByteArray(stride*1080){255.toByte()}
        repeat(code.height){y->code.pixels.copyInto(bytes,(450+y)*stride+400,y*code.width,(y+1)*code.width)}
        val source=ByteBuffer.wrap(bytes);val decoder=BarcodeDecoder();val copyMs=mutableListOf<Double>();val decodeMs=mutableListOf<Double>()
        try{
            repeat(8){
                val start=SystemClock.elapsedRealtimeNanos();val gray=LuminanceFrame.fromPlane(source,1920,1080,stride,1)
                copyMs.add((SystemClock.elapsedRealtimeNanos()-start)/1e6)
                assertEquals("DIRECT-Y-123",decoder.decodeLuminance(gray,setOf(ScanKind.barcode)).single().value)
                decodeMs.add(decoder.lastDecodeMetrics.getValue("barcodeDecodeMs"))
            }
            val timing="Direct Y 1080p copyMedianMs=${copyMs.sorted()[4]} decodeMedianMs=${decodeMs.sorted()[4]}\n"
            instrumentation.sendStatus(0,android.os.Bundle().apply{putString("stream",timing)})
            assertEquals(0,source.position())
        }finally{decoder.close()}
    }
}
