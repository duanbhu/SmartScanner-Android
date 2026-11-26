package com.smartscanner.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureViewportTest {
    @Test fun proportionalResizeKeepsBoundComposition() {
        val viewport = CaptureViewport()
        viewport.bound(1080, 2400)
        assertTrue(viewport.matches(540, 1200))
        assertTrue(viewport.matches(2160, 4800))
    }

    @Test fun layoutRoundingDoesNotRestartTheCamera() {
        val viewport = CaptureViewport()
        viewport.bound(1080, 2400)
        assertTrue(viewport.matches(1080, 2399))
        assertTrue(viewport.matches(540, 1201))
        assertFalse(viewport.matches(1080, 2380))
    }

    @Test fun changedAspectStaysBlockedUntilNewViewportIsBound() {
        val viewport = CaptureViewport()
        viewport.bound(1080, 2400)
        assertFalse(viewport.matches(1080, 1800))
        assertFalse(viewport.matches(1080, 1900))
        viewport.bound(1080, 1900)
        assertTrue(viewport.matches(1080, 1900))
        assertFalse(viewport.matches(1080, 2400))
    }

    @Test fun unboundOrZeroSizedPreviewCannotAcceptFramesOrPhotos() {
        val viewport = CaptureViewport()
        assertFalse(viewport.matches(1080, 2400))
        viewport.bound(1080, 2400)
        assertFalse(viewport.matches(0, 2400))
        assertFalse(viewport.matches(1080, 0))
        viewport.clear()
        assertFalse(viewport.matches(1080, 2400))
    }
}
