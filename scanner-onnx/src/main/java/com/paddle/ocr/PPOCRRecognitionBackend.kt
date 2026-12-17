package com.paddle.ocr

import android.content.Context
import android.graphics.Bitmap
import com.smartscanner.core.Box
import com.smartscanner.core.ScanLine
import com.smartscanner.engine.RecognitionBackend
import kotlinx.coroutines.runBlocking

class PPOCRRecognitionBackend(private val context:Context):RecognitionBackend {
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
