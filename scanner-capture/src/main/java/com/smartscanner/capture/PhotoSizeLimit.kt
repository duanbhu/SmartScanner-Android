package com.smartscanner.capture

/** Hard bitmap allocation limit and preferred CameraX still size. */
data class PhotoSizeLimit(
    val maxLongEdge: Int = 2048,
    val maxPixels: Long = 2048L * 1536,
) {
    init {
        require(maxLongEdge > 0 && maxPixels > 0)
    }

    fun accepts(
        width: Int,
        height: Int,
    ): Boolean = width > 0 && height > 0 && maxOf(width, height) <= maxLongEdge && width.toLong() * height <= maxPixels

    /** Prefer bounded stills; retain every device candidate for CameraX use-case negotiation. */
    internal fun order(sizes: List<ScannerStreamSize>): List<ScannerStreamSize> =
        sizes.sortedWith(
            compareBy<ScannerStreamSize>(
                { if (accepts(it.width, it.height)) 0 else 1 },
                { if (accepts(it.width, it.height)) -it.pixels else it.pixels },
            ),
        )

    /** JPEG decoders sample in powers of two; account for rounding up on odd dimensions. */
    fun sampleSize(
        width: Int,
        height: Int,
    ): Int {
        require(width > 0 && height > 0)
        var sample = 1
        while (!accepts(((width.toLong() + sample - 1) / sample).toInt(), ((height.toLong() + sample - 1) / sample).toInt())) {
            check(sample <= Int.MAX_VALUE / 2) { "Unsupported JPEG dimensions" }
            sample *= 2
        }
        return sample
    }
}
