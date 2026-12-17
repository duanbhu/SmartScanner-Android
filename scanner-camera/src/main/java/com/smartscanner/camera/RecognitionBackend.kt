package com.smartscanner.camera

import android.content.Context
import com.smartscanner.engine.*

import com.smartscanner.core.OcrEngine
import com.smartscanner.core.BarcodeEngine

class EngineUnavailableException(message:String,cause:Throwable?=null):IllegalStateException(message,cause)

internal object RecognitionBackends {
 private const val ppocrClass="com.paddle.ocr.PPOCRRecognitionBackend"
 private const val googleClass="com.smartscanner.google.GoogleRecognitionBackend"
 private fun barcodeClass(engine:BarcodeEngine)=when(engine){
  BarcodeEngine.ZXING_CPP->"com.smartscanner.barcode.BarcodeDecoder"
  BarcodeEngine.MLKIT->"com.smartscanner.barcode.mlkit.MLKitBarcodeBackend"
 }
 private fun module(engine:BarcodeEngine)=if(engine==BarcodeEngine.ZXING_CPP)"scanner-barcode" else "scanner-barcode-mlkit"
 private fun <T> available(name:String,type:Class<T>,module:String):EngineUnavailableException?=try{
  Class.forName(name,false,type.classLoader).asSubclass(type);null
 }catch(error:ReflectiveOperationException){unavailable(module,error)}catch(error:LinkageError){unavailable(module,error)}
 private fun unavailable(module:String,error:Throwable)=EngineUnavailableException("Selected backend requires optional com.smartscanner:$module",error)
 fun availabilityError(engine:OcrEngine)=when(engine) {
  OcrEngine.PPOCR -> available(ppocrClass, RecognitionBackend::class.java, "scanner-onnx")
  OcrEngine.MLKIT -> available(googleClass, RecognitionBackend::class.java, "scanner-google")
 }
 fun barcodeAvailabilityError(engine:BarcodeEngine)=available(barcodeClass(engine),BarcodeRecognitionBackend::class.java,module(engine))
 private fun <T> instantiate(name:String,type:Class<T>,module:String):T=try{
  Class.forName(name).asSubclass(type).getConstructor().newInstance()
 }catch(error:ReflectiveOperationException){throw unavailable(module,error)}catch(error:LinkageError){throw unavailable(module,error)}
 fun create(context:Context,engine:OcrEngine):RecognitionBackend=when(engine){
  OcrEngine.PPOCR -> try {
   Class.forName(ppocrClass).asSubclass(RecognitionBackend::class.java).getConstructor(Context::class.java).newInstance(context)
  } catch (error: ReflectiveOperationException) {
   throw unavailable("scanner-onnx", error)
  } catch (error: LinkageError) {
   throw unavailable("scanner-onnx", error)
  }
  OcrEngine.MLKIT->instantiate(googleClass,RecognitionBackend::class.java,"scanner-google")
 }
 fun createBarcode(engine:BarcodeEngine)=instantiate(barcodeClass(engine),BarcodeRecognitionBackend::class.java,module(engine))
}
