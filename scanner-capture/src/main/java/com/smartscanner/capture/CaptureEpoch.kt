package com.smartscanner.capture

/** One scope for in-flight frames, photos and page changes. */
class CaptureEpoch {
    private var version = 0L
    private var cleanedVersion = 0L
    private var closed = false

    @Synchronized fun ticket() = version

    @Synchronized fun accepts(ticket: Long) = !closed && ticket == version

    /** A new frame must not use the previous round's confirmation state. */
    @Synchronized internal fun canAnalyze(ticket: Long) = !closed && ticket == version && cleanedVersion == version

    @Synchronized internal fun cleaned(ticket: Long) {
        if (!closed && ticket == version) cleanedVersion = ticket
    }

    @Synchronized fun invalidate() {
        version++
    }

    @Synchronized fun close() {
        closed = true
        version++
    }
}

internal class CaptureRequest<T>(
    private val valid: () -> Boolean,
    private val release: (T) -> Unit,
    private val success: (T) -> Unit,
    private val failure: () -> Unit,
    private val cancelled: () -> Unit,
) {
    private var settled = false

    @Synchronized fun cancel() {
        if (!settled) {
            settled = true
            cancelled()
        }
    }

    @Synchronized fun complete(value: T?) {
        if (settled) {
            value?.let(release)
            return
        }
        if (!valid()) {
            value?.let(release)
            cancel()
            return
        }
        settled = true
        if (value == null) failure() else success(value)
    }
}
