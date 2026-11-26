package com.smartscanner.capture

import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import java.io.Closeable
import java.io.OutputStream

/** Normalized coordinates in the visible FILL_CENTER preview. */
data class CaptureRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f })
        require(left < right && top < bottom)
    }
}

data class CaptureOptions(
    val analysisEnabled: Boolean = true,
    val stillPhotos: Boolean = true,
    val lensFacing: Int = CameraSelector.LENS_FACING_BACK,
    val analysisIntervalMillis: Long = 200,
    val analysisTargetPixels: Long = 1280L * 720,
    /** Preferred still size; hard limit for decoded bitmaps. File JPEGs may use device fallback sizes. */
    val photoSizeLimit: PhotoSizeLimit = PhotoSizeLimit(),
) {
    init {
        require(analysisIntervalMillis >= 0 && analysisTargetPixels > 0)
    }
}

/** A caller-owned unique destination; discard must be idempotent and operation-scoped. */
class PhotoOutput(
    val open: () -> OutputStream?,
    val discard: () -> Unit,
)

/** Borrowed bitmap, valid only during the worker-thread onFrame callback. */
data class CameraFrame(
    val bitmap: Bitmap,
    val timestampNanos: Long,
    val ticket: Long,
)

data class CapturedPhoto(
    val bitmap: Bitmap,
    val capturedAt: Long,
) : Closeable {
    override fun close() {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}
