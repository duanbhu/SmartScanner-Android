package com.smartscanner.core

import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class ScanKind { phone, privacy, virtual, barcode, qrcode }
enum class ScanMode { continuous, singleShot }
data class Box @JvmOverloads constructor(val x: Double=0.0,val y:Double=0.0,val width:Double=0.0,val height:Double=0.0)
data class ScanLine @JvmOverloads constructor(val text:String,val confidence:Double,val box:Box=Box(),val characterConfidences:List<Double> = emptyList(),val characterPositions:List<Double> = emptyList()) { internal var partitionSource:Int?=null;internal var partitionIndex:Int?=null }
data class ScanCandidate @JvmOverloads constructor(val kind:ScanKind,val value:String,val confidence:Double,val direct:Boolean,val box:Box=Box(),val barcodeFormat:String?=null) { val key:String get() = "${kind.name}:$value" }
data class ScanObservation @JvmOverloads constructor(val candidates:List<ScanCandidate>,val extensionBases:Set<String> = emptySet(),val sceneChanged:Boolean=false,val fields:List<ScanField> = emptyList(),val sourceLines:List<ScanLine> = emptyList(),val imageBounds:Box=Box(),val clippedBoxes:List<Box> = emptyList()) { var layoutMetrics:Map<String,Double> = emptyMap() }
data class ScanTicket(val session:UUID,val generation:Long,val frame:Long,val capturedMs:Double)
data class ScanEvent(val id:UUID,val ticket:ScanTicket,val candidates:List<ScanCandidate>,val hits:Int,val method:String,val fieldID:UUID?=null,val fieldRevision:Long=0) {
    internal var sourceScene:SceneFingerprint?=null
}
/** Mutable builder; the session takes a defensive snapshot at reset/start. Java can use setters. */
class ScanConfiguration {
    var kinds:Set<ScanKind> = setOf(ScanKind.phone,ScanKind.virtual)
    var mode = ScanMode.continuous
    var highConfidenceThreshold = 0.95
    var minimumCandidateConfidence = 0.50
    var minimumConfirmations = 3
    var confirmations:Map<ScanKind,Int> = emptyMap()
    var recognitionIntervalMs = 200.0
    var candidateWindowMs = 2000.0
    var maxCandidateWindowMs = 6000.0
    var maxFrameAgeMs = 2000.0
    var targetLostResetMs = 800.0
    var candidateCapacity = 32
    var eventCapacity = 16
    var supportsLineBreaks = false
    var phoneLineBreaks:Boolean? = null
    var extensionLineBreaks:Boolean? = null
    var secretSheet = false
    var includeROISnapshot = false
    var needAutoPhoto = false
    /** Codes are decoder-validated and return on one frame by default; OCR still votes. */
    fun hits(kind:ScanKind) = confirmations[kind] ?: if(kind==ScanKind.barcode||kind==ScanKind.qrcode)1 else minimumConfirmations
    fun validate() {
        require(kinds.isNotEmpty() && highConfidenceThreshold in 0.0..1.0 && minimumCandidateConfidence in 0.0..highConfidenceThreshold)
        require(minimumConfirmations>=2 && confirmations.all { (kind,hits)->hits>=if(kind==ScanKind.barcode||kind==ScanKind.qrcode)1 else 2 })
        require(listOf(recognitionIntervalMs,candidateWindowMs,maxCandidateWindowMs,maxFrameAgeMs,targetLostResetMs).all {it.isFinite()})
        require(recognitionIntervalMs>0 && candidateWindowMs>0 && maxCandidateWindowMs>=candidateWindowMs && maxFrameAgeMs>0 && targetLostResetMs>=0)
        require(candidateCapacity>0 && eventCapacity>0 && kinds.all { (hits(it)-1)*recognitionIntervalMs+200 <= maxCandidateWindowMs })
        require(!(ScanKind.qrcode in kinds && kinds.any { it in setOf(ScanKind.phone,ScanKind.privacy,ScanKind.virtual) })) { "QR/text combination is not supported" }
        require(!(ScanKind.barcode in kinds && kinds.any {it in setOf(ScanKind.phone,ScanKind.privacy,ScanKind.virtual)}) || secretSheet)
        require(!secretSheet || (ScanKind.barcode in kinds && ScanKind.virtual !in kinds))
    }
    fun snapshot() = ScanConfiguration().also {
        it.phoneLineBreaks=phoneLineBreaks;it.extensionLineBreaks=extensionLineBreaks
        it.kinds=kinds.toSet();it.mode=mode;it.highConfidenceThreshold=highConfidenceThreshold;it.minimumCandidateConfidence=minimumCandidateConfidence
        it.minimumConfirmations=minimumConfirmations;it.confirmations=confirmations.toMap();it.recognitionIntervalMs=recognitionIntervalMs
        it.candidateWindowMs=candidateWindowMs;it.maxCandidateWindowMs=maxCandidateWindowMs;it.maxFrameAgeMs=maxFrameAgeMs
        it.targetLostResetMs=targetLostResetMs;it.candidateCapacity=candidateCapacity;it.eventCapacity=eventCapacity;it.supportsLineBreaks=supportsLineBreaks
        it.secretSheet=secretSheet;it.includeROISnapshot=includeROISnapshot;it.needAutoPhoto=needAutoPhoto
    }
}
/** Single-owner deterministic core: the Android coordinator invokes every method on main. */
class ScanCore(config:ScanConfiguration) {
    var configuration = config.snapshot(); private set
    var session:UUID = UUID.randomUUID(); private set
    var generation = 0L; private set
    var completed = false; private set
    var processingLimited:String?=null; private set
    var effectiveWindowMs=2000.0; private set
    val candidateCount get()=pool.size
    val pendingCount get()=pending.size
    private data class Vote(val frame:Long,val time:Double)
    private data class Entry(val votes:MutableList<Vote>,var seen:Double,val fieldID:UUID?,var box:Box)
    private val pool=linkedMapOf<String,Entry>()
    private val pending=linkedMapOf<UUID,ScanEvent>()
    private var deliveredKey:String?=null
    private var observedKey:String?=null
    private var decision="scanning"
    private var lostStart:Double?=null
    private var lostFrames=0
    private val hintFrames=mutableMapOf<String,Int>()
    private val hintSeen=mutableMapOf<String,Double>()
    private val latencies=mutableListOf<Double>()
    private val gaps=mutableListOf<Double>()
    private var lastCapture:Double?=null
    private var lastFrame=0L
    private var nextFrame=0L
    private var referenceScene:SceneFingerprint?=null
    private val fieldTracker=FieldTracker()
    private var activeField:Pair<ScanField,FieldTracker.Record>?=null
    private var confirmationMs=0.0
    private var lastLayoutReason=0.0
    private var lastInputKinds:Set<ScanKind> = emptySet()
    /** Numeric diagnostics safe to persist: no candidate keys, raw text or identifiers. */
    val performanceMetrics:Map<String,Double> get()=mapOf("confirmationMs" to confirmationMs,"voteMax" to (pool.values.maxOfOrNull{it.votes.size}?:0).toDouble(),"trackedFieldCount" to fieldTracker.count.toDouble(),"pendingCount" to pending.size.toDouble(),"decisionReasonCode" to when {decision=="multipleTargets"->8.0;decision=="waitingForConfirmations"->10.0;decision=="fieldIncomplete"||decision=="recovering"->if(lastInputKinds==setOf(ScanKind.privacy)&&ScanKind.privacy !in configuration.kinds)2.0 else if(lastLayoutReason>0)lastLayoutReason else 6.0;decision=="noCandidate"&&lastInputKinds.isNotEmpty()&&lastInputKinds.intersect(configuration.kinds).isEmpty()->if(lastInputKinds==setOf(ScanKind.privacy))2.0 else 9.0;decision=="noCandidate"->if(lastLayoutReason>0)lastLayoutReason else 1.0;else->0.0})
    val trackedFieldCount get()=fieldTracker.count
    /** 0 scanning, 1 waiting for votes, 2 pending callback, 3 suppressed duplicate, 4 delivered. */
    val deliveryStateCode get()=when(decision){"waitingForConfirmations"->1.0;"pending"->2.0;"duplicateTarget"->3.0;"delivered"->4.0;else->0.0}
    val diagnosticState:Map<String,Any> get()=mapOf("status" to (processingLimited?:"scanning"),"decision" to decision,"deliveredKey" to (deliveredKey?:""),"observedKey" to (observedKey?:""),"activeField" to (activeField?.second?.id?.toString()?:""),"votes" to pool.mapValues{it.value.votes.size},"pending" to pending.size,"fields" to fieldTracker.diagnosticRecords)
    init { configuration.validate() }
    fun ticket(capturedMs:Double)=ScanTicket(session,generation,++nextFrame,capturedMs)
    fun accepts(ticket:ScanTicket)=ticket.session==session && ticket.generation==generation && !completed
    @JvmOverloads fun invalidate(resetDelivered:Boolean=false,newSession:Boolean=false) {
        generation++;pool.clear();pending.clear();hintFrames.clear();hintSeen.clear();latencies.clear();gaps.clear();lastCapture=null;lastFrame=0;observedKey=null;lostStart=null;lostFrames=0;processingLimited=null;decision="scanning"
        if(resetDelivered){deliveredKey=null;completed=false;referenceScene=null};if(newSession){session=UUID.randomUUID();fieldTracker.reset();activeField=null;referenceScene=null}
    }
    fun reset(config:ScanConfiguration){config.validate();configuration=config.snapshot();invalidate(true);fieldTracker.reset();activeField=null}
    fun cleanup(nowMs:Double){pool.values.forEach {e->e.votes.removeAll {nowMs-it.time>configuration.maxCandidateWindowMs}};pool.entries.removeAll {it.value.votes.isEmpty()};hintSeen.keys.toList().filter {nowMs-(hintSeen[it]?:nowMs)>configuration.maxCandidateWindowMs}.forEach {hintSeen.remove(it);hintFrames.remove(it)}}
    fun cancel(id:UUID){pending.remove(id)}
    fun deliver(id:UUID):ScanEvent? {
        val event=pending.remove(id)?:return null
        if(!accepts(event.ticket))return null
        if(event.fieldID!=null&&!fieldTracker.allows(event.fieldID,event.fieldRevision))return null
        event.sourceScene?.let{referenceScene=it}
        deliveredKey=key(event.candidates);event.candidates.forEach{pool.remove(it.key)};event.fieldID?.let{fieldTracker.didDeliver(it)};decision="delivered";lostStart=null;lostFrames=0
        if(configuration.mode==ScanMode.singleShot){completed=true;pending.clear()}
        return event
    }
    private fun key(c:List<ScanCandidate>)=c.map {it.key}.sorted().joinToString("|")
    private fun p95(v:List<Double>)=if(v.isEmpty())0.0 else v.sorted()[min(v.size-1,ceil(v.size*.95).toInt()-1)]
    fun observeRisks(o:ScanObservation,t:ScanTicket,now:Double){
        if(!accepts(t)||now<t.capturedMs||now-t.capturedMs>configuration.maxFrameAgeMs||o.fields.isEmpty())return
        val voting=pool.values.filter{e->e.votes.any{now-it.time<=configuration.maxCandidateWindowMs}}.mapNotNull{it.fieldID}.toSet()
        val selected=fieldTracker.observe(o,configuration.kinds,now,pending.values.mapNotNull{it.fieldID}.toSet(),voting)
        val revoked=fieldTracker.invalidated
        if(revoked.isNotEmpty())pending.entries.removeAll{it.value.fieldID in revoked}
        val resetVotes=fieldTracker.voteInvalidated
        if(resetVotes.isNotEmpty())pool.entries.removeAll{it.value.fieldID in resetVotes}
        activeField=selected
    }
    fun retryRequest()=fieldTracker.retry()
    fun reserveRetry(retry:FieldRetry)=fieldTracker.reserve(retry)
    fun acceptsRetry(retry:FieldRetry)=fieldTracker.valid(retry)
    @JvmOverloads fun consume(o:ScanObservation,t:ScanTicket,nowMs:Double,actualIntervalMs:Double=configuration.recognitionIntervalMs):ScanEvent? {
        return consumeFrame(o,t,nowMs,actualIntervalMs,null)
    }
    fun consume(o:ScanObservation,t:ScanTicket,nowMs:Double,actualIntervalMs:Double,scene:SceneFingerprint):ScanEvent? {
        return consumeFrame(o,t,nowMs,actualIntervalMs,scene)
    }
    private fun consumeFrame(input:ScanObservation,t:ScanTicket,nowMs:Double,actualIntervalMs:Double,scene:SceneFingerprint?):ScanEvent? {
        val started=System.nanoTime()
        return try { lastInputKinds=input.candidates.map{it.kind}.toSet();lastLayoutReason=input.layoutMetrics["layoutReasonCode"]?:0.0;consumeFrameImpl(input,t,nowMs,actualIntervalMs,scene) } finally { confirmationMs=(System.nanoTime()-started)/1_000_000.0 }
    }
    private fun consumeFrameImpl(input:ScanObservation,t:ScanTicket,nowMs:Double,actualIntervalMs:Double,scene:SceneFingerprint?):ScanEvent? {
        if(!accepts(t)||t.frame<=lastFrame)return null
        lastFrame=t.frame
        decision="scanning"
        val latency=nowMs-t.capturedMs;if(latency<0){decision="invalidTimestamp";return null}
        latencies.add(latency);if(latencies.size>32)latencies.removeAt(0)
        lastCapture?.let {if(t.capturedMs>it){gaps.add(t.capturedMs-it);if(gaps.size>32)gaps.removeAt(0)}};lastCapture=t.capturedMs
        val l=max(latency,p95(latencies));val g=max(l,max(p95(gaps),actualIntervalMs))
        val required=configuration.kinds.maxOf {l+(configuration.hits(it)-1)*g+200}
        effectiveWindowMs=min(configuration.maxCandidateWindowMs,max(configuration.candidateWindowMs,required))
        processingLimited=when {latency>configuration.maxFrameAgeMs->"frameTooOld";required>configuration.maxCandidateWindowMs->"windowInsufficient";else->null}
        cleanup(nowMs)
        if(latency>configuration.maxFrameAgeMs){decision="frameTooOld";return null}
        val o=scene?.let{input.copy(sceneChanged=it.differsFrom(referenceScene)).also{copy->copy.layoutMetrics=input.layoutMetrics}}?:input
        if(referenceScene==null&&(o.fields.isNotEmpty()||o.candidates.isNotEmpty()))referenceScene=scene
        if(o.fields.isEmpty()&&o.candidates.isEmpty()&&o.sceneChanged){
            if(lostStart==null)lostStart=nowMs;lostFrames++
            if(lostFrames>=3&&nowMs-lostStart!!>=configuration.targetLostResetMs){deliveredKey=null;observedKey=null;pool.clear();pending.clear();fieldTracker.reset();activeField=null;referenceScene=null;lostStart=null;lostFrames=0}
        }else{lostStart=null;lostFrames=0}
        observeRisks(o,t,nowMs)
        var inputs=o.candidates
        if(o.fields.isNotEmpty()){
            val chosen=activeField?:run{processingLimited="multipleTargets";decision="multipleTargets";return null}
            if(!fieldTracker.canConfirm(chosen.second.id,chosen.first)){processingLimited="fieldIncomplete";decision="fieldIncomplete";return null}
            val eligible=chosen.first.candidates.filter{it.kind in configuration.kinds&&it.confidence.isFinite()&&it.confidence>=configuration.minimumCandidateConfidence}
            if(eligible.isNotEmpty())fieldTracker.confirmClean(chosen.second.id,chosen.first,t.frame,nowMs,eligible.maxOf{configuration.hits(it.kind)},effectiveWindowMs)
            inputs=chosen.first.candidates+o.candidates.filter{it.kind==ScanKind.barcode||it.kind==ScanKind.qrcode}
        }
        val unique=linkedMapOf<String,ScanCandidate>()
        inputs.filter {it.kind in configuration.kinds && it.confidence.isFinite() && it.confidence>=configuration.minimumCandidateConfidence}.forEach {c->if(unique[c.key]==null||c.confidence>unique.getValue(c.key).confidence)unique[c.key]=c}
        val bases=unique.values.filter {it.kind==ScanKind.virtual}.map {it.value.take(11)}.toSet()
        unique.entries.removeAll {it.value.kind==ScanKind.phone && it.value.value in bases}
        val codes=unique.values.filter {it.kind==ScanKind.barcode||it.kind==ScanKind.qrcode}
        val numbers=unique.values.filter {it.kind!=ScanKind.barcode&&it.kind!=ScanKind.qrcode}
        if(numbers.size>1||codes.size>1){pending.clear();processingLimited="multipleTargets";decision="multipleTargets";return null}
        val candidates=if(configuration.secretSheet)numbers+codes else unique.values.toList()
        if(configuration.secretSheet&&(numbers.isEmpty()||codes.isEmpty())){pool.clear();return null}
        if(candidates.isEmpty()){decision="noCandidate";return null}
        val target=key(candidates)
        if(observedKey!=target){pending.entries.removeAll{key(it.value.candidates)!=target};observedKey=target}
        (if(o.fields.isEmpty())o.extensionBases else emptySet()).forEach {hintFrames[it]=0;hintSeen[it]=nowMs;pool.remove("phone:$it")}
        if(o.fields.isEmpty()&&ScanKind.virtual in configuration.kinds) {
            val phone=numbers.firstOrNull {it.kind==ScanKind.phone}
            if(phone!=null&&hintFrames.containsKey(phone.value)) {
                if(phone.value !in o.extensionBases){val clear=hintFrames.getValue(phone.value)+1;if(clear>=3)hintFrames.remove(phone.value)else hintFrames[phone.value]=clear}
                return null
            }
        }
        if(deliveredKey==target){decision="duplicateTarget";return null}
        if(pending.values.any {key(it.candidates)==target}){decision="pending";return null}
        if(pending.size>=configuration.eventCapacity){processingLimited="backpressure";decision="backpressure";return null}
        var count=Int.MAX_VALUE;var allDirect=true;var ready=true
        candidates.forEach {c->
            val n=configuration.hits(c.kind)
            val owner=if(o.fields.isEmpty())null else activeField?.second?.id
            var entry=pool[c.key]?:Entry(mutableListOf(),nowMs,owner,c.box)
            val samePlace=entry.box.empty||c.box.empty||(kotlin.math.abs(entry.box.cy-c.box.cy)<=max(entry.box.height,c.box.height)*.8&&kotlin.math.abs(entry.box.x-c.box.x)<=max(entry.box.width,c.box.width)*.6)
            if(entry.fieldID!=owner||!samePlace)entry=Entry(mutableListOf(),nowMs,owner,c.box)
            entry.votes.removeAll {nowMs-it.time>configuration.maxCandidateWindowMs}
            while(entry.votes.size>=n)entry.votes.removeAt(0)
            entry.votes.add(Vote(t.frame,t.capturedMs));entry.seen=nowMs;entry.box=c.box
            if(!pool.containsKey(c.key)&&pool.size>=configuration.candidateCapacity)pool.entries.minByOrNull {it.value.seen}?.let {pool.remove(it.key)}
            pool[c.key]=entry
            val window=min(configuration.maxCandidateWindowMs,max(configuration.candidateWindowMs,l+(n-1)*g+200))
            val votes=entry.votes.count {nowMs-it.time<=window}
            val direct=c.direct&&c.kind!=ScanKind.privacy&&!fieldTracker.recovering(owner)&&c.confidence>configuration.highConfidenceThreshold&&!configuration.secretSheet
            ready=ready&&(direct||votes>=n);count=min(count,votes);allDirect=allDirect&&direct
        }
        if(o.fields.isNotEmpty()&&activeField?.let{!fieldTracker.allows(it.second.id,it.second.revision)}==true){processingLimited="fieldIncomplete";decision="recovering";return null}
        if(!ready){decision="waitingForConfirmations";return null}
        decision="pending"
        return ScanEvent(UUID.randomUUID(),t,candidates,count,if(allDirect)"confidence" else "votes",if(o.fields.isNotEmpty())activeField?.second?.id else null,if(o.fields.isNotEmpty())activeField?.second?.revision?:0 else 0).also {it.sourceScene=scene;pending[it.id]=it}
    }
}
