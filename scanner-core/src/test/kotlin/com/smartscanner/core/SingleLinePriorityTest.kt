package com.smartscanner.core
import org.junit.Assert.*
import org.junit.Test

class SingleLinePriorityTest {
 @Test fun customerNumberLabelAllowsWrappedMainOnly(){
  val a=Box(20.0,20.0,580.0,50.0);val b=Box(20.0,74.0,160.0,50.0)
  val lines=listOf(ScanLine("顾客号码:1380013",.99,a),ScanLine("8000",.99,b))
  val o=NumberParser.extract(lines,true)
  assertEquals(listOf("13800138000"),o.candidates.map{it.value});assertFalse(o.candidates.first().direct)
  val c=ScanCore(ScanConfiguration().apply{minimumConfirmations=2})
  assertNull(c.consume(o,c.ticket(0.0),30.0))
  assertEquals("13800138000",c.consume(o,c.ticket(200.0),230.0)?.candidates?.first()?.value)
  assertTrue(NumberParser.extract(lines,phoneLineBreaks=false).candidates.isEmpty())
  val masked=listOf(lines[0],ScanLine("159****8000",.99,b))
  assertFalse(NumberParser.extract(masked,true).candidates.any{it.kind==ScanKind.phone||it.kind==ScanKind.virtual})
  assertTrue(NumberParser.extract(listOf(lines[0],ScanLine("顾客地址:1号楼8000",.99,b)),true).candidates.isEmpty())
 }
 @Test fun edgePositionWithoutPixelEvidencePreservesTextValidation(){
  val bounds=Box(0.0,0.0,300.0,80.0);val edge=Box(0.0,0.0,300.0,40.0)
  fun parse(text:String)=NumberParser.extract(listOf(ScanLine(text,.99,edge)),true,bounds)
  for(text in listOf("13800138000","13800138000转123")){
   val c=ScanCore(ScanConfiguration());val o=parse(text);val t=c.ticket(0.0)
   c.observeRisks(o,t,20.0);val e=c.consume(o,t,30.0)
   assertEquals(text,e?.candidates?.first()?.value);assertEquals("confidence",e?.method)
  }
  for(text in listOf("1380013800","13800138000转12","138****8000")){
   val c=ScanCore(ScanConfiguration());val o=parse(text)
   repeat(4){n->val time=n*200.0;val t=c.ticket(time);c.observeRisks(o,t,time+20);assertNull(c.consume(o,t,time+30))}
  }
 }
 private val box=Box(20.0,20.0,240.0,30.0)
 private val next=Box(20.0,55.0,90.0,30.0)
 @Test fun independentSwitchesAndPrivacy(){
  val partial=listOf(ScanLine("13800138",.99,box),ScanLine("000",.99,next))
  assertTrue(NumberParser.extract(partial,true,phoneLineBreaks=false,extensionLineBreaks=true).candidates.isEmpty())
  assertEquals("13800138000",NumberParser.extract(partial,phoneLineBreaks=true,extensionLineBreaks=false).candidates.first().value)
  val ext=listOf(ScanLine("13800138000转",.99,box),ScanLine("1234",.99,next))
  assertEquals("13800138000转1234",NumberParser.extract(ext,phoneLineBreaks=false,extensionLineBreaks=true).candidates.first().value)
  assertTrue(NumberParser.extract(ext,true,phoneLineBreaks=true,extensionLineBreaks=false).candidates.isEmpty())
  val masked=listOf(ScanLine("138****",.99,box),ScanLine("8000",.99,next))
  assertTrue(NumberParser.extract(masked,true).candidates.isEmpty())
  val config=ScanConfiguration().apply{kinds=setOf(ScanKind.privacy)};val c=ScanCore(config)
  listOf("1^_^1234", "*******1234", "934*米*1234").forEachIndexed { n, text ->
   val o=NumberParser.extract(listOf(ScanLine(text,.99,box)))
   val t=n*200.0
   val event=c.consume(o,c.ticket(t),t+30)
   if(n<2) assertNull(event) else {
    val delivered=requireNotNull(c.deliver(requireNotNull(event).id))
    assertEquals(3,delivered.hits)
    assertEquals("1******1234",delivered.candidates.first().value)
   }
  }
 }
 @Test fun contextEdgeVotesAndWeakDigits(){
  for(suffix in listOf("未知文字","请联系商家","合计12.30")){
   val o=NumberParser.extract(listOf(ScanLine("13800138000"+suffix,.99,box)),clippedBoxes=listOf(box))
   assertEquals(listOf("13800138000"),o.candidates.map{it.value});val c=ScanCore(ScanConfiguration())
   repeat(3){n->val t=n*200.0;val e=c.consume(o,c.ticket(t),t+30);if(n==2)assertNotNull(e)else assertNull(e)}
  }
  assertEquals("13800138000转1234",NumberParser.extract(listOf(ScanLine("13800138000转1234请联系商家",.99,box))).candidates.first().value)
  val o=NumberParser.extract(listOf(ScanLine("13800138000",.99,box,listOf(.6)+List(10){.99})))
  assertFalse(o.candidates.first().direct);assertTrue(o.candidates.first().confidence>.9)
  for(tail in listOf("转12","***1234","斗米关大1234")) assertFalse(NumberParser.extract(listOf(ScanLine("13800138000"+tail,.99,box))).candidates.any{it.kind==ScanKind.phone})
 }
}
