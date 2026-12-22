package com.smartscanner.engine

import android.graphics.Bitmap
import com.smartscanner.core.*

/** Invoked serially on a session worker. Implementations must finish before releasing the bitmap. */
interface RecognitionBackend:AutoCloseable {
 val supportsLocalRefinement:Boolean
 fun recognizeText(image:Bitmap):List<ScanLine>
}

/** 可选的原行补读能力。旧引擎继续使用 recognizeText。 */
interface PhoneRecognitionBackend : RecognitionBackend {
    fun recognizePhones(image: Bitmap, config: ScanConfiguration, allowRetry: Boolean): PhoneReading
}

/** Optional larger detection pass on a later camera frame, using the same model session. */
interface AdaptivePhoneBackend : PhoneRecognitionBackend {
    fun recognizeDetailedPhones(image: Bitmap, config: ScanConfiguration, allowRetry: Boolean): PhoneReading
}

data class PhoneReading(val lines: List<ScanLine>, val retried: Boolean, val recovered: Boolean)

interface BarcodeRecognitionBackend:AutoCloseable {
 fun decodeCodes(image:Bitmap,kinds:Set<ScanKind>, formats:Set<String> = emptySet(), multiple:Boolean = false):List<ScanCandidate>
}

/** Optional worker-owned numeric diagnostics. Never include decoded text or images. */
interface BarcodeDecodeDiagnostics {
 val lastDecodeMetrics:Map<String,Double>
}

/** Optional direct-Y input. Implementations must not retain the supplied frame. */
interface LuminanceBarcodeBackend {
 fun decodeLuminance(image:LuminanceFrame,kinds:Set<ScanKind>, formats:Set<String> = emptySet(), multiple:Boolean = false):List<ScanCandidate>
}
