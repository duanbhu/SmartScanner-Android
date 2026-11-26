package com.smartscanner.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSizeLimitTest {
    @Test fun fullResolutionJpegIsSampledBeforeBitmapAllocation() {
        val limit = PhotoSizeLimit()
        assertEquals(2, limit.sampleSize(4000, 3000))
        assertEquals(4, limit.sampleSize(8000, 6000))
        assertEquals(1, limit.sampleSize(2048, 1536))
    }

    @Test fun bothPanoramicAndSquarePhotosRespectMemoryBudget() {
        val limit = PhotoSizeLimit()
        for ((w, h) in listOf(12000 to 1000, 8000 to 8000, 3000 to 4000, 4097 to 3073)) {
            val sample = limit.sampleSize(w, h)
            assertTrue(limit.accepts((w + sample - 1) / sample, (h + sample - 1) / sample))
        }
        assertFalse(limit.accepts(2048, 2048))
        assertFalse(limit.accepts(3000, 100))
    }

    @Test fun oddDimensionsCannotRoundAboveLimit() {
        val limit = PhotoSizeLimit(100, 10000)
        assertEquals(4, limit.sampleSize(201, 199))
        assertEquals(2, limit.sampleSize(200, 200))
    }

    @Test fun boundedSizesLeadWhileEveryDeviceFallbackRemainsAvailable() {
        val limit = PhotoSizeLimit()
        val sizes =
            listOf(
                ScannerStreamSize(8000, 6000),
                ScannerStreamSize(1280, 720),
                ScannerStreamSize(4000, 3000),
                ScannerStreamSize(2048, 1536),
            )
        assertEquals(
            listOf(sizes[3], sizes[1], sizes[2], sizes[0]),
            limit.order(sizes),
        )
        assertEquals(sizes.toSet(), limit.order(sizes).toSet())
    }

    @Test fun oversizedOnlyDeviceCanBindAndDecodedPhotosStillRespectBudget() {
        val limit = PhotoSizeLimit()
        val sizes = listOf(ScannerStreamSize(8000, 6000), ScannerStreamSize(4000, 3000))
        val ordered = limit.order(sizes)
        assertEquals(sizes.reversed(), ordered)
        for (size in ordered) {
            val sample = limit.sampleSize(size.width, size.height)
            assertTrue(limit.accepts(size.width / sample, size.height / sample))
        }
    }

    @Test fun smallCallerBudgetCannotEraseAllCameraSizes() {
        val limit = PhotoSizeLimit(256, 256L * 192)
        val sizes = listOf(ScannerStreamSize(1920, 1080), ScannerStreamSize(640, 480))
        assertEquals(sizes.reversed(), limit.order(sizes))
        assertTrue(limit.order(emptyList()).isEmpty())
    }
}
