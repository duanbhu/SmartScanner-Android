package com.smartscanner.capture

import androidx.camera.core.AspectRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerResolutionPolicyTest {
    @Test
    fun `portrait screen chooses wide sensor stream after sensor rotation`() {
        for (rotation in listOf(90, 270)) {
            val policy = ScannerResolutionPolicy(1080, 2400, rotation)
            assertEquals(AspectRatio.RATIO_16_9, policy.preferredAspectRatio)
        }
        assertEquals(AspectRatio.RATIO_4_3, ScannerResolutionPolicy(1080, 2400, 0).preferredAspectRatio)
    }

    @Test
    fun `compact portrait preview prefers standard ratio`() {
        assertEquals(AspectRatio.RATIO_4_3, ScannerResolutionPolicy(900, 1200, 90).preferredAspectRatio)
    }

    @Test
    fun `square analysis fallback cannot outrank supported wide streams`() {
        val policy = ScannerResolutionPolicy(1080, 2400, 90)
        val sizes = listOf(size(1088, 1088), size(1920, 1080), size(1280, 720), size(640, 480))
        val ordered = policy.order(sizes, policy.analysisPixels)
        assertEquals(size(1280, 720), ordered.first())
        assertEquals(size(1920, 1080), ordered[1])
        assertEquals(sizes.toSet(), ordered.toSet())
    }

    @Test
    fun `devices without 720p retain their supported sizes and mod16 alignment`() {
        val policy = ScannerResolutionPolicy(1080, 2400, 90)
        val sizes = listOf(size(1088, 1088), size(1920, 1088), size(960, 540))
        val ordered = policy.order(sizes, policy.analysisPixels)
        assertEquals(size(960, 540), ordered.first())
        assertEquals(size(1920, 1088), ordered[1])
        assertEquals(sizes.toSet(), ordered.toSet())
    }

    @Test
    fun `missing preferred ratio falls back to wider field before square`() {
        val policy = ScannerResolutionPolicy(1080, 2400, 90)
        val sizes = listOf(size(1088, 1088), size(640, 480), size(1280, 960))
        assertEquals(size(1280, 960), policy.order(sizes, policy.analysisPixels).first())
        assertTrue(policy.order(emptyList(), policy.analysisPixels).isEmpty())
    }

    @Test
    fun `preview resolution follows window while analysis retains performance target`() {
        val policy = ScannerResolutionPolicy(1080, 2400, 90)
        val sizes = listOf(size(1280, 720), size(1920, 1080), size(3840, 2160))
        assertEquals(size(1920, 1080), policy.order(sizes, policy.previewPixels).first())
        assertEquals(size(1280, 720), policy.order(sizes, policy.analysisPixels).first())
    }

    private fun size(
        width: Int,
        height: Int,
    ) = ScannerStreamSize(width, height)
}
