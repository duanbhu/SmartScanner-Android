package com.smartscanner.core

import org.junit.Assert.*
import org.junit.Test

class OrderPairingTest {
    private val numberBox = Box(40.0, 20.0, 160.0, 28.0)
    private val codeBox = Box(-10.0, -200.0, 240.0, 48.0)
    private val number = ScanCandidate(ScanKind.phone, "13800138000", .84, false, numberBox)
    private fun code(value: String, format: String = "CODE_128") =
        ScanCandidate(ScanKind.barcode, value, 1.0, false, codeBox, format)

    @Test fun mixedUniqueSpatialMatchWithUnrelatedCodes() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration().apply {
            minimumConfirmations = 2
            barcodeFormats = setOf("CODE_128")
        })
        val contact = number.copy(kind = ScanKind.privacy, value = "138****1234", confidence = 1.0)
        val near = code("0a_1")
        val far = code("B").copy(box = codeBox.copy(x = 500.0))
        val ignored = code("C", "EAN_13")
        val o = ScanObservation(listOf(far, contact, near, ignored, near))
        assertNull(core.consume(o, core.ticket(0.0), 20.0))
        val trace = core.pairDiagnostics(o)
        assertEquals("uniqueSpatialMatch", trace["pairing"])
        assertEquals(1, trace["matchingOrders"])
        val rows = trace["candidates"] as List<*>
        assertEquals("format", (rows[3] as Map<*, *>)["filter"])
        assertEquals(1, (rows[2] as Map<*, *>)["votes"])
        assertEquals(listOf(contact.value), (rows[2] as Map<*, *>)["matches"])
        assertFalse(core.performanceMetrics.toString().contains(contact.value))
        val event = requireNotNull(core.consume(ScanObservation(listOf(near, far, contact)), core.ticket(200.0), 220.0))
        assertEquals(listOf(contact.value, near.value), event.candidates.map { it.value })
        val unknown = ScanObservation(listOf(near, contact, code("B").copy(box = Box())))
        assertNull(core.consume(unknown, core.ticket(400.0), 420.0))
        assertNull(core.deliver(event.id))
        assertEquals("unknownPosition", core.pairDiagnostics(unknown)["pairing"])
        assertNull(core.consume(o, core.ticket(600.0), 620.0))
    }

    @Test fun independentOrderVotesRequireCurrentPair() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration().apply {
            confirmations = mapOf(ScanKind.barcode to 3)
        })
        val a = code("A")
        val b = code("B").copy(box = codeBox.copy(x = 700.0))
        val contact = number.copy(confidence = .99, direct = true)
        fun frame(time: Double, vararg items: ScanCandidate) =
            core.consume(ScanObservation(items.toList()), core.ticket(time), time + 10)
        assertNull(frame(0.0, a, b, a))
        assertNull(frame(200.0, b, a))
        assertEquals(1, frame(400.0, contact, a, b)?.hits)
        core.invalidate(true)
        assertNull(frame(600.0, a, a, contact))
        assertNull(frame(800.0, a, contact))
        assertNotNull(frame(1000.0, a, contact))
    }

    @Test fun interleavedVotesRequireTheSameOrderInTheLastFrame() {
        val contact = number.copy(kind = ScanKind.privacy, value = "138****8000", confidence = 1.0)
        for (value in listOf("A", "B")) {
            val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration().apply {
                confirmations = mapOf(ScanKind.barcode to 2)
            })
            val sequence = listOf(listOf(code("A")), listOf(contact), listOf(contact), listOf(contact, code(value)))
            sequence.forEachIndexed { i, items ->
                val ms = i * 200.0
                val event = core.consume(ScanObservation(items), core.ticket(ms), ms + 20)
                assertEquals(i == 3 && value == "A", event != null)
            }
        }
    }

    @Test fun contactFirstVotesExpireOrResetBeforePairing() {
        for (mode in listOf("stable", "scene", "timeout", "move", "reset")) {
            val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration())
            fun frame(time: Double, hasCode: Boolean): ScanEvent? {
                val box = if (hasCode && mode == "move") numberBox.copy(x = 130.0) else numberBox
                val o = NumberParser.extract(listOf(ScanLine("138****8000", .96, box)))
                val input = o.copy(candidates = if (hasCode) o.candidates + code("A") else o.candidates,
                    sceneChanged = hasCode && mode == "scene")
                return core.consume(input, core.ticket(time), time + 20)
            }
            assertNull(frame(0.0, false))
            assertNull(frame(200.0, false))
            if (mode == "reset") core.invalidate(true)
            assertEquals(mode, mode == "stable", frame(if (mode == "timeout") 1600.0 else 400.0, true) != null)
        }
    }

    @Test fun identicalPayloadVotesOnceRegardlessOfSymbology() {
        val a = code("00a-7")
        val qr = a.copy(kind = ScanKind.qrcode, box = numberBox, barcodeFormat = "QR_CODE")
        for (orderOnly in listOf(true, false)) {
            val config = ScanConfiguration().apply {
                kinds = if (orderOnly) setOf(ScanKind.barcode) else setOf(ScanKind.barcode, ScanKind.qrcode)
                requiresOrderNumber = orderOnly
                if (orderOnly) orderNumberPattern = ".+" // 本用例验证原始短码的精确去重
            }
            val core = ScanCore(config)
            val codes = if (orderOnly) listOf(a, a, a) else listOf(qr, qr, a)
            val event = requireNotNull(core.consume(ScanObservation(codes), core.ticket(0.0), 10.0))
            assertEquals(listOf("00a-7"), core.deliver(event.id)?.candidates?.map { it.value })
            assertEquals(1, event.hits)
            assertEquals(ScanKind.barcode, event.candidates.single().kind)
            assertNull(core.consume(ScanObservation(codes.reversed()), core.ticket(200.0), 210.0))
            for (other in listOf("00A-7","a-7","00a7","00a-7 ")) {
                assertNull(ScanCore.recognizeStill(ScanObservation(listOf(a,a,code(other))), config))
            }
        }
        val core = ScanCore(ScanConfiguration().apply {
            kinds = setOf(ScanKind.barcode)
            requiresOrderNumber = true
            orderNumberPattern = ".+"
            confirmations = mapOf(ScanKind.barcode to 2)
        })
        val repeats = ScanObservation(listOf(a,a,a))
        assertNull(core.consume(repeats, core.ticket(0.0), 10.0))
        assertEquals(2, core.consume(repeats, core.ticket(200.0), 210.0)?.hits)
    }

    @Test fun repeatedOrderUsesAnyValidPositionAndPreservesContactVotes() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration(OcrEngine.PPOCR, BarcodeEngine.MLKIT))
        val good = code("A").copy(confidence = .95)
        val far = code("A", "CODE_39").copy(box = codeBox.copy(x = 600.0))
        val contact = ScanCandidate(ScanKind.privacy, "138****8000", 1.0, false, numberBox)
        fun frame(time: Double, vararg candidates: ScanCandidate) =
            core.consume(ScanObservation(candidates.toList()), core.ticket(time), time + 10)
        assertNull(frame(0.0, far, good))
        assertNull(frame(200.0, good, contact))
        assertNull(frame(400.0, far, contact, good))
        val result = requireNotNull(frame(600.0, good, far, contact))
        assertEquals(listOf(contact.value,"A"), result.candidates.map { it.value })
        assertEquals(codeBox, result.candidates.last().box)
        assertNull(frame(800.0, good, far, code("B"), contact))
        assertNull(core.deliver(result.id))
        assertEquals(0, core.candidateCount)
        assertNull(frame(1000.0, far, far, contact))
        assertEquals("multipleTargets", core.processingLimited)
        assertNull(frame(1200.0, good, far, contact))
    }

    @Test fun missingBarcodeCanVoteButNeverDeliverAlone() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration(OcrEngine.PPOCR, BarcodeEngine.MLKIT))
        val a = code("A")
        val b = code("B")
        fun frame(ms: Int, codes: List<ScanCandidate>, raw: String = "138****8000",
                  offset: Double = 0.0, changed: Boolean = false): ScanEvent? {
            val o = NumberParser.extract(listOf(ScanLine(raw, .96, numberBox.copy(x = numberBox.x + offset))))
            val ticket = core.ticket(ms.toDouble())
            val input = o.copy(candidates = o.candidates + codes, sceneChanged = changed)
            core.observeRisks(input, ticket, ms + 420.0)
            return core.consume(input, ticket, ms + 429.0)
        }
        assertNull(frame(0, listOf(a)))
        assertNull(frame(400, emptyList()))
        assertEquals(13.0, core.performanceMetrics["decisionReasonCode"])
        val event = requireNotNull(frame(800, listOf(a)))
        assertEquals(listOf("138****8000","A"), core.deliver(event.id)?.candidates?.map { it.value })
        for (reason in listOf("order","multiple","move","scene","number","timeout","reset","lowEvidence")) {
            core.invalidate(true, true)
            assertNull(frame(0, listOf(a)))
            assertNull(frame(400, emptyList(), if (reason == "lowEvidence") "138****800" else "138****8000"))
            when (reason) {
                "order" -> assertNull(frame(800, listOf(b)))
                "multiple" -> assertNull(frame(800, listOf(a,b)))
                "move" -> assertNull(frame(800, emptyList(), offset = 160.0))
                "scene" -> assertNull(frame(800, emptyList(), changed = true))
                "number" -> assertNull(frame(800, emptyList(), "138****8111"))
                "reset" -> core.invalidate(true, true)
            }
            assertNull(reason, frame(if (reason == "timeout") 1300 else 1200, listOf(a)))
        }
        core.invalidate(true, true)
        assertNull(frame(0, listOf(a)))
        assertNull(frame(400, emptyList()))
        assertNull(frame(800, emptyList()))
        assertEquals(0, core.pendingCount)
    }

    @Test fun customOrdersAlwaysRequestMultipleCodes() {
        val config = ScanConfiguration().apply {
            kinds = setOf(ScanKind.phone, ScanKind.barcode)
            requiresOrderNumber = true
            detectMultipleCodes = false
        }
        config.validate()
        assertTrue(config.snapshot().detectMultipleCodes)
        assertFalse(ScanScenario.CODE.configuration().detectMultipleCodes)
    }

    @Test fun conflictingPositionRevokesPendingAndVotes() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration().apply { minimumConfirmations = 2 })
        var time = 0.0
        fun frame(box: Box): ScanEvent? {
            time += 200
            val observation = ScanObservation(listOf(number, code("SS001").copy(box = box)))
            return core.consume(observation, core.ticket(time), time + 20)
        }
        assertNull(frame(codeBox))
        val pending = checkNotNull(frame(codeBox))
        for (box in listOf(codeBox.copy(x = 290.0), codeBox.copy(y = -800.0), Box())) {
            assertNull(frame(box))
            assertEquals("multipleTargets", core.processingLimited)
            assertEquals(0, core.candidateCount)
        }
        assertNull(core.deliver(pending.id))
        assertNull(frame(codeBox))
        assertNotNull(frame(codeBox))
    }

    @Test fun singleImageConfirmsOneCompleteContactAndChecksOrder() {
        val config = ScanScenario.CONTACT.configuration()
        val masked = NumberParser.extract(listOf(ScanLine("138****8000", .9, numberBox)))
        val event = checkNotNull(ScanCore.recognizeStill(masked, config))
        assertEquals(ScanKind.privacy, event.candidates.single().kind)
        assertEquals(1, event.hits)
        assertEquals("singleImage", event.method)
        val live = ScanCore(config)
        assertNull(live.consume(masked, live.ticket(0.0), 10.0))
        val weak = NumberParser.extract(listOf(ScanLine("13800138000", .2, numberBox)))
        assertNull(ScanCore.recognizeStill(weak, config))
        val mixed = ScanScenario.ORDER_AND_CONTACT.configuration()
        assertNull(ScanCore.recognizeStill(masked, mixed))
        val pair = masked.copy(candidates = masked.candidates + code("SS001"))
        assertEquals(2, ScanCore.recognizeStill(pair, mixed)?.candidates?.size)
        assertNull(ScanCore.recognizeStill(pair.copy(candidates = pair.candidates + code("SS002")), mixed))
    }

    @Test fun directReplacementUsesOnlyVotesForCurrentOrder() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT.configuration().apply {
            minimumConfirmations = 2
            orderNumberPattern = "SS[0-9]{3}"
            barcodeFormats = setOf("CODE_128")
        })
        var time = 0.0
        fun frame(vararg candidates: ScanCandidate): ScanEvent? {
            time += 200
            return core.consume(ScanObservation(candidates.toList()), core.ticket(time), time + 20)
        }

        assertNull(frame(number, code("SS001")))
        assertNull(frame(number, code("SS002")))
        assertNull(frame(number))
        val second = checkNotNull(frame(number, code("SS002"), code("123", "EAN_13")))
        assertEquals(listOf(number.value, "SS002"), core.deliver(second.id)?.candidates?.map { it.value })
        assertNull(frame(number, code("SS002")))
        assertNull(frame(number, code("SS003")))
        assertNotNull(frame(number, code("SS003")))
    }

    @Test fun ambiguityCancelsPendingResultAndOldVotes() {
        val core = ScanCore(ScanScenario.ORDER_AND_CONTACT_WITH_OPTIONAL_VIRTUAL.configuration(allowVirtual = true).apply {
            minimumConfirmations = 2
        })
        val virtual = ScanCandidate(ScanKind.virtual, "13800138000转1234", .90, false, numberBox)
        val a = code("SS001")
        val b = code("SS002")
        fun frame(time: Double, vararg candidates: ScanCandidate) =
            core.consume(ScanObservation(candidates.toList()), core.ticket(time), time+20)

        assertNull(frame(0.0, a, virtual))
        val prepared = checkNotNull(frame(200.0, a, virtual))
        assertNull(frame(400.0, a, b, virtual))
        assertNull(core.deliver(prepared.id))
        assertNull(frame(600.0, a, virtual))
        assertEquals(setOf(ScanKind.barcode, ScanKind.virtual), frame(800.0, a, virtual)?.candidates?.map { it.kind }?.toSet())
    }
}
