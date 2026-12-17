package com.smartscanner.capture

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicLong

/** One bind attempt. Only timings and fixed stage names; never frames or recognition data. */
internal class CaptureStartupTrace(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val emit: (String) -> Unit = { Log.i("ScannerStartup", it) },
) {
    private val session = sessions.incrementAndGet()
    private val started = clock()
    private val stages = mutableSetOf<String>()

    @Synchronized
    fun mark(stage: String) {
        if (stages.add(stage)) emit("session=$session stage=$stage elapsedMs=${clock() - started}")
    }

    private companion object {
        val sessions = AtomicLong()
    }
}
