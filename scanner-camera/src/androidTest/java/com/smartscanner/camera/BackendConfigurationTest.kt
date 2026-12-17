package com.smartscanner.camera

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.smartscanner.core.*
import org.junit.Assert.*
import org.junit.Test

internal fun ScanSession.configureForTest(configuration: ScanConfiguration,
                                         engine: OcrEngine = OcrEngine.PPOCR,
                                         barcodeEngine: BarcodeEngine = BarcodeEngine.ZXING_CPP) {
    configure(configuration.snapshot().apply {
        ocrEngine = engine.takeIf { kinds.any { !it.isCode } }
        this.barcodeEngine = barcodeEngine.takeIf { kinds.any { it.isCode } }
    })
}

class BackendConfigurationTest {
    @Test fun codeOnlyChecksOnlyItsExplicitEngine() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val context = ApplicationProvider.getApplicationContext<Context>()
            ScanSession(context).use { session ->
                session.configure(ScanScenario.CODE.configuration(barcode = BarcodeEngine.ZXING_CPP))
                assertNull(session.ocrEngine)
                assertEquals(BarcodeEngine.ZXING_CPP, session.barcodeEngine)
                assertNull(session.lastError)
            }
        }
    }

    @Test fun mixedConfigurationRequiresBothEngines() {
        val config = ScanScenario.ORDER_AND_CONTACT.configuration(ocr = OcrEngine.PPOCR)
        assertThrows(IllegalArgumentException::class.java) { config.validateEngines() }
        config.barcodeEngine = BarcodeEngine.ZXING_CPP
        config.validateEngines()
    }
}
