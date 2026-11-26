package com.smartscanner.capture

import kotlin.math.abs

/** Main-thread snapshot of the ViewPort used by the currently bound use cases. */
internal class CaptureViewport {
    private var width = 0
    private var height = 0

    fun bound(
        width: Int,
        height: Int,
    ) {
        require(width > 0 && height > 0)
        this.width = width
        this.height = height
    }

    fun clear() {
        width = 0
        height = 0
    }

    fun matches(
        width: Int,
        height: Int,
    ): Boolean {
        if (this.width <= 0 || this.height <= 0 || width <= 0 || height <= 0) return false
        // Allow integer layout rounding, but not a changed preview composition.
        val difference = abs(this.width.toLong() * height - width.toLong() * this.height)
        return difference <= maxOf(this.width, this.height, width, height).toLong()
    }
}
