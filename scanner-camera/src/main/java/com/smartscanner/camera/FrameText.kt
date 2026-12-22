package com.smartscanner.camera

import android.graphics.Bitmap
import com.smartscanner.core.*
import com.smartscanner.engine.AdaptivePhoneBackend
import com.smartscanner.engine.PhoneRecognitionBackend
import com.smartscanner.engine.RecognitionBackend
import kotlin.math.abs

internal fun recognizeFrameText(backend: RecognitionBackend, image: Bitmap, config: ScanConfiguration,
                                allowRetry: Boolean, detailed: Boolean = false): ScanObservation {
    val reading = when {
        backend !is PhoneRecognitionBackend || config.kinds != ScanScenario.PHONE_OR_VIRTUAL.kinds -> null
        detailed && backend is AdaptivePhoneBackend -> backend.recognizeDetailedPhones(image, config, allowRetry)
        else -> backend.recognizePhones(image, config, allowRetry)
    }
    val lines = reading?.lines ?: backend.recognizeText(image)
    val parsed = NumberParser.extract(lines, config.supportsLineBreaks,
        Box(0.0, 0.0, image.width.toDouble(), image.height.toDouble()),
        phoneLineBreaks = config.phoneLineBreaks, extensionLineBreaks = config.extensionLineBreaks)
    if (reading != null) {
        val metrics = parsed.layoutMetrics.toMutableMap()
        if (reading.retried) metrics["lineRetryCount"] = 1.0
        if (reading.recovered) metrics["numberRecovered"] = 1.0
        if (reading.recovered || parsed.candidates.any {
            it.direct && it.confidence > config.highConfidenceThreshold && weakEdges(image, it.box)
        }) metrics["numberNeedsConfirmation"] = 1.0
        parsed.layoutMetrics = metrics
    }
    return parsed
}

// 模糊数字也可能取得高分。只检查号码行右侧的水平亮度变化，不丢弃低对比度的候选。
private fun weakEdges(image: Bitmap, box: Box): Boolean {
    val left = box.x.toInt().coerceIn(0, image.width)
    val top = box.y.toInt().coerceIn(0, image.height)
    val width = box.right.toInt().coerceIn(left, image.width) - left
    val height = box.bottom.toInt().coerceIn(top, image.height) - top
    if (width < 8 || height < 4) return true
    val row = IntArray(width)
    val sampleRows = minOf(height, 48)
    var edges = 0
    fun gray(pixel: Int) = (77 * (pixel shr 16 and 255) + 150 * (pixel shr 8 and 255) + 29 * (pixel and 255)) shr 8
    for (y in 0 until sampleRows) {
        image.getPixels(row, 0, width, left, top + y * height / sampleRows, width, 1)
        for (x in width / 3 until width) {
            if (abs(gray(row[x]) - gray(row[x - 1])) >= 30) edges++
        }
    }
    return edges * 50 < (width - width / 3) * sampleRows
}
