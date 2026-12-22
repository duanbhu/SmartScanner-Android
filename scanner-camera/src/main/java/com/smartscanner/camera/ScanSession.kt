package com.smartscanner.camera

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import com.smartscanner.core.*
import com.smartscanner.engine.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Each invocation counts delivery; host network failures never cause automatic duplicate callbacks. */
fun interface ScanResultListener { fun onResult(result:ScanResult) }
data class ScanResult(val eventID:String,val phone:String?,val virtualNumber:String?,val privacyNumber:String?,val barcode:String?,val qrcode:String?,val confidence:Double,val confirmationCount:Int,val confirmationMethod:String,val roiUri:Uri?=null,val pictureUri:Uri?=null,
 val orderNumber:String?=null,val barcodeFormat:String?=null,val ocrEngine:OcrEngine?=null,val barcodeEngine:BarcodeEngine?=null) {
 val virtualMainNumber get() = virtualNumber?.substringBefore("转")
 val extensionNumber get() = virtualNumber?.substringAfter("转", "")?.takeIf { it.isNotEmpty() }
}
fun interface ScanStatusListener { fun onStatus(status:String) }
fun interface ScanDiagnosticListener { fun onFrame(frameID:Long,latencyMs:Double,inferenceMs:Long,candidates:Int,windowMs:Double) }

private fun ScanEvent.toResult(config: ScanConfiguration, roi: Uri? = null, picture: Uri? = null): ScanResult {
 fun value(kind: ScanKind) = candidates.firstOrNull { it.kind == kind }?.value
 val code = candidates.firstOrNull { it.kind.isCode }
 return ScanResult(id.toString(), value(ScanKind.phone), value(ScanKind.virtual), value(ScanKind.privacy),
     value(ScanKind.barcode), value(ScanKind.qrcode), candidates.minOf { it.confidence }, hits, method, roi, picture,
     code?.value?.takeIf { config.requiresOrderNumber }, code?.barcodeFormat, config.ocrEngine, config.barcodeEngine)
}

/** Bitmap must be upright and remain alive through the synchronous background call. */
fun recognizeImage(context: Context, image: Bitmap, configuration: ScanConfiguration): ScanResult? {
 check(Looper.myLooper() != Looper.getMainLooper()) { "Image recognition runs on a background thread" }
 val config = configuration.snapshot()
 config.validateEngines()
 config.validate()
 val codes = config.barcodeEngine?.let { engine ->
  RecognitionBackends.createBarcode(engine).use { it.decodeCodes(image, config.kinds, config.barcodeFormats, config.detectMultipleCodes) }
 }.orEmpty()
 val lines = config.ocrEngine?.let { engine ->
  RecognitionBackends.create(context.applicationContext, engine).use { backend ->
   if (backend is PhoneRecognitionBackend && config.kinds == ScanScenario.PHONE_OR_VIRTUAL.kinds)
    backend.recognizePhones(image, config, allowRetry = true).lines
   else backend.recognizeText(image)
  }
 }.orEmpty()
 val parsed = NumberParser.extract(lines, config.supportsLineBreaks, Box(0.0, 0.0, image.width.toDouble(), image.height.toDouble()),
     phoneLineBreaks = config.phoneLineBreaks, extensionLineBreaks = config.extensionLineBreaks)
 return ScanCore.recognizeStill(parsed.copy(candidates = parsed.candidates + codes), config)?.toResult(config)
}

/** Retain this model across configuration changes; it never retains an Activity, view or lifecycle owner. */
class ScannerViewModel(application:Application):AndroidViewModel(application) {
 val session=ScanSession(application)
 override fun onCleared(){session.close()}
}
class ScanSession(context: Context):AutoCloseable {
 private val app=context.applicationContext
 private val main=Handler(Looper.getMainLooper())
 private val worker=Executors.newSingleThreadExecutor()
 private val traceWorker=Executors.newSingleThreadExecutor()
 private val traceWriting=AtomicBoolean(false)
 private val traceHistory=ArrayDeque<JSONObject>()
 private val admitted=AtomicBoolean(false)
 private data class PendingFrame(val run: () -> Unit, val release: () -> Unit)
 private val pendingFrameLock = Any()
 private var pendingFrame: PendingFrame? = null
 @Volatile private var frameGeneration = 0L

 private fun acquire(frame: PendingFrame) {
  val runNow = synchronized(pendingFrameLock) {
   if (admitted.compareAndSet(false, true)) true else {
    pendingFrame?.release?.invoke()
    pendingFrame = frame
    false
   }
  }
  if (runNow) frame.run()
 }

 private fun releaseAdmission() {
  val next = synchronized(pendingFrameLock) {
   val next = pendingFrame
   pendingFrame = null
   if (next == null) admitted.set(false)
   next
  }
  next?.run?.invoke()
 }

 private fun discardPendingFrame() = synchronized(pendingFrameLock) {
  frameGeneration++
  pendingFrame?.release?.invoke()
  pendingFrame = null
 }
 @Volatile private var latestCaptured=Double.NEGATIVE_INFINITY
 private val retryBudget=LocalRetryBudget()
 private val phoneDetection=AdaptivePhoneDetection()
 private var backend:RecognitionBackend?=null // worker-owned; never replaced concurrently
 private var backendEngine:OcrEngine?=null
 private var codeBackend:BarcodeRecognitionBackend?=null
 private var codeBackendEngine:BarcodeEngine?=null
 var barcodeEngine:BarcodeEngine?=null; private set
 private fun codes(engine:BarcodeEngine):BarcodeRecognitionBackend {
  if(codeBackendEngine!=engine){codeBackend?.close();codeBackend=null;codeBackendEngine=null}
  return codeBackend?:RecognitionBackends.createBarcode(engine).also{codeBackend=it;codeBackendEngine=engine}
 }
 var ocrEngine:OcrEngine?=null; private set
 private var engineError:EngineUnavailableException?=null
 private fun backend(engine:OcrEngine):RecognitionBackend {
  if(backendEngine!=engine){backend?.close();backend=null;backendEngine=null}
  return backend?:RecognitionBackends.create(app,engine).also{backend=it;backendEngine=engine}
 }
 private var core=ScanCore(ScanConfiguration())
 private var config=core.configuration.snapshot()
 internal val adaptivePhone get()=isConfigured && ocrEngine==OcrEngine.PPOCR && config.kinds==ScanScenario.PHONE_OR_VIRTUAL.kinds
 internal val isCodeOnly:Boolean get()=isConfigured && config.kinds.all { it.isCode }
 /** Snapshot requests retain the Bitmap path; OCR/mixed/ML Kit never enter direct-Y. */
 internal val usesDirectLuminance:Boolean get()=isCodeOnly&&barcodeEngine==BarcodeEngine.ZXING_CPP&&!config.includeROISnapshot
 internal var cameraInputChanged:(()->Unit)?=null
 var isConfigured=false; private set
 private var active=false
 private var stopped=false
 private var closed=false
 private var manuallyPaused=false
 private var foreground=true
 private var lastDispatch=Double.NEGATIVE_INFINITY
 var lastError:Throwable?=engineError; private set
 private var failures=0
 private val cleanup=object:Runnable{override fun run(){if(!closed){core.cleanup((SystemClock.elapsedRealtimeNanos()/1000000.0));main.postDelayed(this,1000)}}}
 private var previousStatus=""
 private var lastTrace=Double.NEGATIVE_INFINITY
 var resultListener:ScanResultListener?=null
 var statusListener:ScanStatusListener?=null
 var diagnosticListener:ScanDiagnosticListener?=null
 /** Main-thread numeric layout/confirmation metrics; does not include text or images. */
 var performanceListener:((Map<String,Double>)->Unit)?=null
 /** Opt-in mixed scanning diagnostics including decoded values. Disabled by default. */
 var pairDiagnosticListener: ((Map<String, Any>) -> Unit)? = null
 /** Called on main; the supplied callback must run on main. Core validates the event again. */
 var photoCapture:((callback:(Uri?)->Unit)->Unit)?=null
 var fileProviderAuthority:String=app.packageName+".smartscanner.files"
 private val power=app.getSystemService(Context.POWER_SERVICE) as PowerManager
 @Volatile private var thermal=if(android.os.Build.VERSION.SDK_INT>=29)power.currentThermalStatus else 0
 private val thermalListener=if(android.os.Build.VERSION.SDK_INT>=29)PowerManager.OnThermalStatusChangedListener { state->onMain { thermal=state;if(state>=PowerManager.THERMAL_STATUS_CRITICAL){suspend();status("thermalPaused")}else if(foreground&&!manuallyPaused&&!stopped&&engineError==null)active=true } }else null
 init {main.postDelayed(cleanup,1000);if(android.os.Build.VERSION.SDK_INT>=29)thermalListener?.let {power.addThermalStatusListener(it)}}
 private fun onMain(block:()->Unit){if(Looper.myLooper()==Looper.getMainLooper())block()else main.post(block)}
 fun configure(configuration: ScanConfiguration) {
  val c = configuration.snapshot()
  c.validate()
  c.validateEngines()
  onMain{
   check(!closed)
   val previousInput=Triple(isCodeOnly,usesDirectLuminance,adaptivePhone)
   val selectedEngine = c.ocrEngine
   val selectedBarcode = c.barcodeEngine
   val error = selectedEngine?.let(RecognitionBackends::availabilityError)
       ?: selectedBarcode?.let(RecognitionBackends::barcodeAvailabilityError)
   discardPendingFrame()
   core.reset(c);config=c;isConfigured=true;ocrEngine=selectedEngine;this.barcodeEngine=selectedBarcode;engineError=error;lastError=error;failures=0;retryBudget.resetSession()
   // Queue teardown even if the new configuration never receives a frame.
   worker.execute{
    if(backendEngine!=selectedEngine){backend?.close();backend=null;backendEngine=null}
    if(codeBackendEngine!=selectedBarcode){codeBackend?.close();codeBackend=null;codeBackendEngine=null}
   }
   active=error==null&&foreground&&!manuallyPaused&&!stopped&&thermal<4
   if(previousInput!=Triple(isCodeOnly,usesDirectLuminance,adaptivePhone))cameraInputChanged?.invoke()
   status(when{error!=null->"failed: EngineUnavailableException";stopped->"stopped";thermal>=4->"thermalPaused";!active->"paused";else->"scanning"})
  }
 }
 fun start(){onMain {check(!closed);if(!isConfigured)return@onMain;if(engineError!=null){lastError=engineError;active=false;status("failed: EngineUnavailableException");return@onMain};if(stopped){core.invalidate(true,true);retryBudget.resetSession();stopped=false};manuallyPaused=false;active=foreground&&thermal<4;status("scanning")}}
 fun pause(){onMain{manuallyPaused=true;suspend()}}
 fun resume(){start()}
 fun stop(){onMain{stopped=true;suspend();status("stopped")}}
 fun rescanCurrentTarget(){onMain{discardPendingFrame();core.invalidate(true,true)}}
 internal fun foreground(value:Boolean){onMain{foreground=value;if(!value)suspend()else if(!manuallyPaused&&!stopped&&thermal<4&&engineError==null)active=true}}
 private fun suspend(){active=false;discardPendingFrame();core.invalidate();status("paused")}
 private fun interval()=maxOf(config.recognitionIntervalMs,if(thermal>=3)500.0 else if(thermal>=2)300.0 else 0.0)
 private fun status(value:String){if(previousStatus!=value){previousStatus=value;statusListener?.onStatus(value)}}
 private data class Work(val roi:Bitmap,val full:Bitmap?,val observation:ScanObservation,val ticket:ScanTicket,val elapsed:Long,val uri:Uri?,val scene:SceneFingerprint,val snapshot:ScanConfiguration,val engine:OcrEngine?,val supportsLocalRefinement:Boolean)
 private fun nowMs()=SystemClock.elapsedRealtimeNanos()/1000000.0
 internal data class LuminanceInput(val image:LuminanceFrame,val scene:SceneFingerprint)
 /** Same admission/confirmation generation as Bitmap frames, with no full-size Bitmap. */
 internal fun tryLuminanceFrame(capturedMs:Double,convert:()->LuminanceInput,release:()->Unit){
  latestCaptured=maxOf(latestCaptured,capturedMs)
  val generation = frameGeneration
  acquire(PendingFrame({ main.post {
   if(generation != frameGeneration||!usesDirectLuminance||!active||closed||core.completed||capturedMs-lastDispatch<interval()||nowMs()-capturedMs>config.maxFrameAgeMs){release();releaseAdmission();return@post}
   lastDispatch=capturedMs;val ticket=core.ticket(capturedMs);val snapshot=config.snapshot();val selectedCodes=barcodeEngine
   worker.execute{
    var released=false
    try{
     val conversionStart=nowMs();val input=convert();val conversionMs=nowMs()-conversionStart
     released=true;release() // Y pixels have been copied; return the camera buffer before decoding.
     val decoder=codes(checkNotNull(selectedCodes))
     val luminance=decoder as? LuminanceBarcodeBackend?:throw IllegalStateException("ZXing direct-Y backend unavailable")
     val start=nowMs();val candidates=luminance.decodeLuminance(input.image,snapshot.kinds,snapshot.barcodeFormats,snapshot.detectMultipleCodes);val elapsed=nowMs()-start
     val observation=ScanObservation(candidates).also{it.layoutMetrics=mapOf(
      "frameConversionMs" to conversionMs,"barcodeTotalMs" to elapsed,"barcodeCandidates" to candidates.size.toDouble(),
      "barcodeWidth" to input.image.width.toDouble(),"barcodeHeight" to input.image.height.toDouble(),
     )+((decoder as? BarcodeDecodeDiagnostics)?.lastDecodeMetrics?:emptyMap())}
     main.post{try{finish(observation,ticket,elapsed.toLong(),null,input.scene,null)}finally{releaseAdmission()}}
    }catch(error:Throwable){main.post{if(active&&core.accepts(ticket)){lastError=error;if(error is EngineUnavailableException)engineError=error;failures++;if(error is EngineUnavailableException||failures>=5){suspend();status("failed: ${error.javaClass.simpleName}")}else status("frameFailed")};releaseAdmission()}}
    finally{if(!released)release()}
   }
  } }, release))
 }
 internal data class BitmapFrame(val text: Bitmap, val preview: Bitmap = text, val textLeft: Int = 0, val textTop: Int = 0)

 internal fun tryFrame(capturedMs:Double,convert:()->BitmapFrame,release:()->Unit) {
  latestCaptured=maxOf(latestCaptured,capturedMs)
  val generation = frameGeneration
  acquire(PendingFrame({ main.post {
   if(generation != frameGeneration||!active||closed||core.completed||capturedMs-lastDispatch<interval()||nowMs()-capturedMs>config.maxFrameAgeMs){release();releaseAdmission();return@post}
   lastDispatch=capturedMs;val ticket=core.ticket(capturedMs);val snapshot=config.snapshot();val selectedEngine=ocrEngine;val selectedCodes=barcodeEngine;val writeSnapshot=snapshot.includeROISnapshot&&core.pendingCount==0
   worker.execute {
    var roi:Bitmap?=null;var full:Bitmap?=null;var handed=false;var released=false
    try {
     val conversionStart=nowMs();val images=convert();roi=images.text;full=images.preview;val conversionMs=nowMs()-conversionStart
     released=true;release()
     val start=nowMs()
     val decoder = selectedCodes?.let(::codes)
     val recognizer = selectedEngine?.let(::backend)
     val small=Bitmap.createScaledBitmap(roi!!,16,8,true);val pixels=IntArray(128);small.getPixels(pixels,0,16,0,0,16,8)
     val luma=DoubleArray(128){i->val p=pixels[i];(.299*((p shr 16)and 255)+.587*((p shr 8)and 255)+.114*(p and 255))/255}
     val scene=SceneFingerprint(luma)
     if(small!==roi)small.recycle()
     val adaptive = recognizer is AdaptivePhoneBackend && snapshot.kinds == ScanScenario.PHONE_OR_VIRTUAL.kinds
     val detailed = adaptive && phoneDetection.begin(ticket, scene, maxOf(roi.width, roi.height),
         thermal, AdaptivePhoneDetection.hasDetail(luma))
     val codeImage = images.preview
     fun decode(): Pair<List<ScanCandidate>, Double> {
      if (decoder == null) return emptyList<ScanCandidate>() to 0.0
      val start = nowMs()
      val codes = decoder.decodeCodes(codeImage, snapshot.kinds, snapshot.barcodeFormats, snapshot.detectMultipleCodes)
      return codes to (nowMs() - start)
     }
     fun recognize(): Pair<ScanObservation, Double> {
      if (recognizer == null) return ScanObservation(emptyList()) to 0.0
      val start = nowMs()
      val parsed = recognizeFrameText(recognizer, roi, snapshot, thermal <= 1, detailed)
      return parsed to (nowMs() - start)
     }
     val (codeResult, textResult) = if (snapshot.parallelRecognition && decoder != null && recognizer != null && thermal <= 1) {
      runBlocking {
       val code = async(Dispatchers.Default) { decode() }
       val text = async(Dispatchers.Default) { recognize() }
       code.await() to text.await()
      }
     } else {
      decode() to recognize()
     }
     val (decoded, codeMs) = codeResult
     val (parsed, textMs) = textResult
     var observation = parsed
     val localRefinement = !detailed && recognizer?.supportsLocalRefinement == true && parsed.layoutMetrics["lineRetryCount"] == null
     val phoneMetrics = if (adaptive) mapOf("detLimit" to if (detailed) 960.0 else 640.0,
         "roiWidth" to roi.width.toDouble(), "roiHeight" to roi.height.toDouble()) else emptyMap()
     val metrics = observation.layoutMetrics + phoneMetrics + mapOf(
         "barcodeWidth" to codeImage.width.toDouble(), "barcodeHeight" to codeImage.height.toDouble(),
         "barcodeTotalMs" to codeMs, "barcodeCandidates" to decoded.size.toDouble(), "textTotalMs" to textMs,
         "queueMs" to conversionStart - ticket.capturedMs,
         "ocrEngine" to (selectedEngine?.ordinal?.plus(1)?.toDouble() ?: 0.0),
         "barcodeEngine" to (selectedCodes?.ordinal?.plus(1)?.toDouble() ?: 0.0)
     ) + ((decoder as? BarcodeDecodeDiagnostics)?.lastDecodeMetrics ?: emptyMap())
     // OCR positions are relative to the crop, including during local refinement.
     val positionedCodes = if (images.textLeft == 0 && images.textTop == 0) decoded else decoded.map { candidate ->
      val box = candidate.box
      if (box.empty) candidate else candidate.copy(box = box.copy(x = box.x - images.textLeft, y = box.y - images.textTop))
     }
     observation = observation.copy(candidates = observation.candidates + positionedCodes).also { it.layoutMetrics = metrics }
     observation.layoutMetrics=observation.layoutMetrics+mapOf("frameConversionMs" to conversionMs)
     var uri:Uri?=null
     if(writeSnapshot){val dir=File(app.cacheDir,"smartscanner").apply{mkdirs()};val file=File(dir,"roi.jpg");file.outputStream().use{roi!!.compress(Bitmap.CompressFormat.JPEG,90,it)};uri=FileProvider.getUriForFile(app,fileProviderAuthority,file)}
     val work=Work(roi!!,full,observation,ticket,(nowMs()-start).toLong(),uri,scene,snapshot,selectedEngine,localRefinement)
     handed=true;main.post{acceptRaw(work)}
    }catch(error:Throwable){main.post{if(active&&core.accepts(ticket)){lastError=error;if(error is EngineUnavailableException)engineError=error;failures++;if(error is EngineUnavailableException||failures>=5){suspend();status("failed: ${error.javaClass.simpleName}")}else status("frameFailed")};releaseAdmission()}}
    finally{if(!handed){roi?.recycle();if(full!==roi)full?.recycle()};if(!released)release()}
   }
  } }, release))
 }
 private fun dispose(w:Work){w.roi.recycle();if(w.full!==w.roi)w.full?.recycle();releaseAdmission()}
 private fun acceptRaw(w:Work){
  if(!active||closed||!core.accepts(w.ticket)){dispose(w);return}
  retryBudget.recordRegular(w.elapsed.toDouble());val now=nowMs();core.observeRisks(w.observation,w.ticket,now)
  val retry=core.retryRequest();val newer=latestCaptured>w.ticket.capturedMs&&latestCaptured-lastDispatch>=interval()
  val deadline=retryBudget.deadline(w.ticket.capturedMs,now,w.snapshot.maxFrameAgeMs,thermal<=1,newer)
  if(w.supportsLocalRefinement&&retry!=null&&deadline!=null&&core.reserveRetry(retry)){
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
   val replacements=backend(checkNotNull(w.engine)).recognizeText(scaled).map{val b=it.box;it.copy(box = Box(b.x/2+x,b.y/2+y,b.width/2,b.height/2))}
   if(replacements.isEmpty())return w.observation
   val rect=Box(x.toDouble(),y.toDouble(),(right-x).toDouble(),(bottom-y).toDouble())
   val retained=w.observation.sourceLines.filter{!it.box.intersects(rect)}
   val parsed=NumberParser.extract(retained+replacements,w.snapshot.supportsLineBreaks,w.observation.imageBounds,w.observation.clippedBoxes,phoneLineBreaks=w.snapshot.phoneLineBreaks,extensionLineBreaks=w.snapshot.extensionLineBreaks)
   return w.observation.reconcilingLocal(parsed.copy(candidates=parsed.candidates+w.observation.candidates.filter{it.kind==ScanKind.barcode||it.kind==ScanKind.qrcode}).also{it.layoutMetrics=w.observation.layoutMetrics+parsed.layoutMetrics})
  }finally{if(scaled!==crop)scaled.recycle();if(crop!==w.roi)crop.recycle()}
 }
 private fun finish(input:ScanObservation,t:ScanTicket,elapsed:Long,uri:Uri?,scene:SceneFingerprint,image:Bitmap?) {
  if(!active||!core.accepts(t))return
  failures=0;lastError=null;val now=(SystemClock.elapsedRealtimeNanos()/1000000.0)
  val o = if (adaptivePhone) phoneDetection.review(input) else input
  val event=core.consume(o,t,now,interval(),scene)
  if(adaptivePhone && now-t.capturedMs<=config.maxFrameAgeMs)
   phoneDetection.finish(t,o,core)
  status(core.processingLimited?:"scanning")
  if(image!=null)trace(o,image,t,event,now)
  diagnosticListener?.onFrame(t.frame,now-t.capturedMs,elapsed,core.candidateCount,core.effectiveWindowMs)
  val mixed = config.pairsOrderAndNumber
  if (performanceListener != null || (mixed && pairDiagnosticListener != null)) {
   val metrics = o.layoutMetrics + core.performanceMetrics + mapOf(
    "frameID" to t.frame.toDouble(), "frameLatencyMs" to now-t.capturedMs,
    "eventCreated" to if(event!=null) 1.0 else 0.0, "callbackDelivered" to 0.0,
    "deliveryStateCode" to core.deliveryStateCode)
   if (mixed) pairDiagnosticListener?.invoke(core.pairDiagnostics(o) + mapOf(
    "phase" to "frame", "frameID" to t.frame, "eventCreated" to (event != null), "metrics" to metrics))
   performanceListener?.invoke(metrics)
  }
  if(event==null||!active||!core.accepts(t))return
  fun deliver(picture:Uri?) {
   onMain {
    val listener=resultListener
    if(!active||listener==null){core.cancel(event.id);return@onMain}
    if(core.deliver(event.id)==null)return@onMain
    val callbackStart = nowMs()
    listener.onResult(event.toResult(config, uri, picture))
    if (mixed) pairDiagnosticListener?.invoke(mapOf(
     "phase" to "delivery", "frameID" to t.frame, "generation" to t.generation,
     "values" to event.candidates.map { it.value }, "frameToCallbackMs" to callbackStart-t.capturedMs,
     "callbackMs" to nowMs()-callbackStart))
    if(event.candidates.any{it.kind==ScanKind.barcode||it.kind==ScanKind.qrcode})performanceListener?.invoke(o.layoutMetrics+mapOf("frameID" to t.frame.toDouble(),"eventCreated" to 0.0,"callbackDelivered" to 1.0,"deliveryStateCode" to 4.0,"frameToCallbackMs" to nowMs()-t.capturedMs))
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
 override fun close(){onMain{if(closed)return@onMain;closed=true;main.removeCallbacks(cleanup);stop();resultListener=null;statusListener=null;diagnosticListener=null;performanceListener=null;pairDiagnosticListener=null;photoCapture=null;if(android.os.Build.VERSION.SDK_INT>=29)thermalListener?.let{power.removeThermalStatusListener(it)};worker.execute{backend?.close();backend=null;backendEngine=null;codeBackend?.close();codeBackend=null;codeBackendEngine=null};worker.shutdown();traceWorker.shutdown()}}
}
