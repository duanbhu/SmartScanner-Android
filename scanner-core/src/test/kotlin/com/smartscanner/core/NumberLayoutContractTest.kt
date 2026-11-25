package com.smartscanner.core
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class NumberLayoutContractTest {
 @Test fun competitionBoundariesAndBudget() {
  val a=Box(20.0,20.0,280.0,30.0);val b=Box(20.0,60.0,150.0,30.0)
  fun line(s:String,box:Box)=ScanLine(s,.99,box)
  fun parse(vararg ls:ScanLine)=NumberParser.extract(ls.toList(),true,Box(0.0,0.0,640.0,640.0))
  assertEquals(listOf("13800138000转1234"),parse(line("13800138000转123",a),line("4",b)).candidates.map{it.value})
  assertEquals(listOf("13800138000转123"),parse(line("13800138000转123",a),line("4",Box(200.0,60.0,30.0,30.0))).candidates.map{it.value})
  val faint=NumberParser.extract(listOf(line("13800138000转123",a),ScanLine("4",.3,b)),true)
  assertEquals(listOf("13800138000转123"),faint.candidates.map{it.value})
  val twoVirtual=parse(line("13800138000转1234 15900139000转5678",a))
  assertEquals(setOf("13800138000转1234","15900139000转5678"),twoVirtual.candidates.map{it.value}.toSet())
  val wholeRow=parse(line("随机字段:13800138000",a),line("1234",b))
  assertEquals(listOf("13800138000"),wholeRow.candidates.map{it.value})
  val unknownLatin=parse(line("Text:1380013",a),line("8000",b))
  assertEquals(listOf("13800138000"),unknownLatin.candidates.map{it.value})
  val courier=parse(line("YT13800138000 15900139000",a))
  assertEquals(listOf("15900139000"),courier.candidates.map{it.value})
  val maskAndPhone=parse(line("138****8000 13800138000",a));val maskCore=ScanCore(ScanConfiguration());var maskEvent:ScanEvent?=null
  repeat(3){n->val time=n*200.0;maskEvent=maskCore.consume(maskAndPhone,maskCore.ticket(time),time+30)}
  assertEquals(listOf("13800138000"),maskEvent?.candidates?.map{it.value})
  val digitPieces="13800138000".map{it.toString()}+listOf("转")+"1234".map{it.toString()}
  val digitRows=digitPieces.mapIndexed{index,s->line(s,Box(20.0,20.0+index*25,15.0,20.0))}
  assertEquals(listOf("13800138000转1234"),NumberParser.extract(digitRows,true).candidates.map{it.value})
  val independent=parse(line("13800",a),line("15900139000",b))
  assertEquals(listOf("15900139000"),independent.candidates.map{it.value})
  val core=ScanCore(ScanConfiguration());assertNotNull(core.consume(independent,core.ticket(0.0),30.0))
  val sameRow=parse(line("13800138000 15900139000",a));assertEquals(2,sameRow.candidates.size)
  val actual=ScanCore(ScanConfiguration());assertNull(actual.consume(sameRow,actual.ticket(0.0),30.0))
  val repeated=ScanCore(ScanConfiguration());val observation=parse(line("1380013",a),line("8000",b));val ticket=repeated.ticket(0.0)
  repeat(6){assertNull(repeated.consume(observation,ticket,30.0))}
  val many=(0 until 70).map{line("备注",Box(0.0,it*40.0,200.0,30.0))}
  val crowded=(0 until 40).map{line("1380013"+(8000+it),Box(20.0,it*100.0,280.0,30.0))}
  val crowdCore=ScanCore(ScanConfiguration());val crowd=NumberParser.extract(crowded,true,Box(0.0,0.0,640.0,640.0))
  crowdCore.consume(crowd,crowdCore.ticket(0.0),30.0);assertTrue(crowdCore.trackedFieldCount<=32)
  val capped=NumberParser.extract(many,true)
  assertEquals(1.0,capped.layoutMetrics["budgetExceeded"]!!,0.0);assertTrue(capped.layoutMetrics["fragmentCount"]!!<=64)
  val protected=NumberParser.extract(many+line("13800138000",Box(0.0,3000.0,200.0,30.0)),true)
  assertEquals(listOf("13800138000"),protected.candidates.map{it.value})
 }
 @Test fun sharedLayoutContract() {
  val root=File(System.getProperty("scanner.fixtures")).parentFile.parentFile
  val rows=JSONObject(File(root,"docs/number-layout-vnext-cases.json").readText()).getJSONArray("cases")
  for(i in 0 until rows.length()) {
   val row=rows.getJSONObject(i);val name=row.getString("id");val options=row.getJSONObject("options");val expected=row.getJSONObject("expected")
   val raw=row.getJSONArray("lines")
   val lines=(0 until raw.length()).map { n->val l=raw.getJSONObject(n);val b=l.getJSONArray("box");ScanLine(l.getString("text"),l.getDouble("confidence"),Box(b.getDouble(0),b.getDouble(1),b.getDouble(2),b.getDouble(3))) }
   val kinds=options.getJSONArray("kinds")
   val cfg=ScanConfiguration().apply { this.kinds=(0 until kinds.length()).map{ScanKind.valueOf(kinds.getString(it))}.toSet();minimumConfirmations=2 }
   val observation=NumberParser.extract(lines,imageBounds=Box(0.0,0.0,640.0,640.0),phoneLineBreaks=options.getBoolean("phoneLineBreaks"),extensionLineBreaks=options.getBoolean("extensionLineBreaks"))
   val core=ScanCore(cfg);val delivered=mutableListOf<String>()
   repeat(4){n->val t=n*200.0;val e=core.consume(observation,core.ticket(t),t+30)
    if(e!=null){val out=core.deliver(e.id);if(out!=null){delivered.addAll(out.candidates.map{it.key});assertTrue(name,n+1>=expected.optInt("minimumDistinctFrames",1))}}
   }
   val selected=expected.getJSONArray("selected")
   val wanted=(0 until selected.length()).map{val c=selected.getJSONObject(it);c.getString("kind")+":"+c.getString("value")}.sorted()
   assertEquals(name,wanted,delivered.sorted())
   if(wanted.isEmpty()) {
    val reasons=listOf("ok","noFragment","privacyExcluded","outsideNeighborhood","fieldBoundary","invalidMain","incompleteExtension","associationAmbiguous","targetConflict","outputKindDisabled","waitingForConfirmations","budgetExceeded")
    assertEquals(name,reasons.indexOf(expected.getString("reason")).toDouble(),core.performanceMetrics["decisionReasonCode"]!!,0.0)
   }
  }
 }
}
