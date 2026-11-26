package com.smartscanner.capture

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class ScannerCameraGeometryTest {
    @Test fun streamShapeCropRotationAndStridePreservePixels() {
        for ((width, height) in listOf(12 to 12, 16 to 10, 10 to 16)) {
            for (padding in listOf(0, 8)) {
                for (rotation in listOf(0, 90, 180, 270)) {
                    verify(width, height, padding, rotation)
                }
            }
        }
    }

    @Test fun stillPhotoUsesViewportCropAndUprightRotation() {
        val source = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.RED)
        val bytes =
            java.io.ByteArrayOutputStream().use { output ->
                source.compress(Bitmap.CompressFormat.JPEG, 95, output)
                output.toByteArray()
            }
        source.recycle()
        for (rotation in listOf(0, 90, 180, 270)) {
            val crop = Rect(10, 8, 70, 48)
            val plane =
                proxy(ImageProxy.PlaneProxy::class.java) { name ->
                    if (name == "getBuffer") ByteBuffer.wrap(bytes) else null
                }
            val info = proxy(ImageInfo::class.java) { name -> if (name == "getRotationDegrees") rotation else null }
            val image =
                proxy(ImageProxy::class.java) { name ->
                    when (name) {
                        "getPlanes" -> arrayOf(plane)
                        "getCropRect" -> crop
                        "getImageInfo" -> info
                        else -> null
                    }
                }
            val result = uprightScannerStill(image)
            try {
                val swap = rotation == 90 || rotation == 270
                assertEquals(if (swap) 40 else 60, result.width)
                assertEquals(if (swap) 60 else 40, result.height)
            } finally {
                result.recycle()
            }
        }
    }

    @Test fun sampledStillPreservesViewportAndRotationWithinPhotoBudget() {
        val source = Bitmap.createBitmap(801, 603, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.RED)
        val bytes =
            java.io.ByteArrayOutputStream().use {
                source.compress(Bitmap.CompressFormat.JPEG, 90, it)
                it.toByteArray()
            }
        source.recycle()
        val plane = proxy(ImageProxy.PlaneProxy::class.java) { if (it == "getBuffer") ByteBuffer.wrap(bytes) else null }
        val info = proxy(ImageInfo::class.java) { if (it == "getRotationDegrees") 90 else null }
        val image =
            proxy(ImageProxy::class.java) {
                when (it) {
                    "getPlanes" -> arrayOf(plane)
                    "getCropRect" -> Rect(80, 60, 720, 540)
                    "getImageInfo" -> info
                    else -> null
                }
            }
        val limit = PhotoSizeLimit(256, 256L * 192)
        val result = uprightScannerStill(image, limit)
        try {
            org.junit.Assert.assertTrue(limit.accepts(result.width, result.height))
            org.junit.Assert.assertTrue(result.height > result.width)
            org.junit.Assert.assertTrue(result.width in 119..122)
            org.junit.Assert.assertTrue(result.height in 159..162)
        } finally {
            result.recycle()
        }
    }

    private fun verify(
        width: Int,
        height: Int,
        padding: Int,
        rotation: Int,
    ) {
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) for (x in 0 until width) source.setPixel(x, y, android.graphics.Color.rgb(x * 10, y * 10, 0))
        val pixels = ByteBuffer.allocate(width * height * 4)
        source.copyPixelsToBuffer(pixels)
        source.recycle()
        val stride = width * 4 + padding
        val buffer = ByteBuffer.allocate((height - 1) * stride + width * 4)
        repeat(height) { y ->
            buffer.position(y * stride)
            buffer.put(pixels.array(), y * width * 4, width * 4)
        }
        val crop = Rect(2, 1, width - 3, height - 2)
        val plane =
            proxy(ImageProxy.PlaneProxy::class.java) { name ->
                when (name) {
                    "getBuffer" -> buffer.apply { rewind() }
                    "getPixelStride" -> 4
                    "getRowStride" -> stride
                    else -> null
                }
            }
        val info = proxy(ImageInfo::class.java) { name -> if (name == "getRotationDegrees") rotation else null }
        val image =
            proxy(ImageProxy::class.java) { name ->
                when (name) {
                    "getPlanes" -> arrayOf(plane)
                    "getWidth" -> width
                    "getHeight" -> height
                    "getCropRect" -> crop
                    "getImageInfo" -> info
                    else -> null
                }
            }
        val result = uprightScannerFrame(image)
        try {
            val swaps = rotation == 90 || rotation == 270
            assertEquals(if (swaps) crop.height() else crop.width(), result.width)
            assertEquals(if (swaps) crop.width() else crop.height(), result.height)
            for (y in 0 until crop.height()) {
                for (x in 0 until crop.width()) {
                    val (dx, dy) =
                        when (rotation) {
                            90 -> crop.height() - 1 - y to x
                            180 -> crop.width() - 1 - x to crop.height() - 1 - y
                            270 -> y to crop.width() - 1 - x
                            else -> x to y
                        }
                    assertEquals(android.graphics.Color.rgb((x + crop.left) * 10, (y + crop.top) * 10, 0), result.getPixel(dx, dy))
                }
            }
        } finally {
            result.recycle()
        }
    }

    private fun <T> proxy(
        type: Class<T>,
        getter: (String) -> Any?,
    ): T = type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ -> getter(method.name) })!!
}
