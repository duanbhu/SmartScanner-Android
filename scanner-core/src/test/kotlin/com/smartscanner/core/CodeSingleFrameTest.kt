package com.smartscanner.core

import org.junit.Assert.*
import org.junit.Test

class CodeSingleFrameTest {
    private fun candidate(kind: ScanKind, value: String = "SS123456789") =
        ScanObservation(listOf(ScanCandidate(kind, value, 1.0, false)))

    @Test fun barcodeAndQRDeliverOnOneFrameAndSuppressDuplicateTarget() {
        for (kind in listOf(ScanKind.barcode, ScanKind.qrcode)) {
            val core = ScanCore(ScanConfiguration().apply { kinds = setOf(kind) })
            val event = core.consume(candidate(kind), core.ticket(0.0), 20.0)
            assertNotNull(event)
            assertEquals(1, event!!.hits)
            assertNotNull(core.deliver(event.id))
            assertNull(core.consume(candidate(kind), core.ticket(200.0), 220.0))
            assertEquals(3.0, core.deliveryStateCode, 0.0)
            assertNotNull(core.consume(candidate(kind, "OTHER"), core.ticket(400.0), 420.0))
        }
    }
    @Test fun callerCanStillRequireMoreCodeFrames() {
        val core = ScanCore(ScanConfiguration().apply {
            kinds = setOf(ScanKind.barcode)
            confirmations = mapOf(ScanKind.barcode to 2)
        })
        assertNull(core.consume(candidate(ScanKind.barcode), core.ticket(0.0), 20.0))
        assertNotNull(core.consume(candidate(ScanKind.barcode), core.ticket(200.0), 220.0))
    }
    @Test fun OCRKeepsItsExistingMinimumAndSecretSheetRequiresBothResults() {
        val core = ScanCore(ScanConfiguration().apply {
            kinds = setOf(ScanKind.privacy, ScanKind.barcode); requiresOrderNumber = true
        })
        val observation = ScanObservation(listOf(
            ScanCandidate(ScanKind.privacy, "138****8000", .9, false, Box(20.0, 20.0, 120.0, 20.0)),
            ScanCandidate(ScanKind.barcode, "SS123456789", 1.0, false, Box(10.0, 80.0, 180.0, 50.0)),
        ))
        assertNull(core.consume(candidate(ScanKind.barcode), core.ticket(0.0), 20.0))
        assertNull(core.consume(observation, core.ticket(200.0), 220.0))
        assertNull(core.consume(observation, core.ticket(400.0), 420.0))
        assertNotNull(core.consume(observation, core.ticket(600.0), 620.0))
        for (kind in listOf(ScanKind.phone, ScanKind.virtual, ScanKind.privacy)) {
            try {
                ScanConfiguration().apply { kinds = setOf(kind); confirmations = mapOf(kind to 1) }.validate()
                fail("OCR must not accept one-frame voting for $kind")
            } catch (_: IllegalArgumentException) { }
        }
    }
}
