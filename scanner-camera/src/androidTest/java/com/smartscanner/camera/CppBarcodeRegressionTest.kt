package com.smartscanner.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.smartscanner.barcode.BarcodeDecoder
import com.smartscanner.core.LuminanceFrame
import com.smartscanner.core.ScanKind
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class CppBarcodeRegressionTest {
    private fun code(format: BarcodeFormat, text: String, width: Int = 900, height: Int = 180): Bitmap {
        val bits = MultiFormatWriter().encode(text, format, width, height, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        return Bitmap.createBitmap(bits.width, bits.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(IntArray(bits.width * bits.height) { i ->
                if (bits[i % bits.width, i / bits.width]) Color.BLACK else Color.WHITE
            }, 0, bits.width, 0, 0, bits.width, bits.height)
        }
    }

    private fun gray(bitmap: Bitmap): LuminanceFrame {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return LuminanceFrame(bitmap.width, bitmap.height, ByteArray(pixels.size) { i ->
            val p = pixels[i]
            (((p shr 16 and 255) + 2 * (p shr 8 and 255) + (p and 255)) / 4).toByte()
        })
    }

    @Test fun existingFormatsAndPayloadsMatchOnBitmapAndDirectY() {
        val samples = listOf(
            Triple(BarcodeFormat.CODE_128, "SS1234567890123", "SS1234567890123"),
            Triple(BarcodeFormat.CODE_39, "ABC12345", "ABC12345"),
            Triple(BarcodeFormat.CODE_39, "\$A123", "\$A123"),
            Triple(BarcodeFormat.CODE_93, "ABC12345", "ABC12345"),
            Triple(BarcodeFormat.CODABAR, "A123456A", "123456"),
            Triple(BarcodeFormat.ITF, "123456789012", "123456789012"),
            Triple(BarcodeFormat.EAN_13, "5901234123457", "5901234123457"),
            Triple(BarcodeFormat.EAN_8, "96385074", "96385074"),
            Triple(BarcodeFormat.UPC_A, "042100005264", "042100005264"),
            Triple(BarcodeFormat.UPC_E, "04252614", "04252614"),
            Triple(BarcodeFormat.QR_CODE, "https://example.org/中文", "https://example.org/中文"),
            Triple(BarcodeFormat.DATA_MATRIX, "DATA-123", "DATA-123"),
            Triple(BarcodeFormat.AZTEC, "AZTEC-123", "AZTEC-123"),
            Triple(BarcodeFormat.PDF_417, "PDF-123", "PDF-123"),
        )
        BarcodeDecoder().use { decoder ->
            for ((format, input, expected) in samples) {
                val bitmap = code(format, input, 900, if (format in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC)) 900 else 180)
                try {
                    val kinds = setOf(if (format == BarcodeFormat.QR_CODE) ScanKind.qrcode else ScanKind.barcode)
                    for (results in listOf(decoder.decodeCodes(bitmap, kinds), decoder.decodeLuminance(gray(bitmap), kinds))) {
                        assertEquals("$format count", 1, results.size)
                        assertEquals("$format payload", expected, results.single().value)
                        assertEquals("$format format", format.name, results.single().barcodeFormat)
                    }
                    assertEquals(1.0, decoder.lastDecodeMetrics.getValue("barcodeNative"), 0.0)
                    if (format !in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417)) {
                        assertTrue("$format needs supporting lines", decoder.lastDecodeMetrics.getValue("barcodeLineCount") >= 2.0)
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    @Test fun fullScreenEdgesRotationsInversionFineBarsAndTargetChange() {
        BarcodeDecoder().use { decoder ->
            val source = code(BarcodeFormat.CODE_128, "NARROW-123", 440, 70)
            val full = Bitmap.createBitmap(2160, 3840, Bitmap.Config.ARGB_8888).apply {
                Canvas(this).apply { drawColor(Color.WHITE); drawBitmap(source, 1600f, 3600f, null) }
            }
            try {
                for (rotation in listOf(0f, 90f, 180f, 270f)) {
                    val rotated = Bitmap.createBitmap(full, 0, 0, full.width, full.height, Matrix().apply { postRotate(rotation) }, false)
                    try {
                        assertEquals("rotation=$rotation", "NARROW-123", decoder.decodeLuminance(gray(rotated), setOf(ScanKind.barcode)).single().value)
                        val m = decoder.lastDecodeMetrics
                        assertTrue(m.getValue("barcodePointLeft") >= 0)
                        assertTrue(m.getValue("barcodePointRight") < rotated.width)
                        assertTrue(m.getValue("barcodePointTop") >= 0)
                        assertTrue(m.getValue("barcodePointBottom") < rotated.height)
                    } finally { if (rotated !== full) rotated.recycle() }
                }
            } finally { source.recycle(); full.recycle() }
            val qr = code(BarcodeFormat.QR_CODE, "NEXT-QR", 400, 400)
            try {
                val y = gray(qr)
                val inverted = LuminanceFrame(y.width, y.height, ByteArray(y.pixels.size) { (255 - (y.pixels[it].toInt() and 255)).toByte() })
                assertEquals("NEXT-QR", decoder.decodeLuminance(inverted, setOf(ScanKind.qrcode)).single().value)
                assertTrue(decoder.decodeLuminance(y, setOf(ScanKind.barcode)).isEmpty())
                assertTrue(decoder.decodeLuminance(y, setOf(ScanKind.phone)).isEmpty())
                assertTrue(decoder.lastDecodeMetrics.isEmpty())
            } finally { qr.recycle() }
            repeat(4) {
                assertTrue(decoder.decodeLuminance(LuminanceFrame(640, 480, ByteArray(640 * 480) { 255.toByte() }), setOf(ScanKind.barcode, ScanKind.qrcode)).isEmpty())
            }
        }
    }

    @Test fun suppliedRealLabelFixtureMatchesExpectedPayload() {
        val args = InstrumentationRegistry.getArguments()
        val path = args.getString("barcodeFixture")
        val expectedPath = args.getString("barcodeExpectedFile")
        assumeTrue("Provide a local fixture and expected payload file", path != null && expectedPath != null)
        val image = requireNotNull(BitmapFactory.decodeFile(path))
        val expected = File(requireNotNull(expectedPath)).readText().trim()
        try {
            BarcodeDecoder().use { decoder ->
                val kinds = setOf(ScanKind.barcode, ScanKind.qrcode)
                val frame = gray(image)
                repeat(5) {
                    val results = decoder.decodeLuminance(frame, kinds)
                    assertTrue("Fixture must decode the printed payload", results.any { it.value == expected })
                    assertTrue("Fixture must not emit a conflicting payload", results.all { it.value == expected })
                    val bitmapResults = decoder.decodeCodes(image, kinds)
                    assertTrue("Bitmap entry must decode", bitmapResults.isNotEmpty())
                    assertTrue("Bitmap entry must agree", bitmapResults.all { it.value == expected })
                }
            }
        } finally { image.recycle() }
    }
}
