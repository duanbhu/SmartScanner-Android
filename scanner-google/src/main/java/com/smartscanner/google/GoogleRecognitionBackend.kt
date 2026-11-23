package com.smartscanner.google

import android.graphics.Bitmap
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.smartscanner.engine.RecognitionBackend
import com.smartscanner.core.*

/** Genuine ML Kit, with bundled Chinese OCR model. */
class GoogleRecognitionBackend:RecognitionBackend {
 override val supportsLocalRefinement=false
 private var text:TextRecognizer?=null
 private var closed=false
 // ML Kit clients may share internal resources across sessions.
 private companion object { val lock=Any() }
 private fun checkWorker(){check(Looper.myLooper()!=Looper.getMainLooper()){ "Recognition must run on a worker thread" };check(!closed){"Backend is closed"}}
 override fun recognizeText(image:Bitmap):List<ScanLine> = synchronized(lock){
  checkWorker()
  val recognizer=text?:TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()).also{text=it}
  Tasks.await(recognizer.process(InputImage.fromBitmap(image,0))).textBlocks.flatMap{it.lines}.mapNotNull{line->
   val b=line.boundingBox?:return@mapNotNull null
   // Android's bundled v2 recognizer supplies actual line confidence (unlike ML Kit iOS).
   ScanLine(line.text,line.confidence.toDouble(),Box(b.left.toDouble(),b.top.toDouble(),b.width().toDouble(),b.height().toDouble()))
  }
 }
 override fun close()=synchronized(lock){if(!closed){text?.close();text=null;closed=true}}
}
