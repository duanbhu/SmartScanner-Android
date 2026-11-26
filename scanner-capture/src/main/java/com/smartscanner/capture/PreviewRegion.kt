package com.smartscanner.capture

import kotlin.math.max

/** FILL_CENTER: map the visible view rectangle into the uncropped upright analysis frame. */
fun mapPreviewRegion(
    region: CaptureRegion?,
    viewWidth: Int,
    viewHeight: Int,
    width: Int,
    height: Int,
): CaptureRegion? {
    if (region == null || viewWidth <= 0 || viewHeight <= 0) return region
    val scale = max(viewWidth.toFloat() / width, viewHeight.toFloat() / height)
    val offsetX = (width - viewWidth / scale) / 2f
    val offsetY = (height - viewHeight / scale) / 2f
    return CaptureRegion(
        ((region.left * viewWidth / scale + offsetX) / width).coerceIn(0f, 1f),
        ((region.top * viewHeight / scale + offsetY) / height).coerceIn(0f, 1f),
        ((region.right * viewWidth / scale + offsetX) / width).coerceIn(0f, 1f),
        ((region.bottom * viewHeight / scale + offsetY) / height).coerceIn(0f, 1f),
    )
}
