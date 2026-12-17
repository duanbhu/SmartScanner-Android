package com.smartscanner.barcode.mlkit

import android.graphics.Bitmap
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.*
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.smartscanner.engine.BarcodeRecognitionBackend
import com.smartscanner.core.*

/** Bundled barcode model. Does not depend on OCR or ZXing. */
class MLKitBarcodeBackend:BarcodeRecognitionBackend {
 private val scanners=mutableMapOf<List<Int>,BarcodeScanner>()
 private var closed=false
 private companion object { val lock=Any() }
 override fun decodeCodes(image:Bitmap,kinds:Set<ScanKind>, formats:Set<String>, multiple:Boolean):List<ScanCandidate> = synchronized(lock){
  check(Looper.myLooper()!=Looper.getMainLooper()){ "Recognition must run on a worker thread" };check(!closed)
  val selected=kinds.filter{it==ScanKind.barcode||it==ScanKind.qrcode}.toSet()
  if(selected.isEmpty())return@synchronized emptyList()
  val allowed = buildList {
   if (ScanKind.qrcode in selected) add(Barcode.FORMAT_QR_CODE)
   if (ScanKind.barcode in selected) addAll(listOf(Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39,
       Barcode.FORMAT_CODE_93, Barcode.FORMAT_CODABAR, Barcode.FORMAT_ITF, Barcode.FORMAT_EAN_13,
       Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_PDF417,
       Barcode.FORMAT_DATA_MATRIX, Barcode.FORMAT_AZTEC))
  }.filter { formats.isEmpty() || formatName(it) in formats }
  if (allowed.isEmpty()) return@synchronized emptyList()
  val scanner = scanners.getOrPut(allowed) {
   BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(allowed.first(), *allowed.drop(1).toIntArray()).build())
  }
  Tasks.await(scanner.process(InputImage.fromBitmap(image,0))).mapNotNull{code->
   val value=code.rawValue?:return@mapNotNull null
   val kind=if(code.format==Barcode.FORMAT_QR_CODE)ScanKind.qrcode else ScanKind.barcode
   if(kind !in selected)return@mapNotNull null
   val b=code.boundingBox
   ScanCandidate(kind,value,1.0,false,if(b==null)Box()else Box(b.left.toDouble(),b.top.toDouble(),b.width().toDouble(),b.height().toDouble()),barcodeFormat=formatName(code.format))
  }
 }
 private fun formatName(format:Int):String?=when(format){
  Barcode.FORMAT_CODE_128->"CODE_128";Barcode.FORMAT_CODE_39->"CODE_39";Barcode.FORMAT_CODE_93->"CODE_93"
  Barcode.FORMAT_CODABAR->"CODABAR";Barcode.FORMAT_ITF->"ITF";Barcode.FORMAT_EAN_13->"EAN_13"
  Barcode.FORMAT_EAN_8->"EAN_8";Barcode.FORMAT_UPC_A->"UPC_A";Barcode.FORMAT_UPC_E->"UPC_E"
  Barcode.FORMAT_QR_CODE->"QR_CODE";Barcode.FORMAT_PDF417->"PDF_417";Barcode.FORMAT_DATA_MATRIX->"DATA_MATRIX"
  Barcode.FORMAT_AZTEC->"AZTEC";else->null
 }
 override fun close()=synchronized(lock){if(!closed){scanners.values.forEach{it.close()};scanners.clear();closed=true}}
}
