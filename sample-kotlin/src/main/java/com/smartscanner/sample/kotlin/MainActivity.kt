package com.smartscanner.sample.kotlin
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.smartscanner.camera.*
import com.smartscanner.core.*
import com.smartscanner.ui.ScannerView
class MainActivity:ComponentActivity(){
 private val model by lazy{ViewModelProvider(this)[ScannerViewModel::class.java]}
 private lateinit var scanner:ScannerView
 private lateinit var label:TextView
 private var lastResult=""
 private var currentStatus="scanning"
 private fun renderStatus(){
  val status=when(currentStatus){"scanning"->"zxing-cpp · 全屏识别条码／二维码";"fieldIncomplete"->"请将完整条码／二维码放入画面";"multipleTargets"->"请将目标条码／二维码放在框内中央";else->currentStatus}
  label.text=if(lastResult.isEmpty())status else "$lastResult\n$status"
 }
 private var count=0
 private var frames=0
 private var lastMetricsLog=0L
 private val diagnosticWriter=java.util.concurrent.Executors.newSingleThreadExecutor()
 private val diagnosticRows=ArrayDeque<String>() // writer-owned; bounded, numeric values only
 private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){if(it)scanner.bind(this,model.session)else label.text="请允许使用相机"}
 override fun onCreate(state:Bundle?){super.onCreate(state);scanner=ScannerView(this).apply{setScanRegion(RectF(0f,0f,1f,1f))};val root=FrameLayout(this);root.addView(scanner);label=TextView(this).apply{setTextColor(-1);setBackgroundColor(0xaa000000.toInt());text="zxing-cpp · 全屏识别条码／二维码\n将完整条码／二维码放入画面即可";textSize=20f};root.addView(label,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));val reset=Button(this).apply{text="重新识别当前目标";setOnClickListener{lastResult="";currentStatus="scanning";renderStatus();model.session.rescanCurrentTarget()}};root.addView(reset,FrameLayout.LayoutParams(-2,140,Gravity.TOP or Gravity.END));setContentView(root)
  val c=ScanConfiguration();c.kinds=setOf(ScanKind.barcode,ScanKind.qrcode);c.confirmations=mapOf(ScanKind.barcode to 1,ScanKind.qrcode to 1)
  if(!model.session.isConfigured)model.session.configure(c,ScannerEngine.ONNX,BarcodeEngine.ZXING)
  title="SmartScanner · ZXing"
  android.util.Log.i("SmartScanner","configured barcodeEngine=${model.session.barcodeEngine} kinds=${c.kinds}")
  model.session.resultListener=ScanResultListener{count++;lastResult="已识别 $count 次\n${it.barcode?:it.qrcode}\n${it.confirmationMethod} · ${it.confirmationCount} 帧";renderStatus();android.util.Log.i("SmartScanner","delivered engine=${model.session.barcodeEngine} kind=${if(it.barcode!=null)"barcode" else "qrcode"} count=$count hits=${it.confirmationCount}")}
  model.session.statusListener=ScanStatusListener{currentStatus=it;renderStatus()}
  model.session.lastError?.let{currentStatus=it.message?:"engineUnavailable";renderStatus()}
  model.session.diagnosticListener=ScanDiagnosticListener{_,latency,_,candidates,_->frames++;if(frames%50==0)android.util.Log.i("SmartScanner","frames=$frames latencyMs=$latency candidates=$candidates")}
  model.session.performanceListener={metrics->val now=android.os.SystemClock.elapsedRealtime();if(now-lastMetricsLog>=1000||metrics["eventCreated"]==1.0||metrics["callbackDelivered"]==1.0){lastMetricsLog=now;val row="elapsedMs=$now "+metrics.entries.joinToString(" "){(key,value)->"$key=${"%.1f".format(java.util.Locale.US,value)}"};android.util.Log.i("SmartScannerBarcode",row);diagnosticWriter.execute{diagnosticRows.addLast(row);while(diagnosticRows.size>120)diagnosticRows.removeFirst();try{java.io.File(cacheDir,"barcode-performance.log").writeText(diagnosticRows.joinToString("\n"))}catch(_:java.io.IOException){}}}}
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.session)else permission.launch(Manifest.permission.CAMERA)
 }
 override fun onDestroy(){scanner.unbind();model.session.resultListener=null;model.session.statusListener=null;model.session.diagnosticListener=null;model.session.performanceListener=null;diagnosticWriter.shutdown();super.onDestroy()}
}
