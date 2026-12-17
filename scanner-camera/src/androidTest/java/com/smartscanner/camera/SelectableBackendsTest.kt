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
 private fun frame(session: ScanSession, bitmap: Bitmap) = frame(session, ScanSession.BitmapFrame(bitmap))

 private fun frame(session: ScanSession, images: ScanSession.BitmapFrame) {
  val done=CountDownLatch(1)
  instrumentation.runOnMainSync{
   session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}}
   session.statusListener=ScanStatusListener{if(it.startsWith("failed")||it=="frameFailed")done.countDown()}
  }
  session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{images},{})
  assertTrue("Frame did not finish",done.await(60,TimeUnit.SECONDS));instrumentation.waitForIdleSync()
  assertNull(session.lastError?.stackTraceToString(),session.lastError)
 }
 @Test fun missingGoogleDoesNotFallbackAfterResetOrResume(){
  assumeTrue(RecognitionBackends.availabilityError(OcrEngine.MLKIT)!=null)
  lateinit var session:ScanSession
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configureForTest(config(ScanKind.phone),OcrEngine.MLKIT)
   assertTrue(session.lastError is EngineUnavailableException)
   session.stop()
   session.start()
   session.rescanCurrentTarget()
   assertEquals(OcrEngine.MLKIT,session.ocrEngine)
   assertTrue(session.lastError is EngineUnavailableException)
  }
  try{
   val released=CountDownLatch(1)
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{fail("Missing Google must not run ONNX");ScanSession.BitmapFrame(image("13800138000"))},{released.countDown()})
   assertTrue(released.await(5,TimeUnit.SECONDS))
   instrumentation.runOnMainSync{session.configureForTest(config(ScanKind.phone),OcrEngine.PPOCR);assertNull(session.lastError)}
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun missingMLKitBarcodeDoesNotFallbackToZXing(){
  assumeTrue(RecognitionBackends.barcodeAvailabilityError(BarcodeEngine.MLKIT)!=null)
  lateinit var session:ScanSession
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configureForTest(config(ScanKind.qrcode),OcrEngine.PPOCR,BarcodeEngine.MLKIT)
   assertTrue(session.lastError is EngineUnavailableException)
   session.resume();assertTrue(session.lastError is EngineUnavailableException)
   session.configureForTest(config(ScanKind.qrcode),OcrEngine.PPOCR,BarcodeEngine.ZXING_CPP);assertNull(session.lastError)
  }
  try{repeat(2){frame(session,code("scanner-qr",BarcodeFormat.QR_CODE,480,480))}}
  finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun googleContinuousVotingAndEngineSwitch(){
  assumeTrue(RecognitionBackends.availabilityError(OcrEngine.MLKIT)==null)
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configureForTest(config(ScanKind.phone,ScanKind.virtual),OcrEngine.MLKIT)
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
   instrumentation.runOnMainSync{session.configureForTest(config(ScanKind.phone),OcrEngine.PPOCR)}
   frame(session,image("13700137000"));assertEquals(2,results.size)
   frame(session,image("13700137000"));assertEquals("13700137000",results.last().phone)
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun switchingBackendCancelsInFlightFrame(){
  assumeTrue(RecognitionBackends.availabilityError(OcrEngine.MLKIT)==null)
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>()
  instrumentation.runOnMainSync{session=ScanSession(app);session.configureForTest(config(ScanKind.phone),OcrEngine.MLKIT);session.resultListener=ScanResultListener{results.add(it)}}
  val entered=CountDownLatch(1);val proceed=CountDownLatch(1);val released=CountDownLatch(1)
  try{
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{entered.countDown();check(proceed.await(10,TimeUnit.SECONDS));ScanSession.BitmapFrame(image("13800138000"))},{Handler(Looper.getMainLooper()).post{released.countDown()}})
   assertTrue(entered.await(10,TimeUnit.SECONDS))
   instrumentation.runOnMainSync{session.configureForTest(config(ScanKind.phone),OcrEngine.PPOCR)}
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
    session.configureForTest(config(ScanKind.qrcode),OcrEngine.MLKIT,engine)
    session.resultListener=ScanResultListener{results.add(it)}
   }
   try{
    repeat(2){frame(session,code("scanner-qr",BarcodeFormat.QR_CODE,480,480))};assertEquals("scanner-qr",results.single().qrcode)
    instrumentation.runOnMainSync{session.configureForTest(config(ScanKind.barcode),OcrEngine.MLKIT,engine)}
    repeat(2){frame(session,code("SS123456789",BarcodeFormat.CODE_128))};assertEquals("SS123456789",results.last().barcode)
    assertEquals(2,results.size)
   }finally{instrumentation.runOnMainSync{session.close()}}
  }
 }
 @Test fun codesReturnOnOneFrameByDefaultAndStillSuppressDuplicates(){
  lateinit var session:ScanSession;val results=mutableListOf<ScanResult>();val metrics=mutableListOf<Map<String,Double>>()
  instrumentation.runOnMainSync{
   session=ScanSession(app);session.configureForTest(ScanConfiguration().apply{kinds=setOf(ScanKind.barcode,ScanKind.qrcode);recognitionIntervalMs=1.0;maxFrameAgeMs=30000.0},OcrEngine.MLKIT,BarcodeEngine.ZXING_CPP)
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
 @Test fun customOrderConfigRejectsTwoVisibleCodes() {
  val config = ScanConfiguration().apply {
   kinds = setOf(ScanKind.barcode)
   barcodeEngine = BarcodeEngine.ZXING_CPP
   requiresOrderNumber = true
   detectMultipleCodes = false
  }
  val first = code("SS123456789", BarcodeFormat.CODE_128)
  val second = code("SS987654321", BarcodeFormat.CODE_128)
  val sheet = Bitmap.createBitmap(1024, 640, Bitmap.Config.ARGB_8888)
  try {
   val canvas = Canvas(sheet)
   canvas.drawColor(Color.WHITE)
   canvas.drawBitmap(first, 62f, 50f, null)
   assertEquals("SS123456789", recognizeImage(app, sheet, config)?.orderNumber)
   canvas.drawBitmap(second, 62f, 380f, null)
   assertNull(recognizeImage(app, sheet, config))
   config.orderNumberPattern = "SS987654321"
   assertEquals("SS987654321", recognizeImage(app, sheet, config)?.orderNumber)
  } finally {
   first.recycle()
   second.recycle()
   sheet.recycle()
  }
 }

 @Test fun staticPrivacyUsesOneObservation() {
  val bitmap = image("138****8000")
  try {
   for (engine in OcrEngine.entries) {
    if (RecognitionBackends.availabilityError(engine) != null) continue
    val result = recognizeImage(app, bitmap, ScanScenario.CONTACT.configuration(ocr = engine))
    assertEquals(engine.name, "138****8000", result?.privacyNumber)
    assertEquals(1, result?.confirmationCount)
    assertEquals("singleImage", result?.confirmationMethod)
   }
  } finally {
   bitmap.recycle()
  }
 }

 @Test fun orderAndContactUsesFullPreviewForCodeAndNumberCropForOCR() {
  for (textEngine in OcrEngine.entries) for (codeEngine in BarcodeEngine.entries) {
   if (RecognitionBackends.availabilityError(textEngine) != null ||
       RecognitionBackends.barcodeAvailabilityError(codeEngine) != null) continue
   lateinit var session: ScanSession
   val results = mutableListOf<ScanResult>()
   instrumentation.runOnMainSync {
    session = ScanSession(app)
    session.configureForTest(config(ScanKind.privacy, ScanKind.barcode).apply {
     requiresOrderNumber = true
     orderNumberPattern = "SS[0-9]{9}"
    }, textEngine, codeEngine)
    session.resultListener = ScanResultListener { results.add(it) }
   }
   fun sheet(withBarcode: Boolean, withNumber: Boolean): ScanSession.BitmapFrame {
    val preview = Bitmap.createBitmap(1024, 580, Bitmap.Config.ARGB_8888)
    val textTop = 150
    val textHeight = 160
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 68f }
    Canvas(preview).apply {
     drawColor(Color.WHITE)
     drawText("139****9000", 40f, 90f, paint)
     if (withNumber) drawText("138****8000", 40f, 260f, paint)
     if (withBarcode) {
      val barcode = code("SS123456789", BarcodeFormat.CODE_128)
      drawBitmap(barcode, 62f, 360f, null)
      barcode.recycle()
     }
    }
    val crop = Bitmap.createBitmap(preview, 0, textTop, preview.width, textHeight)
    return ScanSession.BitmapFrame(crop, preview, textTop = textTop)
   }
   try {
    frame(session, sheet(withBarcode = true, withNumber = false))
    frame(session, sheet(withBarcode = false, withNumber = true))
    assertTrue(results.isEmpty())
    frame(session, sheet(withBarcode = true, withNumber = true))
    assertTrue(results.isEmpty())
    frame(session, sheet(withBarcode = true, withNumber = true))
    val result = results.single()
    assertTrue(result.privacyNumber.orEmpty(), Regex("138[*]{1,4}8000").matches(result.privacyNumber.orEmpty()))
    assertEquals("SS123456789", result.orderNumber)
   } finally {
    instrumentation.runOnMainSync { session.close() }
   }
  }
 }
}
