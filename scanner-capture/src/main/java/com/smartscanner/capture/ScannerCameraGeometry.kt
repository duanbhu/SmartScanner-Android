package com.smartscanner.capture

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.view.PreviewView
import java.nio.ByteBuffer

/** Call after layout. One sensor viewport is shared by preview, analysis and optional still capture. */
fun scannerUseCaseGroup(
    view: PreviewView,
    vararg useCases: UseCase,
): UseCaseGroup {
    val viewport = checkNotNull(view.viewPort) { "Scanner preview must be attached and laid out before camera binding" }
    val rotation = checkNotNull(view.display).rotation
    val builder = UseCaseGroup.Builder().setViewPort(viewport)
    useCases.forEach { useCase ->
        when (useCase) {
            is Preview -> useCase.targetRotation = rotation
            is ImageAnalysis -> useCase.targetRotation = rotation
            is ImageCapture -> useCase.targetRotation = rotation
        }
        builder.addUseCase(useCase)
    }
    return builder.build()
}

/** Owned upright bitmap of the shared viewport. The caller still owns/ closes the ImageProxy. */
fun uprightScannerFrame(image: ImageProxy): Bitmap {
    val plane = image.planes.single()
    require(plane.pixelStride == RGBA_BYTES) { "Scanner analysis requires RGBA_8888 output" }
    // Some devices omit padding bytes after the final row; never copy rowStride * height blindly.
    val source = plane.buffer.duplicate()
    val rowBytes = image.width * RGBA_BYTES
    val packed = ByteBuffer.allocate(rowBytes * image.height)
    val row = ByteArray(rowBytes)
    repeat(image.height) { y ->
        source.position(y * plane.rowStride)
        source.get(row)
        packed.put(row)
    }
    val full = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
    var retainsFull = false
    val cropped =
        try {
            full.copyPixelsFromBuffer(packed.apply { rewind() })
            val rect = image.cropRect
            Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height()).also { retainsFull = it === full }
        } finally {
            if (!retainsFull) full.recycle()
        }
    val rotation = image.imageInfo.rotationDegrees
    if (rotation == 0) return cropped
    return try {
        Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    } finally {
        cropped.recycle()
    }
}

private const val RGBA_BYTES = 4

/** Owned JPEG still, cropped to the preview viewport and rotated upright. */
fun uprightScannerStill(image: ImageProxy): Bitmap = uprightScannerStill(image, PhotoSizeLimit())

internal fun uprightScannerStill(
    image: ImageProxy,
    limit: PhotoSizeLimit,
): Bitmap {
    val buffer = image.planes[0].buffer.duplicate()
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val decode =
        BitmapFactory.Options().apply {
            inSampleSize = limit.sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decode))
    if (!limit.accepts(decoded.width, decoded.height)) {
        decoded.recycle()
        error("Decoded photo exceeds the configured photo limit")
    }
    val scaleX = decoded.width.toDouble() / bounds.outWidth
    val scaleY = decoded.height.toDouble() / bounds.outHeight
    val source = image.cropRect
    val rect =
        Rect(
            floor(source.left * scaleX).toInt().coerceIn(0, decoded.width - 1),
            floor(source.top * scaleY).toInt().coerceIn(0, decoded.height - 1),
            ceil(source.right * scaleX).toInt().coerceIn(1, decoded.width),
            ceil(source.bottom * scaleY).toInt().coerceIn(1, decoded.height),
        )
    val cropped =
        try {
            Bitmap.createBitmap(decoded, rect.left, rect.top, rect.width(), rect.height())
        } catch (error: IllegalArgumentException) {
            decoded.recycle()
            throw error
        }
    if (cropped !== decoded) decoded.recycle()
    val rotation = image.imageInfo.rotationDegrees
    if (rotation == 0) return cropped
    return try {
        Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    } finally {
        cropped.recycle()
    }
}
