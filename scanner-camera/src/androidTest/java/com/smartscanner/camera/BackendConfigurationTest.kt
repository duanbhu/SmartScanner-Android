package com.smartscanner.camera

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.smartscanner.core.ScanConfiguration
import com.smartscanner.core.ScanKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class BackendConfigurationTest {
 private fun queuedUpdates(update:(ScanSession)->Unit,verify:(ScanSession)->Unit){
  val instrumentation=InstrumentationRegistry.getInstrumentation()
  lateinit var session:ScanSession
  instrumentation.runOnMainSync{session=ScanSession(ApplicationProvider.getApplicationContext<Context>())}
  val failure=AtomicReference<Throwable?>()
  try{
   instrumentation.runOnMainSync{
    // Hold main until both updates are queued, so defaults cannot depend on scheduling luck.
    val caller=Thread{try{update(session)}catch(error:Throwable){failure.set(error)}}
    caller.start();caller.join(5000);assertFalse("Background configure blocked",caller.isAlive)
   }
   instrumentation.runOnMainSync{
    failure.get()?.let{throw AssertionError("Background configure failed",it)}
    verify(session)
   }
  }finally{instrumentation.runOnMainSync{session.close()}}
 }
 @Test fun implicitConfigurationRetainsBothQueuedSelections(){
  queuedUpdates({session->
   session.configure(ScanConfiguration(),ScannerEngine.GOOGLE,BarcodeEngine.MLKIT)
   session.configure(ScanConfiguration())
  },{session->
   assertEquals(ScannerEngine.GOOGLE,session.recognitionEngine)
   assertEquals(BarcodeEngine.MLKIT,session.barcodeEngine)
   assertEquals(RecognitionBackends.availabilityError(ScannerEngine.GOOGLE)!=null,session.lastError is EngineUnavailableException)
  })
 }
 @Test fun explicitTextSelectionRetainsQueuedBarcodeSelection(){
  queuedUpdates({session->
   session.configure(ScanConfiguration(),ScannerEngine.GOOGLE,BarcodeEngine.MLKIT)
   session.configure(ScanConfiguration(),ScannerEngine.ONNX)
  },{session->
   assertEquals(ScannerEngine.ONNX,session.recognitionEngine)
   assertEquals(BarcodeEngine.MLKIT,session.barcodeEngine)
   assertNull(session.lastError) // Text-only configuration does not require the barcode module.
  })
 }
 @Test fun codeOnlyConfigurationRetainsQueuedMLKitSelection(){
  val config=ScanConfiguration().apply{kinds=setOf(ScanKind.qrcode)}
  queuedUpdates({session->
   session.configure(config,ScannerEngine.ONNX,BarcodeEngine.MLKIT)
   session.configure(config)
  },{session->
   assertEquals(ScannerEngine.ONNX,session.recognitionEngine)
   assertEquals(BarcodeEngine.MLKIT,session.barcodeEngine)
   assertEquals(RecognitionBackends.barcodeAvailabilityError(BarcodeEngine.MLKIT)!=null,session.lastError is EngineUnavailableException)
  })
 }
 @Test fun explicitBarcodeSelectionRetainsQueuedTextSelection(){
  queuedUpdates({session->
   session.configure(ScanConfiguration(),ScannerEngine.GOOGLE,BarcodeEngine.MLKIT)
   session.configure(ScanConfiguration(),barcodeEngine=BarcodeEngine.ZXING)
  },{session->
   assertEquals(ScannerEngine.GOOGLE,session.recognitionEngine)
   assertEquals(BarcodeEngine.ZXING,session.barcodeEngine)
   assertEquals(RecognitionBackends.availabilityError(ScannerEngine.GOOGLE)!=null,session.lastError is EngineUnavailableException)
  })
 }
 @Test fun freshImplicitConfigurationKeepsOriginalDefaults(){
  queuedUpdates({it.configure(ScanConfiguration())},{session->
   assertEquals(ScannerEngine.ONNX,session.recognitionEngine)
   assertEquals(BarcodeEngine.ZXING,session.barcodeEngine)
   assertNull(session.lastError)
  })
 }
}
