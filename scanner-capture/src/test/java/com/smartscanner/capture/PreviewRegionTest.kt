package com.smartscanner.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewRegionTest {
    @Test
    fun matchingViewportPreservesRegion() {
        val region = CaptureRegion(.1f, .2f, .9f, .8f)
        val mapped = mapPreviewRegion(region, 400, 800, 200, 400)!!
        assertEquals(region.left, mapped.left, .0001f)
        assertEquals(region.top, mapped.top, .0001f)
        assertEquals(region.right, mapped.right, .0001f)
        assertEquals(region.bottom, mapped.bottom, .0001f)
    }

    @Test
    fun tallPreviewMapsIntoCenterOfWiderFrame() {
        val mapped = mapPreviewRegion(CaptureRegion(0f, 0f, 1f, 1f), 400, 800, 400, 400)!!
        assertEquals(.25f, mapped.left, .0001f)
        assertEquals(.75f, mapped.right, .0001f)
        assertEquals(0f, mapped.top, .0001f)
        assertEquals(1f, mapped.bottom, .0001f)
    }

    @Test
    fun widePreviewMapsIntoCenterOfTallerFrame() {
        val mapped = mapPreviewRegion(CaptureRegion(0f, 0f, 1f, 1f), 800, 400, 400, 400)!!
        assertEquals(.25f, mapped.top, .0001f)
        assertEquals(.75f, mapped.bottom, .0001f)
        assertEquals(0f, mapped.left, .0001f)
        assertEquals(1f, mapped.right, .0001f)
    }

    @Test
    fun absentRegionRemainsAbsent() {
        assertNull(mapPreviewRegion(null, 400, 800, 400, 400))
    }
}
