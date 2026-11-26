package com.smartscanner.capture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CaptureEpochTest {
    @Test fun oldFramesExpire() {
        val e = CaptureEpoch()
        val t = e.ticket()
        assertTrue(e.accepts(t))
        e.invalidate()
        assertFalse(e.accepts(t))
        assertTrue(e.accepts(e.ticket()))
        e.close()
        assertFalse(e.accepts(e.ticket()))
    }

    @Test fun stalePhotoIsReleased() {
        val e = CaptureEpoch()
        val t = e.ticket()
        var cancelled = 0
        val freed = mutableListOf<String>()
        val r = CaptureRequest<String>({ e.accepts(t) }, { freed.add(it) }, { fail("success") }, { fail("failure") }, { cancelled++ })
        e.invalidate()
        r.complete("old")
        r.cancel()
        assertEquals(1, cancelled)
        assertEquals(listOf("old"), freed)
    }

    @Test fun explicitCancelBeforeNativeCallback() {
        var cancelled = 0
        var freed = 0
        val r = CaptureRequest<String>({ true }, { freed++ }, { fail("success") }, { fail("failure") }, { cancelled++ })
        r.cancel()
        r.cancel()
        r.complete("late")
        r.complete(null)
        assertEquals(1, cancelled)
        assertEquals(1, freed)
    }

    @Test fun failureCannotTurnIntoSuccess() {
        var failed = 0
        var freed = 0
        val r = CaptureRequest<String>({ true }, { freed++ }, { fail("success") }, { failed++ }, { fail("cancel") })
        r.complete(null)
        r.complete("late")
        assertEquals(1, failed)
        assertEquals(1, freed)
    }

    @Test fun transferOnce() {
        val received = mutableListOf<String>()
        val freed = mutableListOf<String>()
        val r = CaptureRequest<String>({ true }, { freed.add(it) }, { received.add(it) }, { fail("failure") }, { fail("cancel") })
        r.complete("one")
        r.complete("two")
        r.cancel()
        assertEquals(listOf("one"), received)
        assertEquals(listOf("two"), freed)
    }

    @Test fun queuedFrameCannotConfirmUntilWorkerClearsPreviousRound() {
        val epoch = CaptureEpoch()
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val pool = mutableListOf("previous round")
        val results = mutableListOf<String>()
        try {
            worker.submit {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // This frame was queued before invalidation but reads its ticket only when run.
            val oldFrame =
                worker.submit {
                    val ticket = epoch.ticket()
                    if (epoch.canAnalyze(ticket)) results.addAll(pool)
                }
            epoch.invalidate()
            val current = epoch.ticket()
            worker.submit {
                pool.clear()
                epoch.cleaned(current)
            }
            val newFrame =
                worker.submit {
                    val ticket = epoch.ticket()
                    check(epoch.canAnalyze(ticket))
                    pool.add("new round")
                    results.addAll(pool)
                }
            resume.countDown()
            oldFrame.get(5, TimeUnit.SECONDS)
            newFrame.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("new round"), results)
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun olderCleanupCannotUnlockALaterInvalidation() {
        val epoch = CaptureEpoch()
        epoch.invalidate()
        val first = epoch.ticket()
        epoch.invalidate()
        val second = epoch.ticket()
        epoch.cleaned(first)
        assertFalse(epoch.canAnalyze(first))
        assertFalse(epoch.canAnalyze(second))
        epoch.cleaned(second)
        assertTrue(epoch.canAnalyze(second))
    }

    @Test fun cleanupCannotReopenClosedOrExpiredFrameTickets() {
        val epoch = CaptureEpoch()
        val old = epoch.ticket()
        assertTrue(epoch.canAnalyze(old))
        epoch.invalidate()
        val current = epoch.ticket()
        assertFalse(epoch.canAnalyze(current))
        epoch.cleaned(current)
        assertFalse(epoch.canAnalyze(old))
        assertTrue(epoch.canAnalyze(current))
        epoch.close()
        epoch.cleaned(epoch.ticket())
        assertFalse(epoch.canAnalyze(epoch.ticket()))
    }
}
