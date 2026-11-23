package com.smartscanner.camera

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import com.paddle.ocr.*
import com.paddle.ocr.model.OCRRunResult
import com.smartscanner.barcode.BarcodeDecoder
import com.smartscanner.core.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Each invocation counts delivery; host network failures never cause automatic duplicate callbacks. */
fun interface ScanResultListener { fun onResult(result:ScanResult) }
data class ScanResult(val eventID:String,val phone:String?,val virtualNumber:String?,val privacyNumber:String?,val barcode:String?,val qrcode:String?,val confidence:Double,val confirmationCount:Int,val confirmationMethod:String,val roiUri:Uri?=null,val pictureUri:Uri?=null)
fun interface ScanStatusListener { fun onStatus(status:String) }
fun interface ScanDiagnosticListener { fun onFrame(frameID:Long,latencyMs:Double,inferenceMs:Long,candidates:Int,windowMs:Double) }

/** Retain this model across configuration changes; it never retains an Activity, view or lifecycle owner. */
class ScannerViewModel(application:Application):AndroidViewModel(application) {
 val session=ScanSession(application)
 override fun onCleared(){session.close()}
}
class ScanSession(context:Context):AutoCloseable {
 private val app=context.applicationContext
 private val main=Handler(Looper.getMainLooper())
 private val worker=Executors.newSingleThreadExecutor()
 private val traceWorker=Executors.newSingleThreadExecutor()
 private val traceWriting=AtomicBoolean(false)
 private val traceHistory=ArrayDeque<JSONObject>()
 private val admitted=AtomicBoolean(false)
 @Volatile private var latestCaptured=Double.NEGATIVE_INFINITY
 private val retryBudget=LocalRetryBudget()
 private var backend:PaddleOCR?=null // worker-owned; never replaced concurrently
 private val barcode=BarcodeDecoder()
 private var core=ScanCore(ScanConfiguration())
 private var config=core.configuration.snapshot()
 var isConfigured=false; private set
 private var active=true
 private var stopped=false
 private var closed=false
 private var manuallyPaused=false
 private var foreground=true
 private var lastDispatch=Double.NEGATIVE_INFINITY
 var lastError:Throwable?=null; private set
 private var failures=0
 private val cleanup=object:Runnable{override fun run(){if(!closed){core.cleanup((SystemClock.elapsedRealtimeNanos()/1000000.0));main.postDelayed(this,1000)}}}
 private var previousStatus=""
 private var lastTrace=Double.NEGATIVE_INFINITY
 var resultListener:ScanResultListener?=null
 var statusListener:ScanStatusListener?=null
 var diagnosticListener:ScanDiagnosticListener?=null
 /** Called on main; the supplied callback must run on main. Core validates the event again. */
 var photoCapture:((callback:(Uri?)->Unit)->Unit)?=null
 var fileProviderAuthority:String=app.packageName+".smartscanner.files"
 private val power=app.getSystemService(Context.POWER_SERVICE) as PowerManager
 private var thermal=if(android.os.Build.VERSION.SDK_INT>=29)power.currentThermalStatus else 0
 private val thermalListener=if(android.os.Build.VERSION.SDK_INT>=29)PowerManager.OnThermalStatusChangedListener { state->onMain { thermal=state;if(state>=PowerManager.THERMAL_STATUS_CRITICAL){suspend();status("thermalPaused")}else if(foreground&&!manuallyPaused&&!stopped)active=true } }else null
 init {main.postDelayed(cleanup,1000);if(android.os.Build.VERSION.SDK_INT>=29)thermalListener?.let {power.addThermalStatusListener(it)}}
 private fun onMain(block:()->Unit){if(Looper.myLooper()==Looper.getMainLooper())block()else main.post(block)}
 fun configure(configuration:ScanConfiguration){val c=configuration.snapshot();c.validate();onMain{core.reset(c);config=c;isConfigured=true}}
 fun start(){onMain {check(!closed);if(stopped){core.invalidate(true,true);retryBudget.resetSession();stopped=false};manuallyPaused=false;active=foreground&&thermal<4;status("scanning")}}
 fun pause(){onMain{manuallyPaused=true;suspend()}}
 fun resume(){start()}
 fun stop(){onMain{stopped=true;suspend();status("stopped")}}
 fun rescanCurrentTarget(){onMain{core.invalidate(true)}}
 internal fun foreground(value:Boolean){onMain{foreground=value;if(!value)suspend()else if(!manuallyPaused&&!stopped&&thermal<4)active=true}}
 private fun suspend(){active=false;core.invalidate();status("paused")}
 private fun interval()=maxOf(config.recognitionIntervalMs,if(thermal>=3)500.0 else if(thermal>=2)300.0 else 0.0)
 private fun status(value:String){if(previousStatus!=value){previousStatus=value;statusListener?.onStatus(value)}}
 private data class Work(val roi:Bitmap,val full:Bitmap?,val observation:ScanObservation,val ticket:ScanTicket,val elapsed:Long,val uri:Uri?,val scene:SceneFingerprint,val snapshot:ScanConfiguration)
 private fun nowMs()=SystemClock.elapsedRealtimeNanos()/1000000.0
 internal fun tryFrame(capturedMs:Double,convert:()->Pair<Bitmap,Bitmap?>,release:()->Unit) {
  latestCaptured=maxOf(latestCaptured,capturedMs)
  if(!admitted.compareAndSet(false,true)){release();return}
  onMain {
   if(!active||closed||core.completed||capturedMs-lastDispatch<interval()){admitted.set(false);release();return@onMain}
   lastDispatch=capturedMs;val ticket=core.ticket(capturedMs);val snapshot=config.snapshot();val writeSnapshot=snapshot.includeROISnapshot&&core.pendingCount==0
   worker.execute {
    var roi:Bitmap?=null;var full:Bitmap?=null;var handed=false
    try {
     val images=convert();roi=images.first;full=images.second
     val start=nowMs();var observation=ScanObservation(emptyList())
     if(snapshot.kinds.any{it==ScanKind.phone||it==ScanKind.privacy||it==ScanKind.virtual}) {
      val ocr=backend?:runBlocking{PaddleOCR.create(app,PaddleOCRConfig(detLimitSideLen=640,detLimitType="max",recScoreThresh=.5f,recBatchSize=1),EngineConfig(numThreads=2))}.also{backend=it}
      val output=runBlocking{ocr.recognize(roi!!)}
      observation=analyze(lines(output),roi!!,snapshot.supportsLineBreaks)
     }
     if(ScanKind.barcode in snapshot.kinds||ScanKind.qrcode in snapshot.kinds)observation=observation.copy(candidates=observation.candidates+barcode.decode(if(snapshot.secretSheet)roi!!else full?:roi!!,snapshot.kinds))
     var uri:Uri?=null
     if(writeSnapshot){val dir=File(app.cacheDir,"smartscanner").apply{mkdirs()};val file=File(dir,"roi.jpg");file.outputStream().use{roi!!.compress(Bitmap.CompressFormat.JPEG,90,it)};uri=FileProvider.getUriForFile(app,fileProviderAuthority,file)}
     val small=Bitmap.createScaledBitmap(roi!!,16,8,true);val pixels=IntArray(128);small.getPixels(pixels,0,16,0,0,16,8)
     val scene=SceneFingerprint(DoubleArray(128){i->val p=pixels[i];(.299*((p shr 16)and 255)+.587*((p shr 8)and 255)+.114*(p and 255))/255})
     if(small!==roi)small.recycle()
     val work=Work(roi!!,full,observation,ticket,(nowMs()-start).toLong(),uri,scene,snapshot)
     handed=true;main.post{acceptRaw(work)}
    }catch(error:Throwable){main.post{if(active&&core.accepts(ticket)){lastError=error;failures++;if(failures>=5){suspend();status("failed: ${error.javaClass.simpleName}")}else status("frameFailed")};admitted.set(false)}}
    finally{if(!handed){roi?.recycle();if(full!==roi)full?.recycle()};release()}
   }
  }
 }
 private fun lines(output:OCRRunResult):List<ScanLine> = output.results.map{r->val xs=r.box.points.map{it.x.toDouble()};val ys=r.box.points.map{it.y.toDouble()};ScanLine(r.text,r.confidence.toDouble(),Box(xs.min(),ys.min(),xs.max()-xs.min(),ys.max()-ys.min()))}
 private fun analyze(lines:List<ScanLine>,image:Bitmap,lineBreaks:Boolean):ScanObservation {
  val scale=minOf(1.0,320.0/image.width);val w=maxOf(1,(image.width*scale).toInt());val h=maxOf(1,(image.height*scale).toInt())
  val small=Bitmap.createScaledBitmap(image,w,h,false);val rgba=IntArray(w*h);small.getPixels(rgba,0,w,0,0,w,h)
  val gray=ByteArray(w*h){i->val p=rgba[i];(.299*((p shr 16)and 255)+.587*((p shr 8)and 255)+.114*(p and 255)).toInt().toByte()};if(small!==image)small.recycle()
  val clipped=lines.filter{val b=it.box;BoundaryPixels.clipped(gray,w,h,Box(b.x*scale,b.y*scale,b.width*scale,b.height*scale))}.map{it.box}
  val horizontal=clipped.filter{b->BoundaryPixels.clipped(gray,w,h,Box(b.x*scale,b.y*scale,b.width*scale,b.height*scale),includeVertical=false)}
  return NumberParser.extract(lines,lineBreaks,Box(0.0,0.0,image.width.toDouble(),image.height.toDouble()),horizontal,clipped.filter{it !in horizontal})
 }
 private fun dispose(w:Work){w.roi.recycle();if(w.full!==w.roi)w.full?.recycle();admitted.set(false)}
 private fun acceptRaw(w:Work){
  if(!active||closed||!core.accepts(w.ticket)){dispose(w);return}
  retryBudget.recordRegular(w.elapsed.toDouble());val now=nowMs();core.observeRisks(w.observation,w.ticket,now)
  val retry=core.retryRequest();val newer=latestCaptured>w.ticket.capturedMs&&latestCaptured-lastDispatch>=interval()
  val deadline=retryBudget.deadline(w.ticket.capturedMs,now,w.snapshot.maxFrameAgeMs,thermal<=1,newer)
  if(retry!=null&&deadline!=null&&core.reserveRetry(retry)){
   worker.execute{
    val start=now;val refined=try{refine(w,retry.box)}catch(_:Exception){w.observation};val end=nowMs()
    main.post{try{retryBudget.recordLocal(end-start);val valid=active&&!closed&&core.accepts(w.ticket)&&core.acceptsRetry(retry)&&end<=deadline;finish(if(valid)refined else w.observation,w.ticket,w.elapsed+(end-start).toLong(),w.uri,w.scene,w.roi)}finally{dispose(w)}}
   }
  }else try{finish(w.observation,w.ticket,w.elapsed,w.uri,w.scene,w.roi)}finally{dispose(w)}
 }
 private fun refine(w:Work,region:Box):ScanObservation {
  val padding=maxOf(8.0,region.height*.35);val x=maxOf(0.0,region.x-padding).toInt();val y=maxOf(0.0,region.y-padding).toInt();val right=minOf(w.roi.width.toDouble(),region.right+padding).toInt();val bottom=minOf(w.roi.height.toDouble(),region.bottom+padding).toInt()
  if(right<=x||bottom<=y)return w.observation
  val crop=Bitmap.createBitmap(w.roi,x,y,right-x,bottom-y);val scaled=Bitmap.createScaledBitmap(crop,crop.width*2,crop.height*2,true)
  try {
   val output=runBlocking{backend!!.recognize(scaled)}
   val replacements=lines(output).map{val b=it.box;ScanLine(it.text,it.confidence,Box(b.x/2+x,b.y/2+y,b.width/2,b.height/2))}
   if(replacements.isEmpty())return w.observation
   val rect=Box(x.toDouble(),y.toDouble(),(right-x).toDouble(),(bottom-y).toDouble())
   val retained=w.observation.sourceLines.filter{!it.box.intersects(rect)}
   val parsed=NumberParser.extract(retained+replacements,w.snapshot.supportsLineBreaks,w.observation.imageBounds,w.observation.clippedBoxes)
   return w.observation.reconcilingLocal(parsed.copy(candidates=parsed.candidates+w.observation.candidates.filter{it.kind==ScanKind.barcode||it.kind==ScanKind.qrcode}))
  }finally{if(scaled!==crop)scaled.recycle();if(crop!==w.roi)crop.recycle()}
 }
 private fun finish(o:ScanObservation,t:ScanTicket,elapsed:Long,uri:Uri?,scene:SceneFingerprint,image:Bitmap) {
  if(!active||!core.accepts(t))return
  failures=0;lastError=null;val now=(SystemClock.elapsedRealtimeNanos()/1000000.0)
  val event=core.consume(o,t,now,interval(),scene);status(core.processingLimited?:"scanning")
  trace(o,image,t,event,now)
  diagnosticListener?.onFrame(t.frame,now-t.capturedMs,elapsed,core.candidateCount,core.effectiveWindowMs)
  if(event==null||!active||!core.accepts(t))return
  fun deliver(picture:Uri?) {
   onMain {
    val listener=resultListener
    if(!active||listener==null){core.cancel(event.id);return@onMain}
    if(core.deliver(event.id)==null)return@onMain
    fun value(kind:ScanKind)=event.candidates.firstOrNull {it.kind==kind}?.value
    listener.onResult(ScanResult(event.id.toString(),value(ScanKind.phone),value(ScanKind.virtual),value(ScanKind.privacy),value(ScanKind.barcode),value(ScanKind.qrcode),event.candidates.minOf {it.confidence},event.hits,event.method,uri,picture))
   }
  }
  if(config.needAutoPhoto&&photoCapture!=null){main.postDelayed({deliver(null)},2000);try{photoCapture?.invoke {deliver(it)}}catch(_:Exception){deliver(null)}}else main.post{deliver(null)}
 }
 // Explicit local opt-in only; capture post-processing state without blocking the camera.
 private fun trace(o:ScanObservation,image:Bitmap,t:ScanTicket,event:ScanEvent?,now:Double){
  if(!android.util.Log.isLoggable("SmartScannerTrace",android.util.Log.DEBUG)||now-lastTrace<1000||!traceWriting.compareAndSet(false,true))return
  lastTrace=now
  fun box(b:Box)=listOf(b.x,b.y,b.width,b.height)
  val row=JSONObject(mapOf("frame" to t.frame,"latencyMs" to now-t.capturedMs,"eventCreated" to (event!=null),"core" to core.diagnosticState,
   "lines" to o.sourceLines.map{mapOf("text" to it.text,"confidence" to it.confidence,"box" to box(it.box))},
   "fields" to o.fields.map{mapOf("hint" to it.baseHint,"risks" to it.risks.map{r->r.name}.sorted(),"privacyOnly" to it.privacyOnly,"anchor" to box(it.anchor),"values" to it.candidates.map{c->c.value})}))
  val meaningful=o.sourceLines.isNotEmpty();val blocked=core.processingLimited=="fieldIncomplete"
  val snapshot=try{if(meaningful)image.copy(Bitmap.Config.ARGB_8888,false)else null}catch(_:Exception){null}
  traceWorker.execute{
   try{
    val directory=File(app.getExternalFilesDir(null),"scanner-trace").apply{mkdirs()}
    traceHistory.addLast(row);while(traceHistory.size>64)traceHistory.removeFirst()
    File(directory,"history.json").writeText(JSONArray(traceHistory.toList()).toString())
    if(meaningful){
     File(directory,"observation.json").writeText(row.toString());snapshot?.let{bitmap->File(directory,"roi.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}
     if(blocked){val name=if(o.candidates.isEmpty())"blocked" else "blocked-candidate";File(directory,"$name.json").writeText(row.toString());snapshot?.let{bitmap->File(directory,"$name.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}}
    }
   }catch(_:Exception){}finally{snapshot?.recycle();traceWriting.set(false)}
  }
 }
 override fun close(){onMain{if(closed)return@onMain;closed=true;main.removeCallbacks(cleanup);stop();resultListener=null;statusListener=null;diagnosticListener=null;photoCapture=null;if(android.os.Build.VERSION.SDK_INT>=29)thermalListener?.let{power.removeThermalStatusListener(it)};worker.execute{runBlocking{backend?.release()};backend=null};worker.shutdown();traceWorker.shutdown()}}
}
