package com.smartscanner.capture

import androidx.camera.core.AspectRatio
import kotlin.math.abs
import kotlin.math.min

data class ScannerStreamSize(
    val width: Int,
    val height: Int,
) {
    val pixels: Long get() = width.toLong() * height
}

/** Chooses supported sensor sizes after accounting for their rotation into the portrait preview. */
class ScannerResolutionPolicy(
    private val viewWidth: Int,
    private val viewHeight: Int,
    private val rotationDegrees: Int,
) {
    init {
        require(viewWidth > 0 && viewHeight > 0)
    }

    val preferredAspectRatio: Int =
        if (visibleFraction(STANDARD) >= visibleFraction(WIDE)) AspectRatio.RATIO_4_3 else AspectRatio.RATIO_16_9

    val analysisPixels: Long = ANALYSIS_PIXELS
    val previewPixels: Long = (viewWidth.toLong() * viewHeight).coerceIn(ANALYSIS_PIXELS, MAX_PREVIEW_PIXELS)

    /** Keeps every fallback candidate; CameraX still negotiates the supported use-case combination. */
    fun order(
        sizes: List<ScannerStreamSize>,
        targetPixels: Long,
    ): List<ScannerStreamSize> =
        sizes.sortedWith(
            compareBy<ScannerStreamSize>(
                { if (matchesPreferredRatio(it)) 0 else 1 },
                { if (matchesPreferredRatio(it)) 0.0 else -visibleFraction(it) },
                { abs(it.pixels - targetPixels) },
                { it.pixels },
            ),
        )

    private fun matchesPreferredRatio(size: ScannerStreamSize): Boolean {
        val preferred = if (preferredAspectRatio == AspectRatio.RATIO_4_3) STANDARD else WIDE
        val ratio = size.width.toDouble() / size.height
        val preferredRatio = preferred.width.toDouble() / preferred.height
        // CameraX includes mod-16 aligned sizes such as 1920x1088 in the 16:9 family.
        return abs(ratio / preferredRatio - 1.0) <= ASPECT_TOLERANCE
    }

    private fun visibleFraction(size: ScannerStreamSize): Double {
        val swap = rotationDegrees % HALF_TURN != 0
        val uprightRatio = if (swap) size.height.toDouble() / size.width else size.width.toDouble() / size.height
        val viewRatio = viewWidth.toDouble() / viewHeight
        return min(uprightRatio / viewRatio, viewRatio / uprightRatio)
    }

    private companion object {
        val STANDARD = ScannerStreamSize(4, 3)
        val WIDE = ScannerStreamSize(16, 9)
        const val HALF_TURN = 180
        const val ASPECT_TOLERANCE = 0.02
        const val ANALYSIS_PIXELS = 1280L * 720
        const val MAX_PREVIEW_PIXELS = 1920L * 1080
    }
}
