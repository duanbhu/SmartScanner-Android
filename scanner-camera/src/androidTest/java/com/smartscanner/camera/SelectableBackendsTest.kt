package com.smartscanner.camera

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.smartscanner.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SelectableBackendsTest {
 private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
 private val app get()=ApplicationProvider.getApplicationContext<Context>()
 private fun config(vararg kinds:ScanKind)=ScanConfiguration().apply {
  this.kinds=kinds.toSet();minimumConfirmations=2;highConfidenceThreshold=1.0
  recognitionIntervalMs=1.0;maxFrameAgeMs=30000.0;maxCandidateWindowMs=120000.0
 }
 private fun image(text:String)=Bitmap.createBitmap(1024,180,Bitmap.Config.ARGB_8888).also{b->
  Canvas(b).apply{drawColor(Color.WHITE);drawText(text,30f,115f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=68f;typeface=Typeface.create("sans-serif",Typeface.NORMAL)})}
 }
 private fun code(value:String,format:BarcodeFormat,w:Int=900,h:Int=180):Bitmap {
  val bits=MultiFormatWriter().encode(value,format,w,h)
  return Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also{b->b.setPixels(IntArray(w*h){i->if(bits[i%w,i/w])Color.BLACK else Color.WHITE},0,w,0,0,w,h)}
 }
 private fun frame(session:ScanSession,bitmap:Bitmap){
  val done=CountDownLatch(1)
  instrumentation.runOnMainSync{
   session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}}
   session.statusListener=ScanStatusListener{if(it.startsWith("failed")||it=="frameFailed")done.countDown()}
  }
  session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{Pair(bitmap,null)},{})
  assertTrue("Frame did not finish",done.await(60,TimeUnit.SECONDS));instrumentation.waitForIdleSync()
  assertNull(session.lastError?.stackTraceToString(),session.lastError)
 }
 @Test fun missingGoogleDoesNotFallbackAfterResetOrResume(){
  assumeTrue(RecognitionBackends.availabilityError(ScannerEngine.GOOGLE)!=null)
  lateinit var session:ScanSession
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configure(config(ScanKind.phone),ScannerEngine.GOOGLE)
   assertTrue(session.lastError is EngineUnavailableException)
   session.stop();session.start();session.rescanCurrentTarget();session.configure(config(ScanKind.phone))
   assertEquals(ScannerEngine.GOOGLE,session.recognitionEngine)
   assertTrue(session.lastError is EngineUnavailableException)
  }
  try{
   val released=CountDownLatch(1)
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{fail("Missing Google must not run ONNX");Pair(image("13800138000"),null)},{released.countDown()})
   assertTrue(released.await(5,TimeUnit.SECONDS))
   instrumentation.runOnMainSync{session.configure(config(ScanKind.phone),ScannerEngine.ONNX);assertNull(session.lastError)}
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun missingMLKitBarcodeDoesNotFallbackToZXing(){
  assumeTrue(RecognitionBackends.barcodeAvailabilityError(BarcodeEngine.MLKIT)!=null)
  lateinit var session:ScanSession
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configure(config(ScanKind.qrcode),ScannerEngine.ONNX,BarcodeEngine.MLKIT)
   assertTrue(session.lastError is EngineUnavailableException)
   session.resume();assertTrue(session.lastError is EngineUnavailableException)
   session.configure(config(ScanKind.qrcode),ScannerEngine.ONNX,BarcodeEngine.ZXING);assertNull(session.lastError)
  }
  try{repeat(2){frame(session,code("scanner-qr",BarcodeFormat.QR_CODE,480,480))}}
  finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun googleContinuousVotingAndEngineSwitch(){
  assumeTrue(RecognitionBackends.availabilityError(ScannerEngine.GOOGLE)==null)
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configure(config(ScanKind.phone,ScanKind.virtual),ScannerEngine.GOOGLE)
   session.resultListener=ScanResultListener{assertEquals(Looper.getMainLooper(),Looper.myLooper());results.add(it)}
  }
  try{
   frame(session,image("13800138000"));assertTrue(results.isEmpty())
   frame(session,image("13800138000"));assertEquals("13800138000",results.single().phone)
   assertTrue(results.single().confidence in .5..1.0)
   assertEquals("votes",results.single().confirmationMethod);assertEquals(2,results.single().confirmationCount)
   repeat(2){frame(session,image("13800138000"))};assertEquals(1,results.size)
   repeat(2){frame(session,image("13900139000_1234"))};assertEquals("13900139000转1234",results.last().virtualNumber)
   // One old-engine vote must not contribute to the new engine's two-frame result.
   frame(session,image("13700137000"))
   instrumentation.runOnMainSync{session.configure(config(ScanKind.phone),ScannerEngine.ONNX)}
   frame(session,image("13700137000"));assertEquals(2,results.size)
   frame(session,image("13700137000"));assertEquals("13700137000",results.last().phone)
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun switchingBackendCancelsInFlightFrame(){
  assumeTrue(RecognitionBackends.availabilityError(ScannerEngine.GOOGLE)==null)
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
  instrumentation.runOnMainSync{session=ScanSession(app);session.configure(config(ScanKind.phone),ScannerEngine.GOOGLE);session.resultListener=ScanResultListener{results.add(it)}}
  val entered=CountDownLatch(1);val proceed=CountDownLatch(1);val released=CountDownLatch(1)
  try{
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{entered.countDown();check(proceed.await(10,TimeUnit.SECONDS));Pair(image("13800138000"),null)},{Handler(Looper.getMainLooper()).post{released.countDown()}})
   assertTrue(entered.await(10,TimeUnit.SECONDS))
   instrumentation.runOnMainSync{session.configure(config(ScanKind.phone),ScannerEngine.ONNX)}
   proceed.countDown();assertTrue(released.await(60,TimeUnit.SECONDS));instrumentation.waitForIdleSync();assertTrue(results.isEmpty())
   frame(session,image("13800138000"));assertTrue(results.isEmpty())
   frame(session,image("13800138000"));assertEquals("13800138000",results.single().phone)
  }finally{proceed.countDown();instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun barcodeAndQRModulesAreIndependentOfOCR(){
  for(engine in BarcodeEngine.entries){
   if(RecognitionBackends.barcodeAvailabilityError(engine)!=null)continue
   lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
   instrumentation.runOnMainSync{
    session=ScanSession(app)
    // Google OCR need not be installed for a code-only session.
    session.configure(config(ScanKind.qrcode),ScannerEngine.GOOGLE,engine)
    session.resultListener=ScanResultListener{results.add(it)}
   }
   try{
    repeat(2){frame(session,code("scanner-qr",BarcodeFormat.QR_CODE,480,480))};assertEquals("scanner-qr",results.single().qrcode)
    instrumentation.runOnMainSync{session.configure(config(ScanKind.barcode),ScannerEngine.GOOGLE,engine)}
    repeat(2){frame(session,code("SS123456789",BarcodeFormat.CODE_128))};assertEquals("SS123456789",results.last().barcode)
    assertEquals(2,results.size)
   }finally{instrumentation.runOnMainSync{session.close()}}
  }
 }
 @Test fun secretSheetUsesSelectedTextAndCodeBackends(){
  for(textEngine in ScannerEngine.entries)for(codeEngine in BarcodeEngine.entries){
   if(RecognitionBackends.availabilityError(textEngine)!=null||RecognitionBackends.barcodeAvailabilityError(codeEngine)!=null)continue
   lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
   instrumentation.runOnMainSync{
    session=ScanSession(app);session.configure(config(ScanKind.privacy,ScanKind.barcode).apply{secretSheet=true},textEngine,codeEngine)
    session.resultListener=ScanResultListener{results.add(it)}
   }
   fun sheet()=Bitmap.createBitmap(1024,450,Bitmap.Config.ARGB_8888).also{b->Canvas(b).apply{
    drawColor(Color.WHITE);drawText("手机号码:138****8000",40f,110f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=68f})
    val barcode=code("SS123456789",BarcodeFormat.CODE_128);drawBitmap(barcode,62f,200f,null);barcode.recycle()
   }}
   try{
    repeat(2){frame(session,sheet())}
    if(results.size!=1){
     val probe=sheet();val recognizer=RecognitionBackends.create(app,textEngine)
     try{val lines=recognizer.recognizeText(probe);fail("$textEngine / $codeEngine lines=$lines observation=${NumberParser.extract(lines,false,Box(0.0,0.0,probe.width.toDouble(),probe.height.toDouble()))}")}
     finally{recognizer.close();probe.recycle()}
    }
    assertTrue(results.single().privacyNumber?:"",Regex("138\\*{1,4}8000").matches(results.single().privacyNumber?:""));assertEquals("SS123456789",results.single().barcode)
   }finally{instrumentation.runOnMainSync{session.close()}}
  }
 }
}
