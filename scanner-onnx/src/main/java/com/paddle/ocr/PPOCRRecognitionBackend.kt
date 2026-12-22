package com.paddle.ocr

import android.content.Context
import android.graphics.Bitmap
import com.paddle.ocr.engine.OCREngine
import com.smartscanner.core.ScanConfiguration
import com.smartscanner.engine.AdaptivePhoneBackend

class PPOCRRecognitionBackend(private val context: Context) : AdaptivePhoneBackend {
    override val supportsLocalRefinement = true
    private var ocr: OCREngine? = null

    private fun engine() = ocr ?: OCREngine(context.applicationContext,
        PaddleOCRConfig(detLimitSideLen = 640, detLimitType = "max", recScoreThresh = .5f, recBatchSize = 1),
        EngineConfig(numThreads = 2)).also { ocr = it }

    override fun recognizeText(image: Bitmap) = engine().run(image).results.map { it.line() }

    override fun recognizePhones(image: Bitmap, config: ScanConfiguration, allowRetry: Boolean) =
        PhoneRecovery(image, engine(), config, allowRetry).read()

    override fun recognizeDetailedPhones(image: Bitmap, config: ScanConfiguration, allowRetry: Boolean) =
        PhoneRecovery(image, engine(), config, allowRetry, detailed = true).read()

    override fun close() {
        ocr?.release()
        ocr = null
    }
}
