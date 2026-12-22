package com.smartscanner.core

import org.junit.Assert.*
import org.junit.Test

class PhoneAndOrderTest {
    private val main = "15500001111转123"
    private val backup = "18600002222转4567"
    private val mobile = "13900003333"

    @Test fun defaultsFollowKindsButExplicitOverridesSurviveSnapshots() {
        val order = ScanScenario.ORDER_NUMBER.configuration()
        assertEquals(80.0, order.recognitionIntervalMs, 0.0)
        val copy = order.snapshot()
        copy.kinds = ScanScenario.ORDER_AND_CONTACT.kinds
        assertEquals(200.0, copy.recognitionIntervalMs, 0.0)
        assertNull(copy.orderNumberPattern)
        assertEquals(200.0, ScanScenario.CODE.configuration().recognitionIntervalMs, 0.0)
        for (engine in OcrEngine.entries) {
            val config = ScanScenario.PHONE_OR_VIRTUAL.configuration(engine)
            assertEquals(80.0, config.recognitionIntervalMs, 0.0)
            assertEquals(3, config.hits(ScanKind.virtual))
            config.recognitionIntervalMs = 140.0
            assertEquals(140.0, config.snapshot().recognitionIntervalMs, 0.0)
        }
    }

    @Test fun extensionCanOnlyTakeAStandaloneFourthDigit() {
        val first = ScanLine(main, .99, Box(20.0, 50.0, 240.0, 20.0))
        fun read(tail: String) = NumberParser.extract(listOf(first,
            ScanLine(tail, .99, Box(20.0, 75.0, tail.length * 12.0, 20.0))),
            true, Box(0.0, 0.0, 360.0, 180.0)).candidates.filter { it.kind == ScanKind.virtual }.map { it.value }
        for (note in listOf("若无法接通，请将订单号短信发至“1", "短信发至1", "备注：1"))
            assertEquals(listOf(main), read(note))
        assertEquals(listOf(main+"1"), read(" 1 "))
        assertEquals(listOf(main+"0"), read("0"))
    }

    @Test fun filterShortCodesBeforeAmbiguityCheck() {
        val config = ScanScenario.ORDER_NUMBER.configuration()
        fun scan(vararg values: String): String? {
            val core = ScanCore(config)
            val o = ScanObservation(values.map { ScanCandidate(ScanKind.barcode, it, 1.0, false) })
            return core.consume(o, core.ticket(0.0), 10.0)?.candidates?.single()?.value
        }
        assertNull(scan("12345"))
        assertEquals("ABC123", scan("12345", "ABC123", "ABC123"))
        assertNull(scan("ABC123", "ABC456"))
        config.orderNumberPattern = "SS[0-9]{3}"
        assertEquals("SS123", scan("SS123", "ABC123"))
    }

    private fun observation(vararg rows: String, spacing: Int = 30, score: Double = .99) =
        NumberParser.extract(rows.mapIndexed { i, text ->
            ScanLine(text, score, Box(20.0, 40.0+i*spacing, 260.0, 28.0))
        }, true, Box(0.0, 0.0, 300.0, 180.0))

    private fun results(vararg inputs: ScanObservation, mlkit: Boolean = false): List<String> {
        val config = ScanConfiguration()
        if (mlkit) { config.minimumCandidateConfidence = 0.0; config.highConfidenceThreshold = 1.0 }
        val core = ScanCore(config)
        return inputs.mapIndexedNotNull { index, o ->
            val t = index * 80.0
            val ticket = core.ticket(t)
            core.observeRisks(o, ticket, t+20)
            core.consume(o, ticket, t+40)?.let { core.deliver(it.id) }?.candidates?.single()?.value
        }
    }

    @Test fun preferUnlabelledMainAndDemoteBackup() {
        for (o in listOf(observation(main, backup), observation(mobile, main),
            observation("备用号码：" + backup, main), observation("虚抆号码：" + main, backup))) {
            assertTrue(results(o, o).isEmpty())
            assertEquals(listOf(main), results(o, o, o))
        }
        val o = observation(main, backup, score = 0.0)
        assertEquals(listOf(main), results(o, o, o, mlkit = true))
    }

    @Test fun incompleteMainBlocksBackupAndPrivacyCannotDial() {
        for (top in listOf("1550000111转123", "15500001111转12", "1550000111")) {
            val o = observation(top, "备用号码：" + backup)
            assertTrue(results(o, o, o, o).isEmpty())
        }
        val masked = observation("138****1234", main)
        assertEquals(listOf(main), results(masked, masked, masked))
        assertTrue(results(observation(main, backup, spacing = 80)).isEmpty())
        assertEquals(listOf(mobile), results(observation(mobile)))
    }

    @Test fun conflictAfterBlurRequiresThreeNewVotes() {
        val blurry = observation(mobile).apply { layoutMetrics = mapOf("numberNeedsConfirmation" to 1.0) }
        val conflict = observation("13900003338")
        val clear = observation(mobile)
        assertTrue(results(blurry, conflict, clear, clear).isEmpty())
        assertEquals(listOf(mobile), results(blurry, conflict, clear, clear, clear))
    }

    @Test fun rereadCannotReplaceDigitsOrMoveTheExtension() {
        fun row(s: String) = requireNotNull(PhoneRow.parse(s))
        assertTrue(row("1550001111,123").accepts(row(main)))
        assertTrue(row("1550001111转1234").accepts(row(main+"4")))
        assertTrue(row("1390000333").accepts(row(mobile)))
        assertFalse(row("1550001111转124").accepts(row(main)))
        assertFalse(row("1550001111转123").accepts(row("15500001111")))
        assertTrue(row("155000111 123").accepts(row(main)))
        assertTrue(row("1550001111123").accepts(row(main)))
        assertFalse(row("1550001111124").accepts(row(main)))
        assertNull(PhoneRow.parse("138****1234"))
    }
}
