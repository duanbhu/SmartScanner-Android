package com.smartscanner.engine

import android.graphics.Bitmap
import com.smartscanner.core.*

/** Invoked serially on a session worker. Implementations must finish before releasing the bitmap. */
interface RecognitionBackend:AutoCloseable {
 val supportsLocalRefinement:Boolean
 fun recognizeText(image:Bitmap):List<ScanLine>
}

interface BarcodeRecognitionBackend:AutoCloseable {
 fun decodeCodes(image:Bitmap,kinds:Set<ScanKind>):List<ScanCandidate>
}
