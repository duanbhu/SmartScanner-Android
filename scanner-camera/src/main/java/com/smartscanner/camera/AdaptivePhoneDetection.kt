package com.smartscanner.camera

import com.smartscanner.core.*

/** Serial admitted frames only. A detailed pass replaces one regular pass, never an extra vote. */
internal class AdaptivePhoneDetection {
    private var lastTicket: ScanTicket? = null
    private var awaitingResult = false
    private var previousScene: SceneFingerprint? = null
    private var previousLongSide = 0
    private var lastDetailMs = Double.NEGATIVE_INFINITY
    private var detailed = false
    private var misses = 0
    private var reviewing = false
    private var confirmingBase: String? = null

    private fun regular() {
        detailed = false
        reviewing = false
        misses = 0
        confirmingBase = null
    }

    fun begin(ticket: ScanTicket, scene: SceneFingerprint, longSide: Int, thermal: Int, hasDetail: Boolean): Boolean {
        val previous = lastTicket
        if (awaitingResult || previous == null || previous.session != ticket.session ||
            previous.generation != ticket.generation || previous.frame + 1 != ticket.frame ||
            ticket.capturedMs - previous.capturedMs !in 0.0..1000.0 ||
            longSide != previousLongSide || scene.differsFrom(previousScene)) {
            regular()
            lastDetailMs = Double.NEGATIVE_INFINITY
        }
        lastTicket = ticket
        previousScene = scene
        previousLongSide = longSide
        awaitingResult = thermal <= 1 && longSide > 640 && hasDetail
        if (!awaitingResult) {
            regular()
            return false
        }
        // Cool down between attempts, never between votes within the same attempt.
        if (!detailed && misses >= 2 && ticket.capturedMs - lastDetailMs >= 600.0) {
            detailed = true
            misses = 0
        }
        if (detailed) lastDetailMs = ticket.capturedMs
        return detailed
    }

    // 低分读数可能来自掩码行或缺位主号。仅对独立候选复核，不替多目标场景选号码。
    fun review(input: ScanObservation): ScanObservation {
        val candidate = input.candidates.singleOrNull { it.kind == ScanKind.phone || it.kind == ScanKind.virtual }
        val weak = candidate != null && candidate.confidence < .80
        val shortExtension = candidate != null && candidate.kind == ScanKind.virtual &&
            candidate.value.substringAfter('转', "").length == 3 && candidate.confidence < .90 &&
            candidate.box.height > 0 && candidate.box.width < 4 * candidate.box.height
        if (weak || (!detailed && awaitingResult && shortExtension)) {
            // 同一张模糊图重复三次也不能证明号码正确。沿用下一帧的高清检测和冷却预算。
            return ScanObservation(emptyList(), sceneChanged = input.sceneChanged, imageBounds = input.imageBounds).also {
                it.layoutMetrics = input.layoutMetrics + ("phoneReviewRequested" to 1.0)
            }
        }
        if (reviewing && detailed) {
            input.layoutMetrics = input.layoutMetrics + ("numberNeedsConfirmation" to 1.0)
        }
        return input
    }

    /** Called after consume so pending callbacks and suppressed duplicates both end a run. */
    fun finish(ticket: ScanTicket, observation: ScanObservation, core: ScanCore) {
        if (!awaitingResult || lastTicket != ticket) return
        awaitingResult = false
        if (core.deliveryStateCode >= 2.0 || observation.sceneChanged) {
            regular()
            return
        }
        val candidate = observation.candidates.firstOrNull {
            (it.kind == ScanKind.phone || it.kind == ScanKind.virtual) &&
                it.confidence.isFinite() && it.confidence >= core.configuration.minimumCandidateConfidence
        }
        if (detailed) {
            // A clean vote can still be recovering from a previous incomplete extension.
            // Blocked fields and unrelated text must not hold 960 indefinitely.
            val recovering = core.processingLimited == "fieldIncomplete" && core.candidateCount > 0 &&
                observation.fields.any { it.risks.isEmpty() && candidate in it.candidates }
            if (candidate == null || (core.deliveryStateCode != 1.0 && !recovering)) {
                if (++misses >= 2) regular()
                return
            }
            val base = candidate.value.take(11)
            if (confirmingBase != null && confirmingBase != base) {
                regular()
                return
            }
            confirmingBase = base
            misses = 0
            return
        }
        reviewing = observation.layoutMetrics["phoneReviewRequested"] == 1.0
        misses = when {
            reviewing -> 2
            candidate != null -> 0
            observation.fields.any { !it.privacyOnly && FieldRisk.privacy !in it.risks &&
                (FieldRisk.incompleteExtension in it.risks || it.baseHint.length in 7..10 && it.baseHint.startsWith("1")) } -> 2
            else -> (misses + 1).coerceAtMost(2)
        }
    }

    companion object {
        // Reuse the scene thumbnail. No second bitmap read or checks on the edges of the number.
        fun hasDetail(luma: DoubleArray): Boolean {
            var low = 1.0
            var high = 0.0
            for (value in luma) {
                low = minOf(low, value)
                high = maxOf(high, value)
                if (high - low >= .10) return true
            }
            return false
        }
    }
}
