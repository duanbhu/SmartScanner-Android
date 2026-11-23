package com.smartscanner.sample.kotlin
import android.Manifest
import android.content.pm.PackageManager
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
  val status=when(currentStatus){"scanning"->"正在扫描";"fieldIncomplete"->"当前号码不完整，继续识别";"multipleTargets"->"请将目标号码放在框内中央";else->currentStatus}
  label.text=if(lastResult.isEmpty())status else "$lastResult\n$status"
 }
 private var count=0
 private var frames=0
 private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){if(it)scanner.bind(this,model.session)else label.text="请允许使用相机"}
 override fun onCreate(state:Bundle?){super.onCreate(state);scanner=ScannerView(this);val root=FrameLayout(this);root.addView(scanner);label=TextView(this).apply{setTextColor(-1);setBackgroundColor(0xaa000000.toInt());text="仅识别手机号／虚拟转接号\n请将完整号码及分机号放入框内";textSize=20f};root.addView(label,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));val reset=Button(this).apply{text="重新识别当前目标";setOnClickListener{lastResult="";currentStatus="scanning";renderStatus();model.session.rescanCurrentTarget()}};root.addView(reset,FrameLayout.LayoutParams(-2,140,Gravity.TOP or Gravity.END));setContentView(root)
  val c=ScanConfiguration();c.supportsLineBreaks=true;c.kinds=setOf(ScanKind.phone,ScanKind.virtual)
  if(!model.session.isConfigured)model.session.configure(c,intent.getStringExtra("recognitionEngine")?.let(ScannerEngine::valueOf)?:ScannerEngine.ONNX,intent.getStringExtra("barcodeEngine")?.let(BarcodeEngine::valueOf)?:BarcodeEngine.ZXING)
  title="SmartScanner · ${model.session.recognitionEngine}"
  model.session.resultListener=ScanResultListener{count++;lastResult="已识别 $count 次\n${it.virtualNumber?:it.phone}\n${it.confirmationMethod} · ${it.confirmationCount} 帧";renderStatus();android.util.Log.i("SmartScanner","delivered count=$count hits=${it.confirmationCount}")}
  model.session.statusListener=ScanStatusListener{currentStatus=it;renderStatus()}
  model.session.lastError?.let{currentStatus=it.message?:"engineUnavailable";renderStatus()}
  model.session.diagnosticListener=ScanDiagnosticListener{_,latency,_,candidates,_->frames++;if(frames%50==0)android.util.Log.i("SmartScanner","frames=$frames latencyMs=$latency candidates=$candidates")}
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.session)else permission.launch(Manifest.permission.CAMERA)
 }
 override fun onDestroy(){scanner.unbind();model.session.resultListener=null;model.session.statusListener=null;model.session.diagnosticListener=null;super.onDestroy()}
}
