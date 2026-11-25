package com.smartscanner.barcode
import android.graphics.Bitmap
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.smartscanner.core.*
import com.smartscanner.engine.BarcodeRecognitionBackend
/** Local barcode decoding only; this module has no text-recognition backend. */
class BarcodeDecoder:BarcodeRecognitionBackend {
 override fun decodeCodes(image:Bitmap,kinds:Set<ScanKind>)=decode(image,kinds)
 override fun close(){reader.reset()}
 private val reader=MultiFormatReader()
 fun decode(bitmap:Bitmap,kinds:Set<ScanKind>):List<ScanCandidate> {
  val pixels=IntArray(bitmap.width*bitmap.height);bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
  val formats=mutableListOf<BarcodeFormat>()
  if(ScanKind.qrcode in kinds)formats.add(BarcodeFormat.QR_CODE)
  if(ScanKind.barcode in kinds)formats.addAll(listOf(BarcodeFormat.CODE_128,BarcodeFormat.CODE_39,BarcodeFormat.CODE_93,BarcodeFormat.CODABAR,BarcodeFormat.ITF,BarcodeFormat.EAN_13,BarcodeFormat.EAN_8,BarcodeFormat.UPC_A,BarcodeFormat.UPC_E,BarcodeFormat.PDF_417,BarcodeFormat.DATA_MATRIX,BarcodeFormat.AZTEC))
  return try {
   reader.setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to formats,DecodeHintType.TRY_HARDER to true))
   val result=reader.decodeWithState(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width,bitmap.height,pixels))))
   listOf(ScanCandidate(if(result.barcodeFormat==BarcodeFormat.QR_CODE)ScanKind.qrcode else ScanKind.barcode,result.text,1.0,false,barcodeFormat=result.barcodeFormat.name))
  }catch(_:NotFoundException){emptyList()}finally{reader.reset()}
 }
}
