package com.smartscanner.engine

import android.graphics.Bitmap
import com.smartscanner.core.*

/** Invoked serially on a session worker. Implementations must finish before releasing the bitmap. */
interface RecognitionBackend:AutoCloseable {
 val supportsLocalRefinement:Boolean
 fun recognizeText(image:Bitmap):List<ScanLine>
}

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
