package com.smartscanner.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.smartscanner.camera.*
import com.smartscanner.core.*

/** ActivityResult is single-shot; continuous scanning uses a ScannerView in the host. */
class ScannerActivity:ComponentActivity() {
 private lateinit var scanner:ScannerView
 private val model by lazy{ViewModelProvider(this)[ScannerViewModel::class.java]}
 private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){if(it)scanner.bind(this,model.session)else{setResult(Activity.RESULT_CANCELED);finish()}}
 override fun onCreate(savedInstanceState:Bundle?){
  super.onCreate(savedInstanceState);scanner=ScannerView(this);setContentView(scanner)
  try {
   val config=ScanContract.configuration(intent);config.mode=ScanMode.singleShot
   if(!model.session.isConfigured)model.session.configure(config,ScanContract.engine(intent),ScanContract.barcodeEngine(intent))
   if(model.session.lastError is EngineUnavailableException){setResult(Activity.RESULT_CANCELED,Intent().putExtra("error","engineUnavailable"));finish();return}
   if(config.kinds.none {it in setOf(ScanKind.phone,ScanKind.privacy,ScanKind.virtual)})scanner.setScanRegion(RectF(0f,0f,1f,1f))
  }catch(_:IllegalArgumentException){setResult(Activity.RESULT_CANCELED,Intent().putExtra("error","invalidConfiguration"));finish();return}
  model.session.resultListener=ScanResultListener{r->setResult(Activity.RESULT_OK,ScanContract.resultIntent(r));finish()}
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.session)else permission.launch(Manifest.permission.CAMERA)
 }
 override fun onDestroy(){scanner.unbind();model.session.resultListener=null;super.onDestroy()}
}
class ScanContract @JvmOverloads constructor(private val engine:ScannerEngine=ScannerEngine.ONNX,private val barcodeEngine:BarcodeEngine=BarcodeEngine.ZXING):ActivityResultContract<ScanConfiguration,ScanResult?>(){
 override fun createIntent(context:Context,input:ScanConfiguration):Intent {
  input.validate()
  return Intent(context,ScannerActivity::class.java).apply {
   putExtra("recognitionEngine",engine.name);putExtra("barcodeEngine",barcodeEngine.name)
   putExtra("kinds",input.kinds.map {it.name}.toTypedArray());putExtra("confirmations",ScanKind.entries.map {input.hits(it)}.toIntArray())
   putExtra("high",input.highConfidenceThreshold);putExtra("minimum",input.minimumCandidateConfidence);putExtra("hits",input.minimumConfirmations)
   putExtra("interval",input.recognitionIntervalMs);putExtra("window",input.candidateWindowMs);putExtra("maxWindow",input.maxCandidateWindowMs);putExtra("maxAge",input.maxFrameAgeMs);putExtra("lost",input.targetLostResetMs)
   input.phoneLineBreaks?.let{putExtra("phoneLineBreaks",it)};input.extensionLineBreaks?.let{putExtra("extensionLineBreaks",it)}
   putExtra("capacity",input.candidateCapacity);putExtra("events",input.eventCapacity);putExtra("lineBreaks",input.supportsLineBreaks);putExtra("secretSheet",input.secretSheet);putExtra("roiSnapshot",input.includeROISnapshot);putExtra("photo",input.needAutoPhoto)
  }
 }
 override fun parseResult(resultCode:Int,intent:Intent?):ScanResult? {
  if(resultCode!=Activity.RESULT_OK||intent==null)return null
  val id=intent.getStringExtra("eventID")?:return null
  return ScanResult(id,intent.getStringExtra("phone"),intent.getStringExtra("virtualNumber"),intent.getStringExtra("privacyNumber"),intent.getStringExtra("barcode"),intent.getStringExtra("qrcode"),intent.getDoubleExtra("confidence",0.0),intent.getIntExtra("count",0),intent.getStringExtra("method")?:"unknown",intent.getStringExtra("roiUri")?.let(Uri::parse),intent.getStringExtra("pictureUri")?.let(Uri::parse))
 }
 companion object {
  internal fun barcodeEngine(intent:Intent)=intent.getStringExtra("barcodeEngine")?.let(BarcodeEngine::valueOf)?:BarcodeEngine.ZXING
  internal fun engine(intent:Intent)=intent.getStringExtra("recognitionEngine")?.let(ScannerEngine::valueOf)?:ScannerEngine.ONNX
  internal fun configuration(intent:Intent)=ScanConfiguration().apply {
   intent.getStringArrayExtra("kinds")?.let {kinds=it.map(ScanKind::valueOf).toSet()}
   minimumConfirmations=intent.getIntExtra("hits",3)
   intent.getIntArrayExtra("confirmations")?.let {require(it.size==ScanKind.entries.size);confirmations=ScanKind.entries.zip(it.toList()).toMap()}
   highConfidenceThreshold=intent.getDoubleExtra("high",.95);minimumCandidateConfidence=intent.getDoubleExtra("minimum",.5)
   recognitionIntervalMs=intent.getDoubleExtra("interval",200.0);candidateWindowMs=intent.getDoubleExtra("window",2000.0);maxCandidateWindowMs=intent.getDoubleExtra("maxWindow",6000.0);maxFrameAgeMs=intent.getDoubleExtra("maxAge",2000.0);targetLostResetMs=intent.getDoubleExtra("lost",800.0)
   phoneLineBreaks=if(intent.hasExtra("phoneLineBreaks"))intent.getBooleanExtra("phoneLineBreaks",false)else null;extensionLineBreaks=if(intent.hasExtra("extensionLineBreaks"))intent.getBooleanExtra("extensionLineBreaks",false)else null
   candidateCapacity=intent.getIntExtra("capacity",32);eventCapacity=intent.getIntExtra("events",16);supportsLineBreaks=intent.getBooleanExtra("lineBreaks",false);secretSheet=intent.getBooleanExtra("secretSheet",false);includeROISnapshot=intent.getBooleanExtra("roiSnapshot",false);needAutoPhoto=intent.getBooleanExtra("photo",false)
   validate()
  }
  internal fun resultIntent(r:ScanResult)=Intent().apply {
   putExtra("eventID",r.eventID);putExtra("phone",r.phone);putExtra("virtualNumber",r.virtualNumber);putExtra("privacyNumber",r.privacyNumber);putExtra("barcode",r.barcode);putExtra("qrcode",r.qrcode)
   putExtra("confidence",r.confidence);putExtra("count",r.confirmationCount);putExtra("method",r.confirmationMethod);putExtra("roiUri",r.roiUri?.toString());putExtra("pictureUri",r.pictureUri?.toString())
   (r.pictureUri?:r.roiUri)?.let {clipData=android.content.ClipData.newRawUri("scanner",it);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
  }
 }
}
