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
   if(!model.session.isConfigured)model.session.configure(config)
   model.session.lastError?.let { error ->
    setResult(Activity.RESULT_CANCELED, Intent().putExtra("error", "engineUnavailable").putExtra("errorMessage", error.message))
    finish()
    return
   }
   if (config.kinds.all { it.isCode }) scanner.setScanRegion(RectF(0f,0f,1f,1f))
   else if (config.pairsOrderAndNumber) scanner.useDefaultScanRegion(verticalOffsetDp = 52f)
   scanner.shadesOutsideScanRegion = !config.pairsOrderAndNumber
  }catch(_:IllegalArgumentException){setResult(Activity.RESULT_CANCELED,Intent().putExtra("error","invalidConfiguration"));finish();return}
  model.session.resultListener=ScanResultListener{r->setResult(Activity.RESULT_OK,ScanContract.resultIntent(r));finish()}
  if(ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)scanner.bind(this,model.session)else permission.launch(Manifest.permission.CAMERA)
 }
 override fun onDestroy(){scanner.unbind();model.session.resultListener=null;super.onDestroy()}
}
sealed interface ScanOutcome {
 data class Success(val result: ScanResult) : ScanOutcome
 data class Failure(val code: String, val message: String?) : ScanOutcome
 data object Cancelled : ScanOutcome
}
class ScanContract:ActivityResultContract<ScanConfiguration,ScanOutcome>(){
 override fun createIntent(context:Context,input:ScanConfiguration):Intent {
  input.validate()
  input.validateEngines()
  return Intent(context,ScannerActivity::class.java).apply {
   putExtra("ocrEngine",input.ocrEngine?.name);putExtra("barcodeEngine",input.barcodeEngine?.name)
   putExtra("orderNumberPattern",input.orderNumberPattern);putExtra("formats",input.barcodeFormats.toTypedArray())
   putExtra("multipleCodes",input.detectMultipleCodes);putExtra("parallelRecognition",input.parallelRecognition)
   putExtra("kinds",input.kinds.map {it.name}.toTypedArray());putExtra("confirmations",ScanKind.entries.map {input.hits(it)}.toIntArray())
   putExtra("high",input.highConfidenceThreshold);putExtra("minimum",input.minimumCandidateConfidence);putExtra("hits",input.minimumConfirmations)
   putExtra("interval",input.recognitionIntervalMs);putExtra("window",input.candidateWindowMs);putExtra("maxWindow",input.maxCandidateWindowMs);putExtra("maxAge",input.maxFrameAgeMs);putExtra("lost",input.targetLostResetMs)
   input.phoneLineBreaks?.let{putExtra("phoneLineBreaks",it)};input.extensionLineBreaks?.let{putExtra("extensionLineBreaks",it)}
   putExtra("capacity",input.candidateCapacity);putExtra("events",input.eventCapacity);putExtra("lineBreaks",input.supportsLineBreaks);putExtra("requiresOrderNumber",input.requiresOrderNumber);putExtra("roiSnapshot",input.includeROISnapshot);putExtra("photo",input.needAutoPhoto)
  }
 }
 override fun parseResult(resultCode:Int,intent:Intent?):ScanOutcome {
  intent?.getStringExtra("error")?.let { return ScanOutcome.Failure(it, intent.getStringExtra("errorMessage")) }
  if (resultCode != Activity.RESULT_OK || intent == null) return ScanOutcome.Cancelled
  val id = intent.getStringExtra("eventID") ?: return ScanOutcome.Failure("invalidResult", null)
  return ScanOutcome.Success(ScanResult(id,intent.getStringExtra("phone"),intent.getStringExtra("virtualNumber"),intent.getStringExtra("privacyNumber"),intent.getStringExtra("barcode"),intent.getStringExtra("qrcode"),intent.getDoubleExtra("confidence",0.0),intent.getIntExtra("count",0),intent.getStringExtra("method")?:"unknown",intent.getStringExtra("roiUri")?.let(Uri::parse),intent.getStringExtra("pictureUri")?.let(Uri::parse),
      intent.getStringExtra("orderNumber"), intent.getStringExtra("barcodeFormat"),
      intent.getStringExtra("ocrEngine")?.let(OcrEngine::valueOf), intent.getStringExtra("barcodeEngine")?.let(BarcodeEngine::valueOf)))
 }
 companion object {
  internal fun configuration(intent:Intent)=ScanConfiguration().apply {
   intent.getStringArrayExtra("kinds")?.let {kinds=it.map(ScanKind::valueOf).toSet()}
   ocrEngine=intent.getStringExtra("ocrEngine")?.let(OcrEngine::valueOf)
   barcodeEngine=intent.getStringExtra("barcodeEngine")?.let(BarcodeEngine::valueOf)
   orderNumberPattern=intent.getStringExtra("orderNumberPattern")
   barcodeFormats=intent.getStringArrayExtra("formats")?.toSet().orEmpty()
   detectMultipleCodes=intent.getBooleanExtra("multipleCodes",false)
   parallelRecognition=intent.getBooleanExtra("parallelRecognition",false)
   minimumConfirmations=intent.getIntExtra("hits",3)
   intent.getIntArrayExtra("confirmations")?.let {require(it.size==ScanKind.entries.size);confirmations=ScanKind.entries.zip(it.toList()).toMap()}
   highConfidenceThreshold=intent.getDoubleExtra("high",.95);minimumCandidateConfidence=intent.getDoubleExtra("minimum",.5)
   if (intent.hasExtra("interval")) recognitionIntervalMs = intent.getDoubleExtra("interval", recognitionIntervalMs)
   candidateWindowMs=intent.getDoubleExtra("window",2000.0);maxCandidateWindowMs=intent.getDoubleExtra("maxWindow",6000.0);maxFrameAgeMs=intent.getDoubleExtra("maxAge",2000.0);targetLostResetMs=intent.getDoubleExtra("lost",800.0)
   phoneLineBreaks=if(intent.hasExtra("phoneLineBreaks"))intent.getBooleanExtra("phoneLineBreaks",false)else null;extensionLineBreaks=if(intent.hasExtra("extensionLineBreaks"))intent.getBooleanExtra("extensionLineBreaks",false)else null
   candidateCapacity=intent.getIntExtra("capacity",32);eventCapacity=intent.getIntExtra("events",16);supportsLineBreaks=intent.getBooleanExtra("lineBreaks",false);requiresOrderNumber=intent.getBooleanExtra("requiresOrderNumber",false);includeROISnapshot=intent.getBooleanExtra("roiSnapshot",false);needAutoPhoto=intent.getBooleanExtra("photo",false)
   validate()
  }
  internal fun resultIntent(r:ScanResult)=Intent().apply {
   putExtra("eventID",r.eventID);putExtra("phone",r.phone);putExtra("virtualNumber",r.virtualNumber);putExtra("privacyNumber",r.privacyNumber);putExtra("barcode",r.barcode);putExtra("qrcode",r.qrcode)
   putExtra("orderNumber",r.orderNumber);putExtra("barcodeFormat",r.barcodeFormat)
   putExtra("ocrEngine",r.ocrEngine?.name);putExtra("barcodeEngine",r.barcodeEngine?.name)
   putExtra("confidence",r.confidence);putExtra("count",r.confirmationCount);putExtra("method",r.confirmationMethod);putExtra("roiUri",r.roiUri?.toString());putExtra("pictureUri",r.pictureUri?.toString())
   (r.pictureUri?:r.roiUri)?.let {clipData=android.content.ClipData.newRawUri("scanner",it);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
  }
 }
}
