package com.smartscanner.core

import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

enum class ScanKind { phone, privacy, virtual, barcode, qrcode }
val ScanKind.isCode get() = this == ScanKind.barcode || this == ScanKind.qrcode
enum class ScanMode { continuous, singleShot }
enum class OcrEngine { PPOCR, MLKIT }
enum class BarcodeEngine { ZXING_CPP, MLKIT }

enum class ScanScenario(val kinds: Set<ScanKind>, val needsOrder: Boolean = false) {
    ORDER_NUMBER(setOf(ScanKind.barcode), true),
    ORDER_AND_CONTACT(setOf(ScanKind.barcode, ScanKind.phone, ScanKind.privacy), true),
    ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL(setOf(ScanKind.barcode, ScanKind.phone, ScanKind.privacy), true),
    CONTACT(setOf(ScanKind.phone, ScanKind.privacy)),
    PHONE_OR_VIRTUAL(setOf(ScanKind.phone, ScanKind.virtual)),
    CODE(setOf(ScanKind.barcode, ScanKind.qrcode));

    @JvmOverloads
    fun configuration(ocr: OcrEngine? = null, barcode: BarcodeEngine? = null, allowVirtual: Boolean = false) =
        ScanConfiguration().also {
            require(!allowVirtual || this == ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL)
            it.kinds = if (allowVirtual) kinds + ScanKind.virtual else kinds
            it.requiresOrderNumber = needsOrder
            it.ocrEngine = ocr
            it.barcodeEngine = barcode
        }
}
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
    private val orderOnly get() = requiresOrderNumber && kinds == ScanScenario.ORDER_NUMBER.kinds
    internal val phoneOrVirtual get() = kinds == ScanScenario.PHONE_OR_VIRTUAL.kinds
    private var intervalOverride: Double? = null
    var recognitionIntervalMs: Double
        get() = intervalOverride ?: if (orderOnly || phoneOrVirtual) 80.0 else 200.0
        set(value) { intervalOverride = value }
    var candidateWindowMs = 2000.0
    var maxCandidateWindowMs = 6000.0
    var maxFrameAgeMs = 2000.0
    var targetLostResetMs = 800.0
    var candidateCapacity = 32
    var eventCapacity = 16
    var supportsLineBreaks = false
    var phoneLineBreaks:Boolean? = null
    var extensionLineBreaks:Boolean? = null
    var ocrEngine: OcrEngine? = null
    var barcodeEngine: BarcodeEngine? = null
    // Order selection must see every decoded candidate, including for custom configurations.
    var detectMultipleCodes = false
        get() = requiresOrderNumber || field
    var parallelRecognition = false
    var requiresOrderNumber = false
    private var patternOverride: String? = null
    var orderNumberPattern: String?
        get() = patternOverride ?: if (orderOnly) ".{6,}" else null
        set(value) { patternOverride = value }
    var barcodeFormats: Set<String> = emptySet()
    val pairsOrderAndNumber get() = requiresOrderNumber && kinds.any { !it.isCode }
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
        require(!requiresOrderNumber || (ScanKind.barcode in kinds && ScanKind.qrcode !in kinds))
        require(kinds.none { it.isCode } || kinds.all { it.isCode } || pairsOrderAndNumber)
        require(orderNumberPattern == null || requiresOrderNumber)
        orderNumberPattern?.toRegex()
    }
    fun validateEngines() {
        require(kinds.any { !it.isCode } == (ocrEngine != null)) { "Select an OCR engine for the requested text kinds" }
        require(kinds.any { it.isCode } == (barcodeEngine != null)) { "Select a barcode engine for the requested code kinds" }
    }
    fun snapshot() = ScanConfiguration().also {
        it.phoneLineBreaks=phoneLineBreaks;it.extensionLineBreaks=extensionLineBreaks
        it.kinds=kinds.toSet();it.mode=mode;it.highConfidenceThreshold=highConfidenceThreshold;it.minimumCandidateConfidence=minimumCandidateConfidence
        it.minimumConfirmations=minimumConfirmations;it.confirmations=confirmations.toMap();it.intervalOverride=intervalOverride
        it.candidateWindowMs=candidateWindowMs;it.maxCandidateWindowMs=maxCandidateWindowMs;it.maxFrameAgeMs=maxFrameAgeMs
        it.targetLostResetMs=targetLostResetMs;it.candidateCapacity=candidateCapacity;it.eventCapacity=eventCapacity;it.supportsLineBreaks=supportsLineBreaks
        it.ocrEngine=ocrEngine;it.barcodeEngine=barcodeEngine;it.detectMultipleCodes=detectMultipleCodes;it.parallelRecognition=parallelRecognition
        it.requiresOrderNumber=requiresOrderNumber;it.patternOverride=patternOverride;it.barcodeFormats=barcodeFormats.toSet();it.includeROISnapshot=includeROISnapshot;it.needAutoPhoto=needAutoPhoto
    }
}
/** Single-owner deterministic core: the Android coordinator invokes every method on main. */
class ScanCore(config:ScanConfiguration) {
    companion object {
        /** A still image has one observation and never contributes votes to a live session. */
        fun recognizeStill(observation: ScanObservation, config: ScanConfiguration): ScanEvent? {
            val core = ScanCore(config)
            return core.consumeFrameImpl(observation, core.ticket(0.0), 0.0, config.recognitionIntervalMs, null, still = true)
        }

        // Both boxes use OCR crop coordinates. Negative offsets outside the crop are valid.
        private fun plausiblePair(code: Box, number: Box): Boolean {
            if (code.empty || number.empty || !code.hasFiniteBounds() || !number.hasFiniteBounds()) return false
            val overlap = min(code.right, number.right) - max(code.x, number.x)
            val gap = max(code.y - number.bottom, number.y - code.bottom)
            return overlap >= min(code.width, number.width) * 0.25 && gap <= max(code.width, number.width) * 2
        }

        private fun Box.hasFiniteBounds() = x.isFinite() && y.isFinite() && right.isFinite() && bottom.isFinite()
    }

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
    private var orderNumber: String? = null
    private var orderSeen = Double.NEGATIVE_INFINITY
    // OCR-only votes cannot establish a pair, extend its lifetime or emit a result.
    private data class PairAnchor(val number: ScanCandidate, val captured: Double,
                                  val scene: SceneFingerprint?, var supplemented: Boolean = false) {
        fun matches(candidate: ScanCandidate): Boolean {
            val a = number.box
            val b = candidate.box
            return number.key == candidate.key && !b.empty &&
                kotlin.math.abs(a.cy-b.cy) <= max(a.height,b.height)*.8 &&
                kotlin.math.abs(a.cx-b.cx) <= max(a.width,b.width)*.35
        }
    }
    private var pairAnchor: PairAnchor? = null

    private fun voteWithoutBarcode(o: ScanObservation, t: ScanTicket, now: Double) {
        val anchor = pairAnchor ?: return
        if (pending.isNotEmpty() || orderNumber == null || o.candidates.any { it.kind.isCode }) return
        val eligible = o.candidates.filter { it.kind in configuration.kinds }
        if (eligible.isEmpty()) return
        val number = eligible.singleOrNull()
        if (number == null || !anchor.matches(number)) {
            clearOrder()
            return
        }
        if (!number.confidence.isFinite() || number.confidence < configuration.minimumCandidateConfidence) return
        val entry = pool[number.key] ?: return
        if (entry.votes.isEmpty()) return
        if (o.fields.isNotEmpty()) {
            val field = o.fields.singleOrNull() ?: return
            if (field.risks.isNotEmpty() || field.candidates.singleOrNull()?.key != number.key) return
            trackFields(o, now)
            val active = activeField?.second ?: return
            if (active.id != entry.fieldID || !fieldTracker.canConfirm(active.id, field) ||
                !fieldTracker.allows(active.id, active.revision) || pool[number.key] == null) return
        } else if (entry.fieldID != null) return
        while (entry.votes.size >= configuration.hits(number.kind)) entry.votes.removeAt(0)
        entry.votes.add(Vote(t.frame,t.capturedMs))
        entry.seen = now
        anchor.supplemented = true
        decision = "numberVoteWithoutBarcode"
    }

    // One vote per payload and frame, independent of print position and OCR field ID.
    private val codeVotes = linkedMapOf<String, MutableList<Vote>>()
    private var previewContact: PairAnchor? = null
    private var pairingReason = ""
    private var matchingOrders = 0
    private var lastVoteScene: SceneFingerprint? = null

    private fun rejection(c: ScanCandidate): String? = when {
        c.kind !in configuration.kinds -> "disabledKind"
        c.value.isBlank() -> "empty"
        c.kind.isCode && configuration.barcodeFormats.isNotEmpty() && c.barcodeFormat !in configuration.barcodeFormats -> "format"
        c.kind.isCode && orderPattern?.matches(c.value) == false -> "pattern"
        !c.confidence.isFinite() || c.confidence < configuration.minimumCandidateConfidence -> "confidence"
        else -> null
    }

    private fun voteCodes(codes: List<ScanCandidate>, t: ScanTicket, now: Double) {
        val required = configuration.hits(ScanKind.barcode)
        for (code in codes.distinctBy { it.value }) {
            if (code.value !in codeVotes && codeVotes.size >= configuration.candidateCapacity) {
                codeVotes.entries.minByOrNull { it.value.last().time }?.let { codeVotes.remove(it.key) }
            }
            val votes = codeVotes.getOrPut(code.value) { mutableListOf() }
            votes.removeAll { now - it.time > effectiveWindowMs }
            while (votes.size >= required) votes.removeAt(0)
            votes.add(Vote(t.frame, t.capturedMs))
        }
    }

    private fun previewVote(o: ScanObservation, t: ScanTicket, now: Double, scene: SceneFingerprint?) {
        if ((orderNumber == null && codeVotes.isNotEmpty()) || pending.isNotEmpty() || o.extensionBases.isNotEmpty() ||
            o.candidates.any { it.kind.isCode }) return
        val number = o.candidates.singleOrNull { rejection(it) == null } ?: return
        if (number.box.empty) return
        var owner: UUID? = null
        if (o.fields.isNotEmpty()) {
            val field = o.fields.singleOrNull() ?: return
            if (field.risks.isNotEmpty() || field.candidates.singleOrNull()?.key != number.key) return
            trackFields(o, now)
            val active = activeField?.second ?: return
            if (!fieldTracker.canConfirm(active.id, field) || !fieldTracker.allows(active.id, active.revision)) return
            owner = active.id
        }
        val votes = pool[number.key]?.takeIf { it.fieldID == owner }?.votes ?: mutableListOf()
        while (votes.size >= configuration.hits(number.kind)) votes.removeAt(0)
        votes.add(Vote(t.frame, t.capturedMs))
        pool[number.key] = Entry(votes, now, owner, number.box)
        previewContact = PairAnchor(number, t.capturedMs, scene)
        pairingReason = "contactFirst"
    }

    private var orderPattern = configuration.orderNumberPattern?.toRegex()
    private var deliveredKey:String?=null
    private var numberConflictUntil = Double.NEGATIVE_INFINITY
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
    val performanceMetrics:Map<String,Double> get()=mapOf("confirmationMs" to confirmationMs,"voteMax" to (pool.values.maxOfOrNull{it.votes.size}?:0).toDouble(),"trackedFieldCount" to fieldTracker.count.toDouble(),"pendingCount" to pending.size.toDouble(),"decisionReasonCode" to when {
        decision=="waitingForOrderNumber" -> 12.0
        decision=="numberVoteWithoutBarcode" -> 13.0
        decision=="waitingForContactNumber" -> 14.0
        decision=="multipleTargets"->8.0;decision=="waitingForConfirmations"->10.0;decision=="fieldIncomplete"||decision=="recovering"->if(lastInputKinds==setOf(ScanKind.privacy)&&ScanKind.privacy !in configuration.kinds)2.0 else if(lastLayoutReason>0)lastLayoutReason else 6.0;decision=="noCandidate"&&lastInputKinds.isNotEmpty()&&lastInputKinds.intersect(configuration.kinds).isEmpty()->if(lastInputKinds==setOf(ScanKind.privacy))2.0 else 9.0;decision=="noCandidate"->if(lastLayoutReason>0)lastLayoutReason else 1.0;else->0.0})
    val trackedFieldCount get()=fieldTracker.count
    /** 0 scanning, 1 waiting for votes, 2 pending callback, 3 suppressed duplicate, 4 delivered. */
    val deliveryStateCode get()=when(decision){"waitingForConfirmations"->1.0;"pending"->2.0;"duplicateTarget"->3.0;"delivered"->4.0;else->0.0}
    /** Explicit opt-in only. Never merge decoded values into performanceMetrics. */
    fun pairDiagnostics(input: ScanObservation): Map<String, Any> {
        val o = if (ScanKind.privacy in configuration.kinds) NumberParser.recoveringPrivacy(input) else input
        val contacts = o.candidates.filter { !it.kind.isCode && rejection(it) == null }
        val rows = o.candidates.map { c ->
            val votes = if (c.kind.isCode) codeVotes[c.value] else pool[c.key]?.votes
            val row = mutableMapOf<String, Any>(
                "kind" to c.kind.name, "value" to c.value, "format" to (c.barcodeFormat ?: ""),
                "box" to if (c.box.hasFiniteBounds()) listOf(c.box.x, c.box.y, c.box.width, c.box.height) else emptyList<Double>(),
                "confidence" to if (c.confidence.isFinite()) c.confidence else -1.0,
                "filter" to (rejection(c) ?: "eligible"), "votes" to (votes?.size ?: 0),
                "required" to configuration.hits(c.kind), "voted" to (votes?.lastOrNull()?.frame == lastFrame),
                "direct" to c.direct
            )
            if (c.kind.isCode) row["matches"] = contacts.filter { plausiblePair(c.box, it.box) }.map { it.value }
            row
        }
        return mapOf("candidates" to rows, "pairing" to pairingReason.ifEmpty { decision },
            "matchingOrders" to matchingOrders, "decision" to decision, "order" to orderNumber.orEmpty(),
            "generation" to generation, "pending" to pending.size, "windowMs" to effectiveWindowMs)
    }

    val diagnosticState:Map<String,Any> get()=mapOf("status" to (processingLimited?:"scanning"),"decision" to decision,"deliveredKey" to (deliveredKey?:""),"observedKey" to (observedKey?:""),"activeField" to (activeField?.second?.id?.toString()?:""),"votes" to pool.mapValues{it.value.votes.size},"pending" to pending.size,"fields" to fieldTracker.diagnosticRecords)
    init { configuration.validate() }
    fun ticket(capturedMs:Double)=ScanTicket(session,generation,++nextFrame,capturedMs)
    fun accepts(ticket:ScanTicket)=ticket.session==session && ticket.generation==generation && !completed
    @JvmOverloads fun invalidate(resetDelivered:Boolean=false,newSession:Boolean=false) {
        codeVotes.clear(); previewContact = null; lastVoteScene = null
        numberConflictUntil = Double.NEGATIVE_INFINITY
        generation++;orderNumber=null;pairAnchor=null;pool.clear();pending.clear();hintFrames.clear();hintSeen.clear();latencies.clear();gaps.clear();lastCapture=null;lastFrame=0;observedKey=null;lostStart=null;lostFrames=0;processingLimited=null;decision="scanning"
        if(resetDelivered){deliveredKey=null;completed=false;referenceScene=null};if(newSession){session=UUID.randomUUID();fieldTracker.reset();activeField=null;referenceScene=null}
    }
    fun reset(config:ScanConfiguration){config.validate();configuration=config.snapshot();orderPattern=configuration.orderNumberPattern?.toRegex();invalidate(true);fieldTracker.reset();activeField=null}
    private fun clearOrder() {
        pairAnchor = null; previewContact = null; codeVotes.clear(); lastVoteScene = null
        orderNumber = null
        pool.clear()
        pending.clear()
        fieldTracker.reset()
        activeField = null
        hintFrames.clear()
        hintSeen.clear()
    }
    fun cleanup(nowMs:Double){
        codeVotes.entries.removeAll { nowMs - it.value.last().time > configuration.maxCandidateWindowMs }
        if (orderNumber != null && nowMs - orderSeen > configuration.maxCandidateWindowMs) clearOrder()
        pool.values.forEach {e->e.votes.removeAll {nowMs-it.time>configuration.maxCandidateWindowMs}};pool.entries.removeAll {it.value.votes.isEmpty()};hintSeen.keys.toList().filter {nowMs-(hintSeen[it]?:nowMs)>configuration.maxCandidateWindowMs}.forEach {hintSeen.remove(it);hintFrames.remove(it)}}
    fun cancel(id:UUID){pending.remove(id)}
    fun deliver(id:UUID):ScanEvent? {
        val event=pending.remove(id)?:return null
        if(!accepts(event.ticket))return null
        if(event.fieldID!=null&&!fieldTracker.allows(event.fieldID,event.fieldRevision))return null
        event.sourceScene?.let{referenceScene=it}
        codeVotes.clear()
        deliveredKey=key(event.candidates);event.candidates.forEach{pool.remove(it.key)};event.fieldID?.let{fieldTracker.didDeliver(it)};decision="delivered";lostStart=null;lostFrames=0
        if(configuration.mode==ScanMode.singleShot){completed=true;pending.clear()}
        return event
    }
    private fun key(c:List<ScanCandidate>) = c.map { it.key }.sorted().joinToString("") { "${it.length}:$it" }
    private fun p95(v:List<Double>)=if(v.isEmpty())0.0 else v.sorted()[min(v.size-1,ceil(v.size*.95).toInt()-1)]
    fun observeRisks(o:ScanObservation,t:ScanTicket,now:Double){
        if(!accepts(t)||now<t.capturedMs||now-t.capturedMs>configuration.maxFrameAgeMs||o.fields.isEmpty())return
        trackFields(if (ScanKind.privacy in configuration.kinds) NumberParser.recoveringPrivacy(o) else o, now)
    }
    private fun trackFields(o: ScanObservation, now: Double) {
        if (o.fields.isEmpty()) return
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
        pairingReason = ""; matchingOrders = 0
        val started=System.nanoTime()
        return try { lastInputKinds=input.candidates.map{it.kind}.toSet();lastLayoutReason=input.layoutMetrics["layoutReasonCode"]?:0.0;consumeFrameImpl(input,t,nowMs,actualIntervalMs,scene) } finally { confirmationMs=(System.nanoTime()-started)/1_000_000.0 }
    }
    private fun consumeFrameImpl(input:ScanObservation,t:ScanTicket,nowMs:Double,actualIntervalMs:Double,scene:SceneFingerprint?,still:Boolean=false):ScanEvent? {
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
        val parsed = if (!still && ScanKind.privacy in configuration.kinds) NumberParser.recoveringPrivacy(input) else input
        val o=scene?.let{parsed.copy(sceneChanged=it.differsFrom(referenceScene)).also{copy->copy.layoutMetrics=parsed.layoutMetrics}}?:parsed
        if(referenceScene==null&&(o.fields.isNotEmpty()||o.candidates.isNotEmpty()))referenceScene=scene
        if(o.fields.isEmpty()&&o.candidates.isEmpty()&&o.sceneChanged){
            if(lostStart==null)lostStart=nowMs;lostFrames++
            if(lostFrames>=3&&nowMs-lostStart!!>=configuration.targetLostResetMs){codeVotes.clear(); previewContact=null; lastVoteScene=null;numberConflictUntil=Double.NEGATIVE_INFINITY;deliveredKey=null;observedKey=null;orderNumber=null;pairAnchor=null;pool.clear();pending.clear();fieldTracker.reset();activeField=null;referenceScene=null;lostStart=null;lostFrames=0}
        }else{lostStart=null;lostFrames=0}
        val mixed = configuration.pairsOrderAndNumber
        val codeCandidates = o.candidates.filter { it.kind.isCode && rejection(it).let { r -> r == null || r == "confidence" } }
        var eligibleCodes = codeCandidates.filter {
            it.confidence.isFinite() && it.confidence >= configuration.minimumCandidateConfidence
        }
        if (mixed) {
            if (input.sceneChanged || scene?.differsFrom(lastVoteScene) == true) {
                clearOrder()
                pairingReason = "sceneChanged"
            }
            val contacts = o.candidates.filter { !it.kind.isCode && rejection(it) == null }
            previewContact?.let { preview ->
                val age = t.capturedMs - preview.captured
                if (age < 0 || age > min(1200.0, effectiveWindowMs) || contacts.size != 1 ||
                    !preview.matches(contacts.first()) || o.extensionBases.isNotEmpty() ||
                    o.fields.any { it.risks.isNotEmpty() }) clearOrder()
            }
            pairAnchor?.let { anchor ->
                val age = t.capturedMs - anchor.captured
                if (age < 0 || age > min(1200.0, effectiveWindowMs)) {
                    if (anchor.supplemented) clearOrder() else pairAnchor = null
                }
            }
            if (eligibleCodes.isNotEmpty() && contacts.isNotEmpty()) {
                val matches = eligibleCodes.filter { code -> contacts.any { plausiblePair(code.box, it.box) } }
                matchingOrders = matches.distinctBy { it.value }.size
                val distinct = eligibleCodes.distinctBy { it.value }.size
                val unknown = eligibleCodes.any { it.box.empty || !it.box.hasFiniteBounds() }
                if (matchingOrders != 1 || (distinct > 1 && unknown)) {
                    pairingReason = when {
                        unknown -> "unknownPosition"
                        matchingOrders == 0 -> "noSpatialMatch"
                        else -> "ambiguousOrders"
                    }
                    clearOrder()
                    processingLimited = "multipleTargets"; decision = "multipleTargets"
                    return null
                }
                if (distinct > 1) pairingReason = "uniqueSpatialMatch"
                eligibleCodes = matches
            }
            if (!still && (pairAnchor == null || eligibleCodes.isNotEmpty())) lastVoteScene = scene
        }
        val targets = if (configuration.requiresOrderNumber && !mixed) codeCandidates else eligibleCodes
        if (targets.size > 1 && targets.any { it.value != targets.first().value }) {
            if (mixed) {
                if (orderNumber != null || pool.isNotEmpty() || pending.isNotEmpty()) {
                    clearOrder()
                }
                if (!still) { voteCodes(eligibleCodes, t, nowMs); lastVoteScene = scene }
                pairingReason = "noContactToDisambiguate"
            } else if (configuration.requiresOrderNumber) clearOrder() else pending.clear()
            processingLimited = "multipleTargets"
            decision = "multipleTargets"
            return null
        }
        if (configuration.requiresOrderNumber) {
            val code = eligibleCodes.firstOrNull()
            if (code == null) {
                processingLimited = "waitingForOrderNumber"
                decision = "waitingForOrderNumber"
                if (mixed && !still && codeCandidates.isEmpty()) {
                    if (pairAnchor != null) voteWithoutBarcode(o, t, nowMs)
                    else previewVote(o, t, nowMs, scene)
                }
                return null
            }
            if (orderNumber != null && orderNumber != code.value) {
                clearOrder()
                pairingReason = "orderChanged"
            }
            if (mixed && !still) {
                voteCodes(eligibleCodes, t, nowMs)
                lastVoteScene = scene
            }
            orderNumber = code.value
            orderSeen = t.capturedMs
            previewContact = null
        }
        if (still) {
            // No user-selected viewfinder to disambiguate contacts in an album image.
            val completeFields = o.fields.count { field ->
                field.risks.isEmpty() && field.candidates.any { it.kind in configuration.kinds }
            }
            if (completeFields > 1) return null
        }
        trackFields(o, nowMs)
        var inputs = o.candidates
        if(o.fields.isNotEmpty()){
            val chosen=activeField?:run{processingLimited="multipleTargets";decision="multipleTargets";return null}
            if(!fieldTracker.canConfirm(chosen.second.id,chosen.first)){processingLimited="fieldIncomplete";decision="fieldIncomplete";return null}
            val eligible=chosen.first.candidates.filter{it.kind in configuration.kinds&&it.confidence.isFinite()&&it.confidence>=configuration.minimumCandidateConfidence}
            if(eligible.isNotEmpty())fieldTracker.confirmClean(chosen.second.id,chosen.first,t.frame,nowMs,eligible.maxOf{configuration.hits(it.kind)},effectiveWindowMs)
            inputs=chosen.first.candidates
        }
        val unique=linkedMapOf<String,ScanCandidate>()
        for (candidate in inputs) {
            if (candidate.kind.isCode || candidate.kind !in configuration.kinds ||
                !candidate.confidence.isFinite() || candidate.confidence < configuration.minimumCandidateConfidence) continue
            val previous = unique[candidate.key]
            if (previous == null || candidate.confidence > previous.confidence) unique[candidate.key] = candidate
        }
        val bases=unique.values.filter {it.kind==ScanKind.virtual}.map {it.value.take(11)}.toSet()
        unique.entries.removeAll {it.value.kind==ScanKind.phone && it.value.value in bases}
        val numbers = unique.values
        if(numbers.size>1){pending.clear();processingLimited="multipleTargets";decision="multipleTargets";return null}
        val candidates = numbers.toMutableList()
        if (configuration.pairsOrderAndNumber) {
            val number = numbers.singleOrNull()
            if (number == null) {
                processingLimited = "waitingForContactNumber"
                decision = "waitingForContactNumber"
                return null
            }
            val code = eligibleCodes.filter { plausiblePair(it.box, number.box) }.maxByOrNull { it.confidence }
            if (code == null) {
                clearOrder()
                processingLimited = "multipleTargets"
                decision = "multipleTargets"
                return null
            }
            if (pairingReason.isEmpty()) pairingReason = "paired"
            candidates.add(code)
        } else {
            eligibleCodes.maxWithOrNull(compareBy<ScanCandidate> { it.confidence }
                .thenBy { it.kind == ScanKind.barcode })?.let { candidates.add(it) }
        }
        if (configuration.pairsOrderAndNumber && !still && numbers.size == 1) {
            val number = numbers.first()
            pairAnchor?.let { previous ->
                if (!previous.matches(number)) {
                    pool.remove(previous.number.key)
                    pending.clear()
                }
            }
            pairAnchor = PairAnchor(number, t.capturedMs, scene)
        }
        if(candidates.isEmpty()){decision="noCandidate";return null}
        val target=key(candidates)
        // 模糊或补读后，同一位置的不同读数不能沿用之前的票。
        if (configuration.phoneOrVirtual && o.layoutMetrics["numberNeedsConfirmation"] == 1.0) {
            numberConflictUntil = nowMs + effectiveWindowMs
        }
        val number = numbers.singleOrNull()
        if (configuration.phoneOrVirtual && number != null && observedKey != target && nowMs <= numberConflictUntil) {
            val removed = pool.entries.removeAll { (key, entry) ->
                key != number.key && nowMs - entry.seen <= effectiveWindowMs &&
                    (entry.box.empty || number.box.empty || entry.box.intersects(number.box))
            }
            if (removed) {
                pool.remove(number.key)
                numberConflictUntil = nowMs + effectiveWindowMs
            }
        }
        if(observedKey!=target){pending.entries.removeAll{key(it.value.candidates)!=target};observedKey=target}
        (if(o.fields.isEmpty())o.extensionBases else emptySet()).forEach {hintFrames[it]=0;hintSeen[it]=nowMs;pool.remove("phone:$it")}
        if(o.fields.isEmpty()&&ScanKind.virtual in configuration.kinds) {
            val phone=numbers.firstOrNull {it.kind==ScanKind.phone}
            if(phone!=null&&hintFrames.containsKey(phone.value)) {
                if(phone.value !in o.extensionBases){val clear=hintFrames.getValue(phone.value)+1;if(clear>=3)hintFrames.remove(phone.value)else hintFrames[phone.value]=clear}
                return null
            }
        }
        if (still) return ScanEvent(UUID.randomUUID(), t, candidates, 1, "singleImage")
        if(deliveredKey==target){decision="duplicateTarget";return null}
        if(pending.values.any {key(it.candidates)==target}){decision="pending";return null}
        if(pending.size>=configuration.eventCapacity){processingLimited="backpressure";decision="backpressure";return null}
        var count=Int.MAX_VALUE;var allDirect=true;var ready=true
        candidates.forEach {c->
            val n=configuration.hits(c.kind)
            if (mixed && c.kind.isCode) {
                val votes = codeVotes[c.value]?.size ?: 0
                ready = ready && votes >= n
                count = min(count, votes)
                allDirect = false
                return@forEach
            }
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
            val verifyNumber = configuration.phoneOrVirtual && (nowMs <= numberConflictUntil ||
                o.fields.count { !it.privacyOnly && it.candidates.isNotEmpty() } > 1)
            val direct=!verifyNumber&&c.direct&&c.kind!=ScanKind.privacy&&!fieldTracker.recovering(owner)&&c.confidence>configuration.highConfidenceThreshold
            ready=ready&&(direct||votes>=n);count=min(count,votes);allDirect=allDirect&&direct
        }
        if(o.fields.isNotEmpty()&&activeField?.let{!fieldTracker.allows(it.second.id,it.second.revision)}==true){processingLimited="fieldIncomplete";decision="recovering";return null}
        if(!ready){decision="waitingForConfirmations";return null}
        decision="pending"
        return ScanEvent(UUID.randomUUID(),t,candidates,count,if(allDirect)"confidence" else "votes",if(o.fields.isNotEmpty())activeField?.second?.id else null,if(o.fields.isNotEmpty())activeField?.second?.revision?:0 else 0).also {it.sourceScene=scene;pending[it.id]=it}
    }
}
