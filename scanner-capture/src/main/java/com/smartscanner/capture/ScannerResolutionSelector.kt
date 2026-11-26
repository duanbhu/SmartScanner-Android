package com.smartscanner.capture

import android.util.Size
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy

fun scannerResolutionSelector(
    policy: ScannerResolutionPolicy,
    targetPixels: Long,
): ResolutionSelector =
    ResolutionSelector
        .Builder()
        .setAspectRatioStrategy(AspectRatioStrategy(policy.preferredAspectRatio, AspectRatioStrategy.FALLBACK_RULE_AUTO))
        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
        .setResolutionFilter { supported, _ ->
            policy
                .order(supported.map { ScannerStreamSize(it.width, it.height) }, targetPixels)
                .map { Size(it.width, it.height) }
        }.build()

/** Prefer bounded stills without removing device fallback sizes needed for camera binding. */
internal fun photoResolutionSelector(
    policy: ScannerResolutionPolicy,
    limit: PhotoSizeLimit,
): ResolutionSelector =
    ResolutionSelector
        .Builder()
        .setAspectRatioStrategy(AspectRatioStrategy(policy.preferredAspectRatio, AspectRatioStrategy.FALLBACK_RULE_AUTO))
        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
        .setResolutionFilter { supported, _ ->
            limit
                .order(supported.map { ScannerStreamSize(it.width, it.height) })
                .map { Size(it.width, it.height) }
        }.build()
