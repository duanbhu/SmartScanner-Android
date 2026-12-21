package com.smartscanner.camera

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.paddle.ocr.PPOCRRecognitionBackend
import com.smartscanner.core.*
import java.io.File
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneReplayTest {
    @Test fun replayPrivateReceipts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.filesDir, "phone-replay")
        val manifest = File(root, "manifest.json")
        assumeTrue("Private corpus not provided", manifest.isFile)
        val config = ScanScenario.PHONE_OR_VIRTUAL.configuration(OcrEngine.PPOCR).apply {
            phoneLineBreaks = true
            extensionLineBreaks = true
        }
        val inputs = JSONArray(manifest.readText())
        assertTrue(inputs.length() > 0)
        val reports = mutableListOf<String>()
        PPOCRRecognitionBackend(context).use { backend ->
            for (i in 0 until inputs.length()) {
                val row = inputs.getJSONObject(i)
                val image = requireNotNull(BitmapFactory.decodeFile(File(root, row.getString("file")).path))
                val observation = try { recognizeFrameText(backend, image, config, true) } finally { image.recycle() }
                // 单张图片仅执行一次 OCR，随后用模拟时间戳验证选择和计票。
                val core = ScanCore(config)
                var result: ScanEvent? = null
                for (frame in 0..2) {
                    val t = frame * config.recognitionIntervalMs
                    val ticket = core.ticket(t)
                    core.observeRisks(observation, ticket, t + 20)
                    val event = core.consume(observation, ticket, t + 40) ?: continue
                    result = core.deliver(event.id)
                    break
                }
                val match = result?.candidates?.singleOrNull()?.value == row.getString("expected")
                val votes = result?.method == "votes"
                val recovered = observation.layoutMetrics["numberRecovered"] == 1.0
                reports.add("sample $i match=$match votes=$votes recovered=$recovered")
                if (row.optBoolean("confirm") || recovered) assertTrue("Confirmation required: $i", votes)
            }
        }
        File(root, "metrics.txt").writeText(reports.joinToString("\n"))
        assertTrue(reports.toString(), reports.all { "match=true" in it })
    }
}
