package com.smartscanner.camera

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.smartscanner.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import com.paddle.ocr.EngineConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ONNXIntegrationTest {
 @Test fun capturedLiveROI()=runBlocking {
  val app=ApplicationProvider.getApplicationContext<Context>();val root=File(app.filesDir,"replay");val file=File(root,"current.png")
  if(!file.exists())return@runBlocking
  val bitmap=BitmapFactory.decodeFile(file.path)
  val ocr=PaddleOCR.create(app,PaddleOCRConfig(detLimitSideLen=640,detLimitType="max",recScoreThresh=.5f,recBatchSize=1),EngineConfig(numThreads=2))
  try{
   val output=ocr.recognize(bitmap)
   val lines=output.results.map{r->val xs=r.box.points.map{it.x.toDouble()};val ys=r.box.points.map{it.y.toDouble()};ScanLine(r.text,r.confidence.toDouble(),Box(xs.min(),ys.min(),xs.max()-xs.min(),ys.max()-ys.min()))}
   val pixels=IntArray(bitmap.width*bitmap.height);bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
   val gray=ByteArray(pixels.size){i->val p=pixels[i];(.299*((p shr 16)and 255)+.587*((p shr 8)and 255)+.114*(p and 255)).toInt().toByte()}
   val clipped=lines.filter{BoundaryPixels.clipped(gray,bitmap.width,bitmap.height,it.box)}.map{it.box}
   val horizontal=clipped.filter{BoundaryPixels.clipped(gray,bitmap.width,bitmap.height,it,includeVertical=false)}
   val o=NumberParser.extract(lines,true,Box(0.0,0.0,bitmap.width.toDouble(),bitmap.height.toDouble()),horizontal,clipped.filter{it !in horizontal})
   File(root,"current-report.txt").writeText("lines=$lines\nclipped=$clipped\nfields=${o.fields}\n")
   val expected=File(root,"current-expected.txt")
   if(expected.exists()){
    assertEquals(listOf(expected.readText().trim()),o.candidates.filter{it.kind!=ScanKind.privacy}.map{it.value})
    lateinit var session:ScanSession;var result:ScanResult?=null
    val direct=o.candidates.first{it.kind!=ScanKind.privacy}.let{it.direct&&it.confidence>.95}
    instrumentation.runOnMainSync{
     session=ScanSession(app);val config=ScanConfiguration();config.supportsLineBreaks=true;config.recognitionIntervalMs=1.0;config.maxFrameAgeMs=15000.0;config.maxCandidateWindowMs=60000.0
     session.configure(config);session.resultListener=ScanResultListener{result=it}
    }
    try{
     repeat(if(direct)1 else 3){
      val done=CountDownLatch(1);instrumentation.runOnMainSync{session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}}}
      session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{Pair(bitmap.copy(Bitmap.Config.ARGB_8888,false),null)},{})
      assertTrue(done.await(45,TimeUnit.SECONDS));instrumentation.waitForIdleSync()
     }
     assertEquals(expected.readText().trim(),result?.virtualNumber?:result?.phone);assertEquals(if(direct)"confidence" else "votes",result?.confirmationMethod);assertEquals(if(direct)1 else 3,result?.confirmationCount)
     File(root,"current-report.txt").appendText("result=$result\n")
    }finally{instrumentation.runOnMainSync{session.close()}}
   }
  }finally{ocr.release();bitmap.recycle()}
 }
 private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
 private fun image(text:String):Bitmap=Bitmap.createBitmap(1024,160,Bitmap.Config.ARGB_8888).also {b->Canvas(b).apply{drawColor(Color.WHITE);drawText(text,24f,110f,Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=72f;typeface=Typeface.create("sans-serif",Typeface.NORMAL)})}}
 @Test fun continuousReplayAndCancellation() {
  val app=ApplicationProvider.getApplicationContext<Context>()
  lateinit var session:ScanSession
  val results=mutableListOf<ScanResult>()
  instrumentation.runOnMainSync {
   session=ScanSession(app)
   val config=ScanConfiguration();config.kinds=setOf(ScanKind.phone,ScanKind.privacy,ScanKind.virtual);config.minimumConfirmations=2;config.recognitionIntervalMs=1.0;config.maxFrameAgeMs=15000.0;config.maxCandidateWindowMs=60000.0
   session.configure(config);session.resultListener=ScanResultListener{results.add(it)}
  }
  fun frame(text:String){
   val done=CountDownLatch(1)
   instrumentation.runOnMainSync{session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}};session.statusListener=ScanStatusListener{if(it.startsWith("failed")||it=="frameFailed")done.countDown()}}
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{Pair(image(text),null)},{})
   assertTrue("ONNX frame did not finish",done.await(45,TimeUnit.SECONDS));instrumentation.waitForIdleSync();assertNull(session.lastError?.stackTraceToString(),session.lastError)
  }
  try {
   repeat(2){frame("13800138000")};assertEquals("13800138000",results.single().phone)
   repeat(2){frame("13800138000")};assertEquals(1,results.size)
   repeat(2){frame("13900139000转1234")};assertEquals("13900139000转1234",results.last().virtualNumber)
   repeat(2){frame("13800138000")};assertEquals(3,results.size)
   repeat(2){frame("138****8000")};assertEquals("138****8000",results.last().privacyNumber)
   val before=results.size
   instrumentation.runOnMainSync{session.pause();session.resume()}
   repeat(2){frame("138****8000")};assertEquals(before,results.size)
   // A pending photo event must be rolled back on pause and reconfirmed after resume.
   instrumentation.runOnMainSync {
    session.rescanCurrentTarget()
    val config=ScanConfiguration();config.kinds=setOf(ScanKind.phone);config.minimumConfirmations=2;config.recognitionIntervalMs=1.0;config.highConfidenceThreshold=1.0;config.maxFrameAgeMs=15000.0;config.maxCandidateWindowMs=60000.0;config.needAutoPhoto=true
    session.configure(config);session.photoCapture={_ -> session.pause()}
   }
   repeat(2){frame("13800138000")};assertEquals(before,results.size)
   instrumentation.runOnMainSync{session.photoCapture=null;session.resume()}
   repeat(2){frame("13800138000")};assertEquals(before+1,results.size)
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun wrappedPhoneAndProvidedReceipts()=runBlocking {
  val app=ApplicationProvider.getApplicationContext<Context>()
  val ocr=PaddleOCR.create(app,PaddleOCRConfig(detLimitSideLen=640,detLimitType="max",recScoreThresh=.5f,recBatchSize=1),EngineConfig(numThreads=2))
  val wrapped=Bitmap.createBitmap(700,250,Bitmap.Config.ARGB_8888)
  Canvas(wrapped).apply {
   drawColor(Color.WHITE)
   val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=64f}
   drawText("183-7995-7",30f,80f,paint);drawText("195",30f,180f,paint)
  }
  suspend fun parse(bitmap:Bitmap):ScanObservation {
   val output=ocr.recognize(bitmap)
   val lines=output.results.map{r->val xs=r.box.points.map{it.x.toDouble()};val ys=r.box.points.map{it.y.toDouble()};ScanLine(r.text,r.confidence.toDouble(),Box(xs.min(),ys.min(),xs.max()-xs.min(),ys.max()-ys.min()))}
   return NumberParser.extract(lines,true,Box(0.0,0.0,bitmap.width.toDouble(),bitmap.height.toDouble()))
  }
  try {
   assertEquals(listOf("18379957195"),parse(wrapped).candidates.map{it.value})
   // Optional private corpus injected by adb, never shipped in the SDK or repository.
   val root=File(app.filesDir,"replay");val manifest=File(root,"manifest.json")
   if(manifest.exists()){
    val rows=JSONArray(manifest.readText());val reports=JSONArray()
    for(i in 0 until rows.length()){
     val row=rows.getJSONObject(i);val file=File(root,row.getString("file"))
     if(row.has("sha256")){val hash=java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it)};assertEquals("Corrupted replay image",row.getString("sha256"),hash)}
     val bitmap=BitmapFactory.decodeFile(file.path)
     val result=try{parse(bitmap)}finally{bitmap.recycle()}
     val values=result.candidates.filter{it.kind!=ScanKind.privacy}.map{it.value}
     reports.put(JSONObject().put("file",row.getString("file")).put("expected",row.getString("expected")).put("values",JSONArray(values)).put("ocr",JSONArray(result.sourceLines.map{it.text})).put("scores",JSONArray(result.sourceLines.map{it.confidence})).put("boxes",JSONArray(result.sourceLines.map{listOf(it.box.x,it.box.y,it.box.width,it.box.height)})))
    }
    File(root,"report.json").writeText(reports.toString(2))
    for(i in 0 until reports.length()){
     val report=reports.getJSONObject(i);val values=report.getJSONArray("values")
     assertTrue(report.toString(),(0 until values.length()).any{values.getString(it)==report.getString("expected")})
    }
   }
  }finally{wrapped.recycle();ocr.release()}
 }

 @Test fun singleLinesWithAdjacentTextUseActualSessionPipeline(){
  val app=ApplicationProvider.getApplicationContext<Context>();lateinit var session:ScanSession
  val results=mutableListOf<String>()
  instrumentation.runOnMainSync{
   session=ScanSession(app);val c=ScanConfiguration();c.supportsLineBreaks=true;c.highConfidenceThreshold=1.0;c.recognitionIntervalMs=1.0;c.maxFrameAgeMs=15000.0;c.maxCandidateWindowMs=60000.0
   session.configure(c);session.resultListener=ScanResultListener{results.add(it.virtualNumber?:it.phone?:"unexpected")}
  }
  fun frame(main:String,below:String){
   val done=CountDownLatch(1)
   instrumentation.runOnMainSync{session.diagnosticListener=ScanDiagnosticListener{_,_,_,_,_->Handler(Looper.getMainLooper()).post{done.countDown()}}}
   session.tryFrame(SystemClock.elapsedRealtime().toDouble(),{
    val bitmap=Bitmap.createBitmap(1024,260,Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply{drawColor(Color.WHITE);val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=64f};drawText(main,24f,100f,paint);drawText(below,24f,155f,paint)}
    Pair(bitmap,null)
   },{})
   assertTrue("Staged OCR did not finish",done.await(45,TimeUnit.SECONDS));instrumentation.waitForIdleSync();assertNull(session.lastError)
  }
  try{
   repeat(3){frame("13800138000","谢谢惠顾")};assertEquals(listOf("13800138000"),results)
   repeat(3){frame("13900139000转1234","159****4433")};assertEquals("13900139000转1234",results.last());assertEquals(2,results.size)
   repeat(3){frame("15543492474","159****4433")};assertEquals("15543492474",results.last());assertEquals(3,results.size)
  }finally{instrumentation.runOnMainSync{session.close()}}
 }

}
