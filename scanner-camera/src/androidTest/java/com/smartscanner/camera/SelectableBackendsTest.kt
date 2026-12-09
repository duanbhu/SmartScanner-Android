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
import com.smartscanner.barcode.BarcodeDecoder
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
  confirmations=kinds.filter{it==ScanKind.barcode||it==ScanKind.qrcode}.associateWith{2}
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
 @Test fun codesReturnOnOneFrameByDefaultAndStillSuppressDuplicates(){
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>();val metrics=mutableListOf<Map<String,Double>>()
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configure(ScanConfiguration().apply{kinds=setOf(ScanKind.barcode,ScanKind.qrcode);recognitionIntervalMs=1.0;maxFrameAgeMs=30000.0},ScannerEngine.GOOGLE,BarcodeEngine.ZXING)
   session.resultListener=ScanResultListener{results.add(it)};session.performanceListener={metrics.add(it)}
  }
  try{
   frame(session,code("SINGLE-FRAME",BarcodeFormat.CODE_128));assertEquals("SINGLE-FRAME",results.single().barcode);assertEquals(1,results.single().confirmationCount)
   frame(session,code("SINGLE-FRAME",BarcodeFormat.CODE_128));assertEquals(1,results.size);assertEquals(3.0,metrics.last().getValue("deliveryStateCode"),0.0)
   frame(session,code("QR-NEXT",BarcodeFormat.QR_CODE,480,480));assertEquals("QR-NEXT",results.last().qrcode);assertEquals(2,results.size);assertEquals(1,results.last().confirmationCount)
   assertTrue(metrics.all{it.getValue("barcodeAttempts")<=2.0});assertTrue(metrics.all{it.getValue("barcodeDecoded")==1.0})
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun zxingRotationInversionAndSteadyDecodePerformance(){
  val decoder=BarcodeDecoder();val source=code("SS123456789",BarcodeFormat.CODE_128)
  val rotated=Bitmap.createBitmap(source,0,0,source.width,source.height,Matrix().apply{postRotate(90f)},false)
  val inverted=Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)
  val pixels=IntArray(source.width*source.height);source.getPixels(pixels,0,source.width,0,0,source.width,source.height)
  inverted.setPixels(IntArray(pixels.size){pixels[it] xor 0x00ffffff},0,source.width,0,0,source.width,source.height)
  try{
   for(image in listOf(rotated,inverted)){
    var value:String?=null
    repeat(12){if(value==null)value=decoder.decodeCodes(image,setOf(ScanKind.barcode)).firstOrNull()?.value}
    assertEquals("SS123456789",value)
   }
   val elapsed=mutableListOf<Double>()
   repeat(12){assertEquals("SS123456789",decoder.decodeCodes(source,setOf(ScanKind.barcode)).single().value);assertEquals(1.0,decoder.lastDecodeMetrics.getValue("barcodeAttempts"),0.0);elapsed.add(decoder.lastDecodeMetrics.getValue("barcodeDecodeMs"))}
   val timing="ZXing ordinary decode medianMs=${elapsed.sorted()[elapsed.size/2]} maxMs=${elapsed.max()}\n"
   android.util.Log.i("SmartScannerTest",timing)
   instrumentation.sendStatus(0,android.os.Bundle().apply{putString("stream",timing)})
   assertFalse(source.isRecycled);assertFalse(rotated.isRecycled)
  }finally{decoder.close();source.recycle();rotated.recycle();inverted.recycle()}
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
