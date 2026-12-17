package com.smartscanner.core
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import java.io.File
class FieldAnalysisTest {
 private val bounds=Box(0.0,0.0,300.0,240.0)
 private fun parse(text:String,clipped:Boolean=false):ScanObservation{val box=Box(20.0,60.0,240.0,20.0);return NumberParser.extract(listOf(ScanLine(text,.99,box)),true,bounds,if(clipped)listOf(box)else emptyList())}
 private fun core()=ScanCore(ScanConfiguration().also{it.highConfidenceThreshold=1.0})
 private fun frame(c:ScanCore,n:Int,o:ScanObservation):ScanEvent?{val t=n*200.0;return c.consume(o,c.ticket(t),t+40)}
 @Test fun livePrivacyLocalExtractionAndDenseMasks() {
  for ((samples, expected) in listOf(
   listOf("张** 138****8000","姓名：赵** 电话：138****8000","138****8000（备用）") to "138****8000",
   listOf("水水冰水水水水8000","水水米水米水水8000","水水冰水米水水8000") to "1******8000",
   listOf("138水水米水8000","138****8000","138水水冰水水8000") to "138****8000"
  )) {
   val c = ScanCore(ScanScenario.CONTACT.configuration(OcrEngine.PPOCR))
   for ((i, raw) in samples.withIndex()) {
    val t = i * 200.0
    val ticket = c.ticket(t)
    val o = parse(raw)
    c.observeRisks(o, ticket, t + 10)
    val event = c.consume(o, ticket, t + 20)
    if (i < 2) { assertNull(raw, event); continue }
    assertEquals(raw, 3, event?.hits)
    assertEquals(expected, c.deliver(requireNotNull(event).id)?.candidates?.first()?.value)
   }
  }
 }

 @Test fun nextLabelAfterPrefixlessRecoveredMask() {
  val c = ScanCore(ScanScenario.CONTACT.configuration(OcrEngine.PPOCR))
  val weak = parse("水水米水米水水8000")
  assertNull(frame(c, 0, weak))
  assertNull(frame(c, 1, weak))
  val pending = requireNotNull(frame(c, 2, weak))
  assertEquals(ScanKind.privacy, c.deliver(pending.id)?.candidates?.first()?.kind)
  assertEquals(ScanKind.phone, frame(c, 3, parse("13912341234"))?.candidates?.first()?.kind)
 }

 @Test fun uncertainMaskPreservesOnlyMatchingPrivacyVotes() {
  val settings = ScanScenario.CONTACT.configuration(OcrEngine.PPOCR).apply {
   confirmations = mapOf(ScanKind.privacy to 2)
  }
  val good = parse("138****8000")
  val c = ScanCore(settings)
  assertNull(frame(c, 0, good))
  assertNull(frame(c, 1, parse("138米水8000")))
  assertEquals(2, frame(c, 2, good)?.hits)
  for (bad in listOf("138米水8001", "138水水水水8001", "139水水水水8000", "138****800")) {
   val switched = ScanCore(settings)
   assertNull(frame(switched, 0, good))
   assertNull(frame(switched, 1, parse(bad)))
   assertNull(bad, frame(switched, 2, good))
   assertEquals(bad, 2, frame(switched, 3, good)?.hits)
  }
 }

 @Test fun weakPrivacyIsLiveOnlyAndCannotAuthorizeDialing() {
  val settings = ScanScenario.CONTACT.configuration(OcrEngine.PPOCR)
  val weak = parse("138水水米水8000")
  assertNull(ScanCore.recognizeStill(weak, settings))
  val disabled = core()
  val live = ScanCore(settings)
  for (n in 0..3) assertNull(frame(disabled, n, weak))
  assertNull(frame(live, 0, weak))
  for (n in 1..4) assertNull(frame(live, n, parse("13800138000")))
  for (raw in listOf("4444444", "水水水水水水800", "水水水水水水80001", "138斗米关大8000", "张** 8000",
      "水水字字水水水8000", "****1234室", "SF138****8000", "地址：水水水水水水8000", "138水水米水\n8000")) {
   val c = ScanCore(settings)
   for (n in 0..3) assertNull(raw, frame(c, n, parse(raw)))
  }
  val phone = ScanCore(settings)
  assertEquals(ScanKind.phone, frame(phone, 0, parse("13844448000"))?.candidates?.first()?.kind)
 }

 @Test fun privacyRecoversWithoutAuthorizingUnmaskedDigits() {
  val c = ScanCore(ScanConfiguration().apply { kinds = setOf(ScanKind.phone, ScanKind.privacy, ScanKind.virtual) })
  assertNull(frame(c, 0, parse("138斗米关大8000")))
  val good = parse("138****8000")
  assertNull(frame(c, 1, good))
  assertNull(frame(c, 2, good))
  val pending = requireNotNull(frame(c, 3, good))
  assertEquals(ScanKind.privacy, c.deliver(pending.id)?.candidates?.first()?.kind)
  for (n in 4..8) assertNull(frame(c, n, parse("13800138000")))
  for (n in 9..13) assertNull(frame(c, n, parse("13800138000转1234")))
 }

 @Test fun maskedTailRequiresFreshMatchingVotes() {
  val c = ScanCore(ScanConfiguration().apply {
   kinds = setOf(ScanKind.phone, ScanKind.privacy)
   confirmations = mapOf(ScanKind.privacy to 2)
  })
  val incomplete = parse("*******800")
  val good = parse("*******8000")
  assertNull(frame(c, 0, incomplete))
  assertNull(frame(c, 1, good))
  assertNull(frame(c, 2, parse("*******8001")))
  assertNull(frame(c, 3, good))
  val pending = requireNotNull(frame(c, 4, good))
  assertNull(frame(c, 5, incomplete))
  assertNull(c.deliver(pending.id))
  assertNull(frame(c, 6, good))
  val confirmed = requireNotNull(frame(c, 7, good))
  assertEquals(2, c.deliver(confirmed.id)?.hits)
 }

 @Test fun sharedFields(){
  val rows=JSONArray(File(System.getProperty("scanner.fixtures"),"fields.json").readText())
  for(i in 0 until rows.length()){
   val r=rows.getJSONObject(i);val input=r.getJSONArray("lines");val lines=(0 until input.length()).map{val line=input.getJSONObject(it);val b=line.getJSONArray("box");ScanLine(line.getString("text"),.99,Box(b.getDouble(0),b.getDouble(1),b.getDouble(2),b.getDouble(3)))}
   val result=NumberParser.extract(lines,r.getBoolean("lineBreaks"),bounds);val expected=r.getJSONArray("values")
   assertEquals(r.getString("name"),(0 until expected.length()).map{expected.getString(it)}.sorted(),result.candidates.map{it.value}.sorted())
   assertEquals(r.getString("name"),r.getInt("riskyFields"),result.fields.count{it.risks.isNotEmpty()})
  }
 }
 @Test fun incompleteExtensionNeedsFreshCleanFramesAfterMissingOCRAndExpiry(){
  val c=core();assertNull(frame(c,0,parse("13800138000转5")))
  for(n in 1..40)assertNull(frame(c,n,ScanObservation(emptyList())))
  c.cleanup(9000.0);assertNull(frame(c,46,ScanObservation(emptyList())))
  assertNull(frame(c,47,parse("13800138000转1234")));assertNull(frame(c,48,parse("13800138000转1234")));assertNotNull(frame(c,49,parse("13800138000转1234")))
 }
 @Test fun revokePendingAndVotes(){
  val c=core();repeat(2){assertNull(frame(c,it,parse("13800138000")))}
  assertNull(frame(c,2,parse("13800138000转5")))
  for(n in 3..4)assertNull(frame(c,n,parse("13800138000转1234")))
  val pending=frame(c,5,parse("13800138000转1234"))!!;assertEquals(1,c.pendingCount)
  assertNull(frame(c,6,parse("13800138000转5")));assertNull(c.deliver(pending.id));assertEquals(0,c.pendingCount)
 }
 @Test fun clippingAndRecovery(){
  val c=core();assertNull(frame(c,0,parse("13800138000",true)));assertNull(frame(c,1,parse("13800138000")));assertNotNull(frame(c,2,parse("13800138000")))
  val gray=ByteArray(100*40){255.toByte()};val box=Box(75.0,8.0,24.0,20.0)
  assertFalse(BoundaryPixels.clipped(gray,100,40,box));for(y in 12..16)gray[y*100+99]=0;assertTrue(BoundaryPixels.clipped(gray,100,40,box))
 }
 @Test fun normalWrapAndPrivacyIsolation(){
  val c=core();val o=NumberParser.extract(listOf(ScanLine("18379957",.99,Box(20.0,50.0,200.0,20.0)),ScanLine("195",.99,Box(20.0,80.0,60.0,20.0))),true,bounds)
  assertNull(frame(c,0,o));assertNull(frame(c,1,o));assertEquals("18379957195",frame(c,2,o)?.candidates?.first()?.value)
  val d=core();val p=NumberParser.extract(listOf(ScanLine("15543492474_5",.99,Box(20.0,50.0,240.0,20.0)),ScanLine("159****4433",.99,Box(20.0,80.0,220.0,20.0))),true,bounds)
  repeat(10){assertNull(frame(d,it,p))}
 }
 @Test fun clippingRecoversWithSmallVisibleBorderInNarrowROI(){
  val image=Box(0.0,0.0,300.0,116.0)
  fun observation(y:Double,clipped:Boolean):ScanObservation{val b=Box(20.0,y,240.0,80.0);return NumberParser.extract(listOf(ScanLine("13800138000",.99,b)),false,image,if(clipped)listOf(b)else emptyList())}
  val c=core();assertNull(frame(c,0,observation(0.0,true)))
  assertNull(frame(c,1,observation(8.0,true)));assertEquals("13800138000",frame(c,2,observation(8.0,true))?.candidates?.get(0)?.value)
 }
 @Test fun completePhoneAtVerticalEdgeUsesConfidenceFastPath(){
  val b=Box(20.0,36.0,240.0,80.0);val image=Box(0.0,0.0,300.0,116.0)
  fun observation(text:String,score:Double=.99,horizontal:Boolean=false)=NumberParser.extract(listOf(ScanLine(text,score,b)),false,image,if(horizontal)listOf(b)else emptyList(),listOf(b))
  val c=ScanCore(ScanConfiguration());val o=observation("13800138000");val t=c.ticket(0.0);c.observeRisks(o,t,20.0);val e=c.consume(o,t,40.0)
  assertEquals("confidence",e?.method);assertEquals(1,e?.hits);assertNotNull(e?.let{c.deliver(it.id)})
  val low=ScanCore(ScanConfiguration());assertNull(frame(low,0,observation("13800138000",.95)));assertNull(frame(low,1,observation("13800138000",.95)));assertEquals("votes",frame(low,2,observation("13800138000",.95))?.method)
  for(risky in listOf(observation("13800138000转5"))){val blocked=ScanCore(ScanConfiguration());repeat(5){assertNull(frame(blocked,it,risky))}}
 }
 @Test fun deadlines(){
  val b=LocalRetryBudget();assertNull(b.deadline(0.0,100.0,2000.0,true,false));b.recordRegular(100.0)
  assertEquals(400.0,b.deadline(0.0,100.0,2000.0,true,false)!!,0.0)
  assertNull(b.deadline(0.0,1950.0,2000.0,true,false));assertNull(b.deadline(0.0,100.0,2000.0,false,false));assertNull(b.deadline(0.0,100.0,2000.0,true,true))
  b.recordLocal(301.0);assertTrue(b.disabled);assertNull(b.deadline(0.0,100.0,2000.0,true,false))
 }
 @Test fun localIsOneVoteAndOneAttempt(){
  val c=core();val t=c.ticket(0.0);c.observeRisks(parse("13800138000转5"),t,20.0)
  val retry=c.retryRequest()!!;assertTrue(c.reserveRetry(retry));assertNull(c.retryRequest())
  val complete=parse("13800138000转1234");assertNull(c.consume(complete,t,100.0));assertNull(c.consume(complete,t,110.0))
  assertNull(frame(c,1,complete));assertNotNull(frame(c,2,complete))
 }
 @Test fun privacyRevokesAndSurvivesRescan(){
  val c=core();assertNull(frame(c,0,parse("13800138000")));assertNull(frame(c,1,parse("13800138000")));val pending=frame(c,2,parse("13800138000"))!!
  assertNull(frame(c,3,parse("138****8000")));assertNull(c.deliver(pending.id));c.invalidate(true)
  for(n in 4..10)assertNull(frame(c,n,parse("13800138000")))
 }
 @Test fun readableVirtualResolvesClippingButPrivacyRemainsBlocked(){
  val c=core();assertNull(frame(c,0,parse("13800138000转5",true)));val b=Box(1.0,60.0,297.0,20.0)
  val near=NumberParser.extract(listOf(ScanLine("13800138000转123",.99,b)),false,bounds,listOf(b))
  assertNull(frame(c,1,near));assertNull(frame(c,2,near));assertEquals("13800138000转123",frame(c,3,near)?.candidates?.first()?.value)
  val d=core();assertNull(frame(d,0,parse("13800138000")));assertNull(frame(d,1,parse("138斗米关大8000",true)));for(n in 2..8)assertNull(frame(d,n,parse("13800138000转123")))
 }
 @Test fun localConflictsRemainBlocked(){
  val raw=parse("13800138000转5")
  assertTrue(raw.reconcilingLocal(parse("13800138000转1234")).fields[0].risks.isNotEmpty())
  assertTrue(raw.reconcilingLocal(parse("13800138000转5123")).fields[0].risks.isEmpty())
  assertTrue(parse("138斗米关大8000").reconcilingLocal(parse("13800138000转1234")).fields[0].risks.isNotEmpty())
 }
 @Test fun boundedFieldsAndLostSelection(){
  val c=core();var pending:ScanEvent?=null;for(n in 0..2)pending=frame(c,n,parse("13800138000"))
  val fields=listOf(ScanField(Box(20.0,90.0,240.0,20.0),Box(20.0,90.0,240.0,20.0),emptyList(),baseHint="13900139000"),ScanField(Box(20.0,130.0,240.0,20.0),Box(20.0,130.0,240.0,20.0),emptyList(),baseHint="13700137000"))
  assertNull(frame(c,3,ScanObservation(emptyList(),fields=fields,imageBounds=bounds)));assertNull(c.deliver(pending!!.id))
  for(n in 4..103)frame(c,n,parse("1380013"+n.toString().padStart(4,'0')))
  assertTrue(c.trackedFieldCount<=32)
 }

 @Test fun changedInterpretationRevokesAndDigitErrorsNeedConfirmation(){
  val c=core();var pending:ScanEvent?=null;for(n in 0..2)pending=frame(c,n,parse("13800138000"))
  assertNull(frame(c,3,parse("13800138000转1234")));assertNull(c.deliver(pending!!.id))
  assertNull(frame(c,4,parse("13800138000转1234")));assertNotNull(frame(c,5,parse("13800138000转1234")))
  val d=core();assertNull(frame(d,0,parse("13800138000转5")));assertNull(frame(d,1,parse("13800138001")));assertNull(frame(d,2,parse("13800138001")));assertEquals(3,frame(d,3,parse("13800138001"))?.hits)
 }

 @Test fun singleLineDoesNotConsumeUnrelatedFollowingRows(){
  for(text in listOf("13800138000","13800138000转1234"))for(next in listOf("请勿泄漏","谢谢惠顾","2.50","份数：2")){
   val o=NumberParser.extract(listOf(ScanLine(text,.99,Box(20.0,50.0,240.0,20.0)),ScanLine(next,.99,Box(20.0,80.0,100.0,20.0))),true,bounds)
   assertEquals("$text + $next",listOf(text),o.candidates.map{it.value});assertTrue(o.fields[0].risks.isEmpty())
  }
 }
 @Test fun independentPrivacyCannotPoisonStagedSingleLine(){
  for(main in listOf("15543492474","15543492474_5559"))for(reverse in listOf(false,true)){
   val input=listOf(ScanLine(main,.99,Box(20.0,29.0,320.0,61.0)),ScanLine("159****4433",.99,Box(21.0,74.0,218.0,53.0)))
   val o=NumberParser.extract(if(reverse)input.reversed()else input,true,Box(0.0,0.0,360.0,162.0));val c=core();val delivered=mutableListOf<String>()
   for(n in 0..3){val time=n*200.0;val t=c.ticket(time);c.observeRisks(o,t,time+20);c.consume(o,t,time+40)?.let{pending->c.deliver(pending.id)?.let{event->delivered.addAll(event.candidates.map{it.value})}}}
   assertEquals(listOf(main.replace("_","转")),delivered)
  }
 }
 @Test fun differentTargetDoesNotInheritRiskAtSamePosition(){
  val c=core();assertNull(frame(c,0,parse("13800138000转5")));assertNull(frame(c,1,parse("13900139000")));assertNull(frame(c,2,parse("13900139000")))
  val pending=frame(c,3,parse("13900139000"))!!;assertEquals("13900139000",c.deliver(pending.id)?.candidates?.first()?.value)
  assertNull(frame(c,4,parse("13800138000")));assertNull(frame(c,5,parse("13800138000")));assertEquals(3,frame(c,6,parse("13800138000"))?.hits)
 }
 @Test fun virtualLastDigitWrapAndReadableTruncatedTail(){
  val b=Box(20.0,50.0,240.0,20.0);val line=ScanLine("13800138000转565",.99,b);val tail=ScanLine("5",.99,Box(20.0,80.0,20.0,20.0))
  assertEquals(listOf("13800138000转5655"),NumberParser.extract(listOf(line,tail),true,bounds).candidates.map{it.value})
  assertEquals(listOf("13800138000转565"),NumberParser.extract(listOf(line,tail),false,bounds).candidates.map{it.value})
  val fallback=NumberParser.extract(listOf(line),true,bounds,listOf(b));assertTrue(fallback.fields[0].risks.isEmpty())
  assertEquals("13800138000转565",frame(ScanCore(ScanConfiguration()),0,fallback)?.candidates?.first()?.value)
  val privacy=ScanLine("159****4433",.99,tail.box)
  assertEquals(listOf("13800138000转565"),NumberParser.extract(listOf(line,privacy),true,bounds).candidates.filter{it.kind!=ScanKind.privacy}.map{it.value})
 }
 @Test fun labeledVirtualHasOneStableCandidateBeforeClippingAndVoting(){
  val b=Box(0.0,8.0,280.0,80.0);val texts=listOf("15643739495,752","话：15643739495,752","电话：15643739495,752","收件人：15643739495,752");val c=core()
  for((n,text) in texts.withIndex()){
   val o=NumberParser.extract(listOf(ScanLine(text,.99,b)),false,bounds,listOf(b))
   assertEquals(listOf("virtual:15643739495转752"),o.fields[0].candidates.map{it.key});assertTrue(o.fields[0].risks.isEmpty())
   val t=c.ticket(n*200.0);c.observeRisks(o,t,n*200.0+20);val e=c.consume(o,t,n*200.0+40)
   if(n<2)assertNull(e);if(n==2){assertEquals("15643739495转752",e?.candidates?.first()?.value);assertNotNull(e?.let{c.deliver(it.id)})};if(n==3)assertNull(e)
  }
  val labeled=NumberParser.extract(listOf(ScanLine(texts[1],.99,b)),false,bounds,listOf(b));assertEquals("confidence",frame(ScanCore(ScanConfiguration()),0,labeled)?.method)
 }
 @Test fun partialPrivacyTailCannotBecomeCompetingPhone(){
  val a=Box(0.0,3.0,847.0,219.0);val b=Box(0.0,178.0,855.0,200.0)
  for(text in listOf("机号码：191**296","机号码：191*296","机号码：191****2296")){
   val o=NumberParser.extract(listOf(ScanLine("话：15643739495,752",.99,a),ScanLine(text,.93,b)),true,Box(0.0,0.0,876.0,378.0),listOf(a,b));assertTrue(o.fields[1].privacyOnly)
   val c=ScanCore(ScanConfiguration());val values=mutableListOf<String>()
   repeat(3){n->val t=c.ticket(n*200.0);c.observeRisks(o,t,n*200.0+20);c.consume(o,t,n*200.0+40)?.let{e->c.deliver(e.id)?.let{values.addAll(it.candidates.map{it.value})}}}
   assertEquals(listOf("15643739495转752"),values)
  }
 }
 @Test fun wrappedPhoneCompletesPreviouslyClippedPrefix(){
  val a=Box(0.0,0.0,300.0,40.0);val b=Box(0.0,43.0,50.0,40.0);val image=Box(0.0,0.0,320.0,83.0);val line=ScanLine("手机:176-4359-26",.99,a)
  val partial=NumberParser.extract(listOf(line),true,image,listOf(a))
  val full=NumberParser.extract(listOf(line,ScanLine("70",.99,b)),true,image,emptyList(),listOf(a,b))
  assertEquals(listOf("17643592670"),full.candidates.map{it.value});assertFalse(full.fields[0].interior)
  val c=core();assertNull(frame(c,0,partial));assertNull(frame(c,1,full));assertNull(frame(c,2,full));assertEquals("17643592670",frame(c,3,full)?.candidates?.first()?.value)
  assertTrue(NumberParser.extract(listOf(line,ScanLine("70",.99,b)),false,image).candidates.isEmpty())
 }

 @Test fun independentPrivacyAloneBetweenFramesCannotPoisonMain(){
  for(masked in listOf("138****8000","159****4433")){
   val main=ScanLine("13800138000_1234",.90,Box(20.0,0.0,320.0,100.0));val privacy=ScanLine(masked,.99,Box(20.0,75.0,250.0,100.0));val image=Box(0.0,0.0,360.0,200.0)
   fun observation(lines:List<ScanLine>)=NumberParser.extract(lines,true,image)
   val c=core();val delivered=mutableListOf<String>()
   val sequence=listOf(observation(listOf(main,privacy)),observation(listOf(privacy)))+List(4){observation(listOf(main,privacy))}
   for((n,o) in sequence.withIndex()){
    val time=n*200.0;val t=c.ticket(time);c.observeRisks(o,t,time+20)
    c.consume(o,t,time+40)?.let{e->c.deliver(e.id)?.let{delivered.addAll(it.candidates.map{it.value})}}
   }
   assertEquals(masked,listOf("13800138000转1234"),delivered)
  }
 }

 @Test fun movingUnrelatedPrivacyIntoOldPositionCannotPoisonMain(){
  for(masked in listOf("139****8000","138****1234","1******1234","*******1234","138斗米关大1234")){
   val c=core();val delivered=mutableListOf<String>();val sequence=listOf(parse("13800138000转321"),parse(masked))+List(4){parse("13800138000转321")}
   for((n,o) in sequence.withIndex()){
    val time=n*200.0;val t=c.ticket(time);c.observeRisks(o,t,time+20)
    c.consume(o,t,time+40)?.let{e->c.deliver(e.id)?.let{delivered.addAll(it.candidates.map{it.value})}}
   }
   assertEquals(masked,listOf("13800138000转321"),delivered)
  }
 }
 @Test fun maskedNamesAreNotPhonePrivacyFields(){
  for(name in listOf("余**","曹**","客人：耗**","姓名：王**","美团拼好饭#2元**"))assertTrue(name,parse(name).fields.isEmpty())
  for(masked in listOf("1^_^1234","*******1234","138斗米关大8000"))assertTrue(masked,parse(masked).fields.firstOrNull()?.privacyOnly==true)
 }

}
