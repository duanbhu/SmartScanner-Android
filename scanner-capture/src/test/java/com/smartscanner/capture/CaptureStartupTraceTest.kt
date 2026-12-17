package com.smartscanner.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStartupTraceTest {
    @Test fun repeatedFramesDoNotRepeatStartupEvents() {
        var now = 500L
        val output = mutableListOf<String>()
        val trace = CaptureStartupTrace(clock = { now }, emit = output::add)
        trace.mark("bind_requested")
        now += 120
        repeat(20) { trace.mark("preview_streaming") }
        now += 80
        trace.mark("first_frame_processed")
        assertEquals(3, output.size)
        assertTrue(output[0].endsWith("stage=bind_requested elapsedMs=0"))
        assertTrue(output[1].endsWith("stage=preview_streaming elapsedMs=120"))
        assertTrue(output[2].endsWith("stage=first_frame_processed elapsedMs=200"))
    }
}
