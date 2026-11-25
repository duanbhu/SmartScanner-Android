package com.smartscanner.camera

import android.content.Context
import android.graphics.Bitmap
import com.paddle.ocr.EngineConfig
import com.paddle.ocr.PaddleOCR
import com.paddle.ocr.PaddleOCRConfig
import com.smartscanner.core.*
import com.smartscanner.engine.*
import kotlinx.coroutines.runBlocking

/** Selected by the host, independently of the requested result kinds. */
enum class ScannerEngine { ONNX, GOOGLE }
enum class BarcodeEngine { ZXING, MLKIT }

class EngineUnavailableException(message:String,cause:Throwable?=null):IllegalStateException(message,cause)

internal object RecognitionBackends {
 private const val googleClass="com.smartscanner.google.GoogleRecognitionBackend"
 private fun barcodeClass(engine:BarcodeEngine)=when(engine){
  BarcodeEngine.ZXING->"com.smartscanner.barcode.BarcodeDecoder"
  BarcodeEngine.MLKIT->"com.smartscanner.barcode.mlkit.MLKitBarcodeBackend"
 }
 private fun module(engine:BarcodeEngine)=if(engine==BarcodeEngine.ZXING)"scanner-barcode" else "scanner-barcode-mlkit"
 private fun <T> available(name:String,type:Class<T>,module:String):EngineUnavailableException?=try{
  Class.forName(name,false,type.classLoader).asSubclass(type);null
 }catch(error:ReflectiveOperationException){unavailable(module,error)}catch(error:LinkageError){unavailable(module,error)}
 private fun unavailable(module:String,error:Throwable)=EngineUnavailableException("Selected backend requires optional com.smartscanner:$module",error)
 fun availabilityError(engine:ScannerEngine)=if(engine==ScannerEngine.ONNX)null else available(googleClass,RecognitionBackend::class.java,"scanner-google")
 fun barcodeAvailabilityError(engine:BarcodeEngine)=available(barcodeClass(engine),BarcodeRecognitionBackend::class.java,module(engine))
 private fun <T> instantiate(name:String,type:Class<T>,module:String):T=try{
  Class.forName(name).asSubclass(type).getConstructor().newInstance()
 }catch(error:ReflectiveOperationException){throw unavailable(module,error)}catch(error:LinkageError){throw unavailable(module,error)}
 fun create(context:Context,engine:ScannerEngine):RecognitionBackend=when(engine){
  ScannerEngine.ONNX->ONNXRecognitionBackend(context)
  ScannerEngine.GOOGLE->instantiate(googleClass,RecognitionBackend::class.java,"scanner-google")
 }
 fun createBarcode(engine:BarcodeEngine)=instantiate(barcodeClass(engine),BarcodeRecognitionBackend::class.java,module(engine))
}

internal class ONNXRecognitionBackend(private val context:Context):RecognitionBackend {
 override val supportsLocalRefinement=true
 private var ocr:PaddleOCR?=null
 override fun recognizeText(image:Bitmap):List<ScanLine> {
  val backend=ocr?:runBlocking{PaddleOCR.create(context,PaddleOCRConfig(detLimitSideLen=640,detLimitType="max",recScoreThresh=.5f,recBatchSize=1),EngineConfig(numThreads=2))}.also{ocr=it}
  return runBlocking{backend.recognize(image)}.results.map {r->
   val xs=r.box.points.map{it.x.toDouble()};val ys=r.box.points.map{it.y.toDouble()}
   ScanLine(r.text,r.confidence.toDouble(),Box(xs.min(),ys.min(),xs.max()-xs.min(),ys.max()-ys.min()),r.characterConfidences,r.characterPositions)
  }
 }
 override fun close(){runBlocking{ocr?.release()};ocr=null}
}
