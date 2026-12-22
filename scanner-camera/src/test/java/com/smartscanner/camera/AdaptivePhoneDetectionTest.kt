package com.smartscanner.camera

import com.smartscanner.core.*
import org.junit.Assert.*
import org.junit.Test

class AdaptivePhoneDetectionTest {
    private val policy = AdaptivePhoneDetection()
    private val core = ScanCore(ScanConfiguration())
    private val empty = ScanObservation(emptyList())
    private val events = mutableListOf<ScanEvent>()
    private fun parse(text: String, confidence: Double = .99) =
        NumberParser.extract(listOf(ScanLine(text, confidence, Box(30.0, 20.0, 300.0, 42.0))),
            true, Box(0.0, 0.0, 793.0, 206.0))

    private fun frame(ms: Int, input: ScanObservation = empty, side: Int = 793, thermal: Int = 0,
                      scene: Double = .5, flat: Boolean = false, latency: Int = 70,
                      detailInput: ScanObservation = input): Boolean {
        val ticket = core.ticket(ms.toDouble())
        val luma = DoubleArray(128) { if (it == 0 && !flat) .1 else scene }
        val fingerprint = SceneFingerprint(luma)
        val detailed = policy.begin(ticket, fingerprint, side, thermal, AdaptivePhoneDetection.hasDetail(luma))
        val observation = policy.review(if (detailed) detailInput else input)
        val now = ticket.capturedMs + latency
        core.observeRisks(observation, ticket, now)
        val event = core.consume(observation, ticket, now, 80.0, fingerprint)
        policy.finish(ticket, observation, core)
        if (event != null) events.add(checkNotNull(core.deliver(event.id)))
        return detailed
    }

    @Test fun completeOnlyAt960KeepsThreeDistinctVotesInsideWindow() {
        val read = parse("13800138000", .90)
        val limits = (0..4).map { frame(it * 400, latency = 390, detailInput = read) }
        assertEquals(listOf(false, false, true, true, true), limits)
        assertEquals(3, events.single().hits)
        assertEquals(5L, events.single().ticket.frame)
        assertFalse(frame(2000, read))
        assertEquals(1, events.size)
    }

    @Test fun partialAt640AndSlowVirtualNumberAt960() {
        val partial = parse("138001380")
        val read = parse("13800138000转1234", .90)
        val limits = (0..3).map { frame(it * 500, partial, latency = 490, detailInput = read) }
        assertEquals(listOf(false, true, true, true), limits)
        assertEquals(ScanKind.virtual, events.single().candidates.single().kind)
        assertEquals(3, events.single().hits)
        assertFalse(frame(2000))
    }

    @Test fun weakPhoneIsNotAVoteAndReviewStillNeedsThreeFrames() {
        val weak = parse("13800138000", .72)
        val corrected = parse("13900003333转8765", .99)
        assertFalse(frame(0, weak))
        assertTrue(frame(150, corrected))
        assertTrue(frame(300, corrected))
        assertTrue(events.isEmpty())
        assertTrue(frame(450, corrected))
        assertEquals(3, events.single().hits)
        assertEquals("13900003333转8765", events.single().candidates.single().value)
    }

    @Test fun repeatedUncertainPhoneCannotPassByRepetition() {
        repeat(8) { frame(it * 160, parse("13800138000", .68)) }
        assertTrue(events.isEmpty())
    }

    @Test fun compressedShortExtensionCanRecoverOnDetailedFrames() {
        val weak = NumberParser.extract(listOf(ScanLine("13800138000转123", .88,
            Box(30.0,20.0,150.0,45.0))),true, Box(0.0,0.0,720.0,178.0))
        assertFalse(frame(0, weak))
        repeat(3) { assertTrue(frame((it+1)*150, parse("13800138000转1234", .94))) }
        assertEquals("13800138000转1234", events.single().candidates.single().value)
    }

    @Test fun validAt640NeverNeedsDetail() {
        repeat(3) { assertFalse(frame(it * 400, parse("13800138000", .90), latency = 390)) }
        assertEquals(3, events.single().hits)
    }

    @Test fun twoDetailedMissesThenCooldownFromLastAttempt() {
        assertFalse(frame(0))
        assertFalse(frame(100))
        assertTrue(frame(200))
        assertTrue(frame(400))
        assertFalse(frame(600))
        assertFalse(frame(799))
        assertFalse(frame(999))
        assertTrue(frame(1000))
    }

    @Test fun oneFailureDoesNotInterruptConfirmation() {
        val read = parse("13800138000", .90)
        assertFalse(frame(0, parse("138001380")))
        assertTrue(frame(100, read))
        assertTrue(frame(200))
        assertTrue(frame(300, read))
        assertTrue(frame(400, read))
        assertEquals(3, events.single().hits)
        assertFalse(frame(500))
    }

    @Test fun incompleteDigitsBoostNextFrameAndCompleteResets() {
        assertFalse(frame(0, parse("138001380")))
        assertTrue(frame(110, parse("13800138000")))
        assertEquals(1, events.single().hits)
        assertFalse(frame(210, parse("13800138000")))
        assertFalse(frame(750, parse("13800138000转12")))
        assertTrue(frame(860, parse("13800138000转1234")))
    }

    @Test fun blankThumbnailNeitherBoostsNorCarriesMisses() {
        repeat(10) { assertFalse(frame(it * 100, flat = true)) }
        assertFalse(frame(1000, parse("138001380")))
        assertTrue(frame(1100))
        assertFalse(frame(1200, flat = true))
        assertFalse(frame(1300))
        assertFalse(frame(1400))
        assertFalse(AdaptivePhoneDetection.hasDetail(DoubleArray(128) { .50 + it % 3 * .01 }))
    }

    @Test fun noBoostOnSmallCropsOrThermalPressure() {
        repeat(6) { assertFalse(frame(it * 100, side = 640)) }
        assertFalse(frame(600, parse("138001380")))
        assertTrue(frame(700, parse("13800138000", .90)))
        repeat(6) { assertFalse(frame(800 + it * 100, thermal = 2)) }
        assertFalse(frame(1400))
    }

    @Test fun changedTargetOrInterruptedSessionStartsAt640() {
        val partial = parse("138001380")
        assertFalse(frame(0, partial))
        assertTrue(frame(100, parse("13800138000", .90)))
        assertFalse(frame(210, partial, scene = .9))
        core.invalidate()
        assertFalse(frame(320, partial, scene = .9))
        assertFalse(frame(1450, partial, scene = .9))
        assertFalse(frame(1560, side = 850, scene = .9))
    }

    @Test fun differentBaseWithSimilarBackgroundEndsRun() {
        assertFalse(frame(0, parse("138001380")))
        assertTrue(frame(110, parse("13800138000", .90)))
        assertTrue(frame(220, parse("13900139000", .90)))
        assertFalse(frame(330))
        assertTrue(events.isEmpty())
    }

    @Test fun abortedFrameCannotCarryDetailToNextFrame() {
        assertFalse(frame(0, parse("138001380")))
        val ticket = core.ticket(100.0)
        assertTrue(policy.begin(ticket, SceneFingerprint(DoubleArray(128) { .5 }), 793, 0, true))
        assertFalse(frame(200))
        policy.finish(ticket, parse("138001380"), core)
        assertFalse(frame(300))
    }

    @Test fun recoveringFromPartialExtensionKeepsDetailAndHonorsConfiguredVotes() {
        core.reset(ScanConfiguration().apply { confirmations = mapOf(ScanKind.virtual to 4) })
        val full = parse("13800138000转1234", .90)
        assertFalse(frame(0, parse("13800138000转12")))
        repeat(4) { assertTrue(frame(100 + it * 100, full)) }
        assertEquals(4, events.single().hits)
        assertFalse(frame(500, full))
    }

    @Test fun repeatedTargetEndsSecondRunWithoutAnotherCallback() {
        val full = parse("13800138000")
        assertFalse(frame(0, full))
        assertFalse(frame(100))
        assertFalse(frame(200))
        assertTrue(frame(300, full))
        assertEquals(3.0, core.deliveryStateCode, 0.0)
        assertFalse(frame(400))
        assertEquals(1, events.size)
    }

    @Test fun blockedFieldsDoNotHoldDetailWithAnUnusableCandidate() {
        val full = parse("13800138000")
        val blocked = full.copy(fields = full.fields.map { it.copy(risks = setOf(FieldRisk.ambiguous)) })
        assertFalse(frame(0, parse("138001380")))
        assertTrue(frame(100, blocked))
        assertTrue(frame(200, blocked))
        assertFalse(frame(300, blocked))
        assertTrue(events.isEmpty())
    }

    @Test fun privacyNeverTriggersImmediateBoost() {
        assertFalse(frame(0, parse("138****8000")))
        assertFalse(frame(110, parse("13800138000")))
        assertFalse(frame(220))
    }
}
