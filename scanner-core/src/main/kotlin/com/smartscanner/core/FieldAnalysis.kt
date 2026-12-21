package com.smartscanner.core

import java.util.UUID
import kotlin.math.*

enum class FieldRisk { incompleteExtension, ambiguous, privacy, clipped }
data class ScanField(val anchor:Box,val box:Box,val candidates:List<ScanCandidate>,val risks:Set<FieldRisk> = emptySet(),val baseHint:String="",val interior:Boolean=false,val privacyOnly:Boolean=false) {
 internal var partitionSource:Int?=null
 internal var partitionIndex:Int?=null
 // Matching weak evidence can preserve a live vote, but never contributes one.
 internal var uncertainPrivacyKey: String? = null
 internal var recoveredMask = false
 // Observation-local row identity. The estimated split is only used for aiming.
 internal var sharedStart:Int?=null
 internal var sharedEnd:Pair<Int,Double>?=null
}
data class FieldRetry(val id:UUID,val revision:Long,val box:Box)
val Box.right get()=x+width
val Box.bottom get()=y+height
val Box.cx get()=x+width/2
val Box.cy get()=y+height/2
val Box.empty get()=width<=0||height<=0
fun Box.intersects(b:Box)=!empty&&!b.empty&&x<b.right&&right>b.x&&y<b.bottom&&bottom>b.y
fun Box.union(b:Box)=if(empty)b else if(b.empty)this else Box(min(x,b.x),min(y,b.y),max(right,b.right)-min(x,b.x),max(bottom,b.bottom)-min(y,b.y))

internal class FieldTracker {
 data class Record(val id:UUID,var anchor:Box,var hint:String,var revision:Long=0,var risks:Set<FieldRisk> = emptySet(),var needsVirtual:Boolean=false,var recovering:Boolean=false,var retried:Boolean=false,var seen:Double,var retryBox:Box,var signature:String="",var cleanSignature:String="",var cleanCount:Int=0,var cleanFrame:Long=0,var cleanTime:Double=Double.NEGATIVE_INFINITY) {
  // Confirmation may clear a mask read error, but must never authorize dialing it.
  var restrictedToPrivacy = false
  var recoveredTail: String? = null
 }
 private val records=linkedMapOf<UUID,Record>()
 var selected:UUID?=null; private set
 val invalidated=mutableSetOf<UUID>()
 val voteInvalidated=mutableSetOf<UUID>()
 val count get()=records.size
 val diagnosticRecords get()=records.values.map{mapOf("id" to it.id.toString(),"hint" to it.hint,"risks" to it.risks.map{r->r.name}.sorted(),"revision" to it.revision,"recovering" to it.recovering,"needsVirtual" to it.needsVirtual,"anchor" to listOf(it.anchor.x,it.anchor.y,it.anchor.width,it.anchor.height),"signature" to it.signature,"cleanConfirmations" to it.cleanCount)}
 fun reset(){records.clear();selected=null;invalidated.clear();voteInvalidated.clear()}
 private fun possibleOCRError(a:String,b:String):Boolean {
  if(min(a.length,b.length)<7||abs(a.length-b.length)>1)return false
  var i=0;var j=0;var edits=0
  while(i<a.length&&j<b.length){
   if(a[i]==b[j]){i++;j++;continue}
   edits++;if(edits>1)return false
   if(a.length>=b.length)i++;if(b.length>=a.length)j++
  }
  return edits+(a.length-i)+(b.length-j)<=1
 }
 private fun matches(r:Record,f:ScanField):Boolean {
  // A weak mask without a prefix must not lock the next label at this position.
  val tail = r.recoveredTail
  if (tail != null && f.baseHint.length == 11 && !f.baseHint.endsWith(tail)) return false
  if(!(r.hint.isEmpty()||f.baseHint.isEmpty()||r.hint.startsWith(f.baseHint)||f.baseHint.startsWith(r.hint))&&!(r.risks.isNotEmpty()&&min(r.hint.length,f.baseHint.length)<11&&possibleOCRError(r.hint,f.baseHint)))return false
  if(r.anchor.empty||f.anchor.empty)return r.hint==f.baseHint&&r.hint.isNotEmpty()
  val h=max(r.anchor.height,f.anchor.height)
  return abs(r.anchor.cy-f.anchor.cy)<=h*.8&&abs(r.anchor.x-f.anchor.x)<=max(r.anchor.width,f.anchor.width)*.6
 }
 fun observe(o:ScanObservation,kinds:Set<ScanKind>,now:Double,protected:Set<UUID>,voting:Set<UUID>):Pair<ScanField,Record>? {
  invalidated.clear();voteInvalidated.clear();var pairs=mutableListOf<Pair<ScanField,UUID>>();val used=mutableSetOf<UUID>();val disabledPrivacy=mutableListOf<ScanField>()
  val previous=selected?.let{records[it]}
  val visibleFields=if(o.fields.size<=32)o.fields else o.fields.withIndex().sortedWith(compareByDescending<IndexedValue<ScanField>>{previous?.let{r->matches(r,it.value)}?:false}.thenBy{hypot(it.value.box.cx-o.imageBounds.cx,it.value.box.cy-o.imageBounds.cy)}.thenBy{it.index}).map{it.value}
  for(f in visibleFields){
   if(f.privacyOnly&&ScanKind.privacy !in kinds){disabledPrivacy.add(f);continue}
   val old=records.values.filter {it.id !in used&&matches(it,f)}.minByOrNull {abs(it.anchor.cy-f.anchor.cy)}
   val id=if(old!=null)old.id else {
    if(records.size>=32){val oldest=records.values.filter {it.id !in protected&&it.id !in used&&it.id!=selected}.minByOrNull{it.seen}?:continue;records.remove(oldest.id)}
    val adjacentRisk=records.values.any{it.risks.isNotEmpty()&&min(it.hint.length,f.baseHint.length)<11&&possibleOCRError(it.hint,f.baseHint)&&!it.anchor.empty&&!f.anchor.empty&&abs(it.anchor.cy-f.anchor.cy)<=max(it.anchor.height,f.anchor.height)*.8&&abs(it.anchor.x-f.anchor.x)<=max(it.anchor.width,f.anchor.width)*.6}
    UUID.randomUUID().also{records[it]=Record(it,f.anchor,f.baseHint,recovering=adjacentRisk,seen=now,retryBox=f.box)}
   }
   used.add(id);val r=records.getValue(id);r.anchor=f.anchor;r.seen=now;r.retryBox=f.box;val compatible=r.hint.isEmpty()||f.baseHint.isEmpty()||r.hint.startsWith(f.baseHint)||f.baseHint.startsWith(r.hint)
   if(compatible&&f.baseHint.isNotEmpty())r.hint=f.baseHint
   val signature=f.candidates.map{it.key}.sorted().joinToString("|")
   if (signature.isNotEmpty()) {
    if (r.signature.isNotEmpty() && signature != r.signature) {
     if (r.signature.startsWith("privacy:")) voteInvalidated.add(id)
     r.revision++; invalidated.add(id); r.recovering = true
    }
    r.signature = signature
   }
   if (f.recoveredMask) r.restrictedToPrivacy = true
   if (f.privacyOnly && r.restrictedToPrivacy && f.candidates.isNotEmpty()) {
    r.recoveredTail = f.candidates.first().value.takeLast(4)
   }
   if (f.risks == setOf(FieldRisk.privacy) && f.uncertainPrivacyKey == r.signature && selected == id) {
    // Cancel undelivered results without extending the existing voting window.
    invalidated.add(id)
    r.restrictedToPrivacy = true
    r.recoveredTail = r.signature.takeLast(4)
   } else if(f.risks.isNotEmpty()){
    if(!r.risks.containsAll(f.risks)||r.recovering)r.revision++
    r.risks=r.risks+f.risks;r.recovering=false;r.needsVirtual=r.needsVirtual||FieldRisk.incompleteExtension in f.risks||FieldRisk.ambiguous in f.risks;r.cleanCount=0;r.cleanSignature="";r.cleanFrame=0;invalidated.add(id);voteInvalidated.add(id)
   }
   pairs.add(f to id)
  }
  // Voting records need risk checks, but remain evictable when the bounded tracker fills up.
  for(f in disabledPrivacy)for(r in records.values.filter{it.id==selected||it.id in protected||it.id in voting}){
   val visible=pairs.firstOrNull{it.second==r.id}?.first
   if(f.partitionSource!=null&&visible?.partitionSource==f.partitionSource&&visible?.partitionIndex!=f.partitionIndex)continue
   // Match visible digits as well as position when the paper moves.
   if(f.baseHint.isNotEmpty()&&r.hint.isNotEmpty()&&!r.hint.startsWith(f.baseHint)&&!f.baseHint.startsWith(r.hint))continue
   val rawTail=o.sourceLines.firstOrNull{!it.box.empty&&abs(it.box.cy-f.anchor.cy)<=min(it.box.height,f.anchor.height)*.35}?.text?.trim()?.takeLast(4)
   val tail=f.candidates.firstOrNull{it.kind==ScanKind.privacy}?.value?.takeLast(4)?:rawTail?.takeIf{it.length==4&&it.all{ch->ch in '0'..'9'}}?:""
   if(f.baseHint.isEmpty()&&tail.isEmpty())continue
   if(tail.isNotEmpty()&&r.hint.length==11&&!r.hint.endsWith(tail))continue
   if(r.anchor.empty||f.anchor.empty||abs(r.anchor.cy-f.anchor.cy)>max(r.anchor.height,f.anchor.height)*.8||abs(r.anchor.x-f.anchor.x)>max(r.anchor.width,f.anchor.width)*.6)continue
   // Keep the row check when OCR misses the main line in this frame.
   val anchor=pairs.firstOrNull{it.second==r.id}?.first?.anchor?:r.anchor
   if(abs(anchor.cy-f.anchor.cy)>min(anchor.height,f.anchor.height)*.35)continue
   if(FieldRisk.privacy !in r.risks)r.revision++
   r.risks=r.risks+FieldRisk.privacy;r.recovering=false;r.cleanCount=0;r.cleanSignature="";r.cleanFrame=0;invalidated.add(r.id);voteInvalidated.add(r.id)
  }
  if (pairs.isNotEmpty() && kinds == ScanScenario.PHONE_OR_VIRTUAL.kinds) {
   pairs = preferredNumbers(pairs, o.sourceLines).toMutableList()
   if (pairs.isEmpty()) {
    selected?.let { invalidated.add(it); voteInvalidated.add(it) }
    selected = null
   }
  }
  if(pairs.isEmpty())return null
  val complete=pairs.filter{it.first.risks.isEmpty()&&it.first.candidates.any{c->c.kind in kinds}}
  if(complete.isNotEmpty()){
   val relevant=complete.filter{candidate->pairs.none{other->other.first.risks.isNotEmpty()&&other.second!=candidate.second&&other.first.baseHint.isNotEmpty()&&(candidate.first.baseHint.startsWith(other.first.baseHint)||other.first.baseHint.startsWith(candidate.first.baseHint))&&abs(candidate.first.anchor.cy-other.first.anchor.cy)<=min(candidate.first.anchor.height,other.first.anchor.height)*.35}}
   if(relevant.isNotEmpty())pairs=relevant.toMutableList()
  }
  var chosen:Pair<ScanField,UUID>?=null
  if(pairs.size==1)chosen=pairs[0]
  else if(!o.imageBounds.empty){
   fun distance(p:Pair<ScanField,UUID>)=hypot(p.first.anchor.cx-o.imageBounds.cx,p.first.box.cy-o.imageBounds.cy)
   val ranked=pairs.sortedBy{distance(it)};val h=max(ranked[0].first.anchor.height,ranked[1].first.anchor.height)
   if(distance(ranked[1])-distance(ranked[0])>=h&&!ranked[0].first.box.intersects(ranked[1].first.box))chosen=ranked[0]
   val split=pairs[0].first.sharedEnd
   if(pairs.size==2 && complete.size==2 && split!=null && pairs[1].first.sharedStart==split.first){
    val row=pairs[1].first.anchor
    if(abs(o.imageBounds.cy-row.cy)>row.height*.25) {
     chosen=if(o.imageBounds.cy<row.cy) pairs[0] else pairs[1]
    } else if(abs(o.imageBounds.cx-split.second)>row.height*.25) {
     chosen=if(o.imageBounds.cx<split.second) pairs[0] else pairs[1]
    }
   }
   val current=pairs.firstOrNull{it.second==selected};if(current!=null&&current.first.risks.isEmpty())chosen=current
  }
  val c=chosen?:run{selected?.let{invalidated.add(it)};selected=null;return null}
  selected?.takeIf { it != c.second }?.let {
   invalidated.add(it)
   if (records[it]?.signature?.startsWith("privacy:") == true) voteInvalidated.add(it)
  }
  selected = c.second
  return c.first to records.getValue(c.second)
 }
 fun confirmClean(id:UUID,field:ScanField,frame:Long,now:Double,required:Int,window:Double){
  val r=records[id]?:return
  if(r.risks.isEmpty() || !canConfirm(id,field))return
  val signature=field.candidates.map{it.key}.sorted().joinToString("|")
  if(r.cleanSignature!=signature||r.cleanFrame>=frame||now-r.cleanTime>window)r.cleanCount=0
  r.cleanSignature=signature;r.cleanFrame=frame;r.cleanTime=now;r.cleanCount++;r.recovering=true
  if(r.cleanCount>=required){
   if (FieldRisk.privacy in r.risks) r.restrictedToPrivacy = true
   r.risks=emptySet()
   r.needsVirtual=false
  }
 }
 fun canConfirm(id:UUID,field:ScanField):Boolean {
  val r=records[id] ?: return false
  if(selected!=id || field.risks.isNotEmpty() || field.candidates.isEmpty()) return false
  if(r.restrictedToPrivacy || FieldRisk.privacy in r.risks) {
   return field.privacyOnly && field.candidates.singleOrNull()?.kind == ScanKind.privacy
  }
  return true
 }
 fun didDeliver(id:UUID){records[id]?.let{it.recovering=false;it.cleanCount=0}}
 fun allows(id:UUID,revision:Long):Boolean {val r=records[id]?:return false;return selected==id&&r.revision==revision&&r.risks.isEmpty()}
 fun recovering(id:UUID?)=records[id]?.recovering==true
 fun retry():FieldRetry? {val r=records[selected]?:return null;return if(!r.retried&&r.risks.isNotEmpty()&&!r.retryBox.empty)FieldRetry(r.id,r.revision,r.retryBox)else null}
 fun reserve(retry:FieldRetry):Boolean{val r=records[retry.id]?:return false;if(selected!=r.id||r.revision!=retry.revision||r.retried)return false;r.retried=true;return true}
 fun valid(retry:FieldRetry)=selected==retry.id&&records[retry.id]?.revision==retry.revision
}

class LocalRetryBudget {
 private val regular=mutableListOf<Double>();private val local=mutableListOf<Double>()
 var disabled=false;private set
 private fun p95(v:List<Double>)=v.sorted()[min(v.size-1,ceil(v.size*.95).toInt()-1)]
 fun recordRegular(ms:Double){if(ms.isFinite()&&ms>0){regular.add(ms);if(regular.size>32)regular.removeAt(0)}}
 fun deadline(captured:Double,now:Double,maxAge:Double,thermalAllowed:Boolean,newerFrameReady:Boolean):Double? {
  val available=min(300.0,maxAge-(now-captured)-50)
  if(disabled||!thermalAllowed||newerFrameReady||available<=0||regular.isEmpty())return null
  val estimate=if(local.size>=3)p95(local)else p95(regular)
  return if(estimate<=available)min(captured+maxAge-50,now+300)else null
 }
 fun recordLocal(ms:Double){local.add(ms);if(local.size>32)local.removeAt(0);if(ms>300)disabled=true}
 fun resetSession(){regular.clear();local.clear();disabled=false}
}

object BoundaryPixels {
 @JvmStatic @JvmOverloads fun clipped(gray:ByteArray,width:Int,height:Int,box:Box,includeVertical:Boolean=true):Boolean {
  if(width<=4||height<=4||gray.size!=width*height||box.empty)return false
  val x0=box.x.toInt().coerceIn(0,width-1);val x1=ceil(box.right).toInt().coerceIn(0,width-1)
  val y0=box.y.toInt().coerceIn(0,height-1);val y1=ceil(box.bottom).toInt().coerceIn(0,height-1)
  val samples=mutableListOf<Int>();for(y in y0..y1 step max(1,(y1-y0)/8))for(x in x0..x1 step max(1,(x1-x0)/8))samples.add(gray[y*width+x].toInt()and 255)
  if(samples.isEmpty()||samples.sorted()[samples.size*3/4]<=160)return false
  fun run(points:List<Pair<Int,Int>>):Boolean{var n=0;for((x,y)in points){n=if((gray[y*width+x].toInt()and 255)<100)n+1 else 0;if(n>=2)return true};return false}
  return (x0<=1&&run((y0..y1).map{0 to it}))||(x1>=width-2&&run((y0..y1).map{width-1 to it}))||(includeVertical&&y0<=1&&run((x0..x1).map{it to 0}))||(includeVertical&&y1>=height-2&&run((x0..x1).map{it to height-1}))
 }
}

/** Local OCR may clarify a marker, never silently replace visible digits or masks. */
fun ScanObservation.reconcilingLocal(refined:ScanObservation):ScanObservation {
 for(original in fields.filter{it.risks.isNotEmpty()}){
  val current=refined.fields.firstOrNull{it.anchor.intersects(original.box)&&(it.baseHint.startsWith(original.baseHint)||original.baseHint.startsWith(it.baseHint))}?:return this
  if(FieldRisk.privacy in original.risks&&current.candidates.any{it.kind!=ScanKind.privacy})return this
  if(FieldRisk.incompleteExtension in original.risks){
   val raw=sourceLines.filter{it.box.intersects(original.box)}.sortedBy{it.box.y}.joinToString(""){it.text}
   val suffix=raw.filter{it in '0'..'9'}.drop(11)
   val full=current.candidates.firstOrNull{it.kind==ScanKind.virtual}
   if(suffix.isNotEmpty()&&full!=null&&!full.value.substringAfter("转").startsWith(suffix))return this
  }
 }
 return refined
}
