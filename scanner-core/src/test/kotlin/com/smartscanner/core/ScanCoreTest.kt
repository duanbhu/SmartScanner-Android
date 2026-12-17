package com.smartscanner.core
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import java.io.File
class ScanCoreTest {
 private fun core(configure:(ScanConfiguration)->Unit={}):ScanCore {val c=ScanConfiguration();c.kinds=setOf(ScanKind.phone);configure(c);return ScanCore(c)}
 private fun o(value:String="13800138000",score:Double=.9)=ScanObservation(listOf(ScanCandidate(ScanKind.phone,value,score,true)))
 private fun frame(c:ScanCore,time:Double,obs:ScanObservation=o(),latency:Double=50.0)=c.consume(obs,c.ticket(time),time+latency)
 @Test fun fixtures(){val rows=JSONArray(File(System.getProperty("scanner.fixtures"),"numbers.json").readText());for(i in 0 until rows.length()){val r=rows.getJSONObject(i);val parsed=NumberParser.extract(listOf(ScanLine(r.getString("text"),.99))).candidates;if(r.isNull("kind"))assertTrue(r.toString(),parsed.isEmpty())else{val c=parsed.firstOrNull {it.kind.name==r.getString("kind")&&it.value==r.getString("value")};assertNotNull(r.toString(),c);assertEquals(r.getBoolean("direct"),c!!.direct)}}}
 @Test fun threshold(){assertNull(frame(core(),0.0,o(score=.95)));assertNotNull(frame(core(),0.0,o(score=.951)));val c=core();repeat(10){assertNull(frame(c,it*200.0,o(score=.49)))}}
 @Test fun duplicateFrames(){val c=core{it.minimumConfirmations=2};val t=c.ticket(0.0);assertNull(c.consume(o(),t,50.0));assertNull(c.consume(o(),t,60.0));assertNotNull(frame(c,200.0))}
 @Test fun adaptive(){val c=core();assertNull(frame(c,0.0,latency=700.0));assertNull(frame(c,700.0,latency=700.0));assertNotNull(frame(c,1400.0,latency=700.0));assertTrue(c.effectiveWindowMs>2000);assertNull(frame(core(),0.0,o(score=.99),2100.0));val slow=core{it.minimumConfirmations=10};frame(slow,0.0,latency=700.0);assertEquals("windowInsufficient",slow.processingLimited)}
 @Test fun pendingAndABACycle(){val c=core();val a=frame(c,0.0,o(score=.99))!!;c.invalidate();assertNull(c.deliver(a.id));val again=frame(c,200.0,o(score=.99))!!;assertNotNull(c.deliver(again.id));c.invalidate();assertNull(frame(c,400.0,o(score=.99)));val b=frame(c,600.0,o("13900139000",.99))!!;c.cancel(b.id);assertNull(frame(c,800.0,o(score=.99)));val b2=frame(c,1000.0,o("13900139000",.99))!!;c.deliver(b2.id);assertNotNull(frame(c,1200.0,o(score=.99)))}
 @Test fun singleShot(){val c=core{it.mode=ScanMode.singleShot};val e=frame(c,0.0,o(score=.99))!!;assertFalse(c.completed);c.invalidate();assertFalse(c.completed);val next=frame(c,200.0,o(score=.99))!!;c.deliver(next.id);assertTrue(c.completed);assertNull(c.deliver(e.id))}
 @Test fun generationAndAmbiguity(){val c=core();val old=c.ticket(0.0);c.invalidate();assertNull(c.consume(o(score=.99),old,10.0));assertNull(frame(c,200.0,ScanObservation(o(score=.99).candidates+o("13900139000",.99).candidates)));assertEquals("multipleTargets",c.processingLimited)}
 @Test fun extensionHint(){val c=core{it.kinds=setOf(ScanKind.phone,ScanKind.virtual)};assertNull(frame(c,0.0,ScanObservation(o(score=.99).candidates,setOf("13800138000"))));for(n in 1..3)assertNull(frame(c,n*200.0,o(score=.99)));assertEquals("confidence",frame(c,800.0,o(score=.99))?.method)}
 @Test fun visualDeparture(){val c=core();c.deliver(frame(c,0.0,o(score=.99))!!.id);repeat(10){assertNull(frame(c,(it+1)*200.0,ScanObservation(emptyList())))};assertNull(frame(c,2200.0,o(score=.99)));frame(c,2250.0,ScanObservation(emptyList(),sceneChanged=true));frame(c,2300.0,ScanObservation(emptyList()));listOf(2400.0,2800.0,3200.0).forEach {frame(c,it,ScanObservation(emptyList(),sceneChanged=true))};assertNotNull(frame(c,3400.0,o(score=.99)))}
 @Test fun sharedTimelines(){
  val rows=JSONArray(File(System.getProperty("scanner.fixtures"),"timelines.json").readText())
  for(index in 0 until rows.length()){
   val r=rows.getJSONObject(index);val c=core{it.minimumConfirmations=r.optInt("hits",3);it.maxCandidateWindowMs=r.optDouble("maxWindow",6000.0)};val emitted=mutableListOf<Int>();val times=r.getJSONArray("captures");val latencies=r.getJSONArray("latencies");val scores=r.getJSONArray("scores")
   for(i in 0 until times.length()){val parsed=NumberParser.extract(listOf(ScanLine(r.optString("text","13800138000"),scores.getDouble(i))));val e=frame(c,times.getDouble(i),parsed,latencies.getDouble(i));if(e!=null){c.deliver(e.id);emitted.add(i)}}
   val events=r.getJSONArray("events");assertEquals(r.getString("name"),(0 until events.length()).map{events.getInt(it)},emitted)
  }
 }
 @Test fun boundedLongReplayAndExpiry(){val c=core();repeat(10000){val e=frame(c,it*200.0,o("138%08d".format(it),.99));if(e!=null)c.deliver(e.id);assertTrue(c.candidateCount<=32);assertTrue(c.pendingCount<=16)};val low=core();frame(low,0.0);low.cleanup(7000.0);assertEquals(0,low.candidateCount)}
 @Test fun secretSheet() {
  val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration())
  val number = o().candidates.single().copy(box = Box(20.0, 20.0, 120.0, 20.0))
  val code = ScanCandidate(ScanKind.barcode, "TEST-LABEL", 1.0, false, Box(10.0, 80.0, 180.0, 50.0))
  val pair = ScanObservation(listOf(number, code))
  assertNull(frame(core, 0.0, ScanObservation(listOf(number))))
  assertNull(frame(core, 200.0, ScanObservation(listOf(code))))
  for (i in 2..3) assertNull(frame(core, i * 200.0, pair))
  assertEquals(2, frame(core, 800.0, pair)?.candidates?.size)
 }
 @Test fun paddedAndInterleavedRgba(){
  val expected=byteArrayOf(1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16)
  for(stride in listOf(4,6)){val row=2*stride+4;val source=java.nio.ByteBuffer.allocate(row*2);for(y in 0..1)for(x in 0..1)for(c in 0..3)source.put(y*row+x*stride+c,expected[(y*2+x)*4+c]);val packed=RgbaPixels.pack(source,2,2,row,stride);val bytes=ByteArray(16);packed.get(bytes);assertArrayEquals(expected,bytes)}
 }
 @Test fun invalidConfiguration(){for(configure in listOf<(ScanConfiguration)->Unit>({it.minimumConfirmations=1},{it.maxCandidateWindowMs=Double.POSITIVE_INFINITY},{it.minimumConfirmations=40})){try{core(configure);fail("Invalid config accepted")}catch(_:IllegalArgumentException){}}}
 @Test fun sharedRealtimeStates(){
  val rows=JSONArray(File(System.getProperty("scanner.fixtures"),"realtime-states.json").readText())
  for(index in 0 until rows.length()){
   val row=rows.getJSONObject(index);val c=core{it.kinds=setOf(ScanKind.phone,ScanKind.virtual);it.minimumConfirmations=row.optInt("confirmations",3)}
   val indices=mutableListOf<Int>();val values=mutableListOf<String>();val hits=mutableListOf<Int>();val frames=row.getJSONArray("frames")
   for(n in 0 until frames.length()){
    val f=frames.getJSONObject(n);val time=f.optDouble("time",n*200.0);val b=f.optJSONArray("box");val box=if(b==null)Box(20.0,60.0,240.0,20.0)else Box(b.getDouble(0),b.getDouble(1),b.getDouble(2),b.getDouble(3));val text=f.getString("text")
    val parsed=NumberParser.extract(if(text.isEmpty())emptyList()else listOf(ScanLine(text,f.getDouble("score"),box)),true,Box(0.0,0.0,300.0,240.0));val observation=parsed.copy(sceneChanged=f.optBoolean("depart",false));val t=c.ticket(time)
    c.observeRisks(observation,t,time+20);c.consume(observation,t,time+40)?.let{e->c.deliver(e.id)?.let{indices.add(n);values.addAll(it.candidates.map{it.value});hits.add(it.hits)}}
   }
   fun ints(key:String)=row.getJSONArray(key).let{a->(0 until a.length()).map{a.getInt(it)}}
   assertEquals(row.getString("name"),ints("events"),indices);assertEquals(row.getString("name"),row.getJSONArray("values").let{a->(0 until a.length()).map{a.getString(it)}},values);assertEquals(row.getString("name"),ints("hits"),hits)
  }
 }
 @Test fun interleavedRawVotesAndPendingConflict(){
  val c=core();assertNull(frame(c,0.0));assertNull(frame(c,200.0));assertNull(frame(c,400.0,o("13900139000")))
  val pending=frame(c,600.0)!!;assertEquals(3,pending.hits)
  assertNull(frame(c,800.0,o("13900139000")));assertNull(c.deliver(pending.id));assertNotNull(frame(c,1000.0,o("13900139000")))
 }

 @Test fun sharedSceneDepartures(){
  val rows=JSONArray(File(System.getProperty("scanner.fixtures"),"scene-departures.json").readText())
  for(index in 0 until rows.length()){
   val row=rows.getJSONObject(index);val c=core{it.kinds=setOf(ScanKind.phone,ScanKind.virtual)};val indices=mutableListOf<Int>();val values=mutableListOf<String>();val hits=mutableListOf<Int>();val frames=row.getJSONArray("frames")
   for(n in 0 until frames.length()){
    val f=frames.getJSONObject(n);val time=f.optDouble("time",n*200.0);val now=time+f.optDouble("latency",40.0);val text=f.getString("text")
    val observation=NumberParser.extract(if(text.isEmpty())emptyList()else listOf(ScanLine(text,f.getDouble("score"),Box(20.0,60.0,240.0,20.0))),true,Box(0.0,0.0,300.0,240.0))
    val scene=SceneFingerprint(DoubleArray(128){f.getDouble("level")});val t=c.ticket(time)
    c.observeRisks(observation,t,now)
    c.consume(observation,t,now,200.0,scene)?.let{e->if(f.optBoolean("cancel",false))c.cancel(e.id)else c.deliver(e.id)?.let{d->indices.add(n);values.addAll(d.candidates.map{it.value});hits.add(d.hits)}}
   }
   fun ints(key:String)=row.getJSONArray(key).let{a->(0 until a.length()).map{a.getInt(it)}}
   val expected=row.getJSONArray("values").let{a->(0 until a.length()).map{a.getString(it)}}
   assertEquals(row.getString("name"),ints("events"),indices);assertEquals(row.getString("name"),expected,values);assertEquals(row.getString("name"),ints("hits"),hits)
  }
 }

}
