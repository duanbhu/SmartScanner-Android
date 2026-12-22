package com.paddle.ocr

import android.graphics.Bitmap
import android.graphics.PointF
import com.paddle.ocr.engine.OCREngine
import com.paddle.ocr.model.OCRBox
import com.paddle.ocr.model.OCRResult
import com.smartscanner.core.*
import com.smartscanner.engine.PhoneReading
import kotlin.math.abs
import kotlin.math.min

internal fun OCRResult.line(): ScanLine {
    val xs = box.points.map { it.x.toDouble() }
    val ys = box.points.map { it.y.toDouble() }
    return ScanLine(text, confidence.toDouble(), Box(xs.min(), ys.min(), xs.max()-xs.min(), ys.max()-ys.min()),
        characterConfidences, characterPositions)
}

private class Row(val result: OCRResult) {
    val line = result.line()
    val box = line.box
    private val p = result.box.points
    val width = (p[1].x - p[0].x).toDouble().coerceAtLeast(1.0)
    val height = (p[3].y - p[0].y).toDouble().coerceAtLeast(1.0)
    val slope = (p[1].y - p[0].y) / width
    val digits = line.text.filter(Char::isDigit)
    fun aligned(origin: Double) = line.copy(box = box.copy(
        y = box.cy - slope * (box.cx - origin) - height / 2, height = height))
}

internal class PhoneRecovery(
    private val image: Bitmap,
    private val engine: OCREngine,
    private val config: ScanConfiguration,
    private val allowRetry: Boolean,
    private val detailed: Boolean = false
) {
    private var retried = false

    private fun retry(box: OCRBox, stretch: Boolean): OCRResult? {
        if (!allowRetry || retried || Thread.currentThread().isInterrupted) return null
        retried = true
        return try { engine.reread(image, box, stretch) } catch (_: org.opencv.core.CvException) { null }
    }

    fun read(): PhoneReading {
        val ext = config.extensionLineBreaks ?: config.supportsLineBreaks
        val raw = engine.runForPhone(image, ext && allowRetry, detailed).results.map(::Row)
        // 低分单字只参与分机尾数的几何匹配，不能流入普通解析、独立计票或作为主号补读。
        val rows = raw.filter { it.line.confidence >= .50 }
        val lines = rows.map { it.line }
        val improved = if (rows.size in 1..32) recover(rows, lines, raw) else null
        return PhoneReading(improved ?: lines, retried, improved != null)
    }

    private fun recover(rows: List<Row>, lines: List<ScanLine>, raw: List<Row>): List<ScanLine>? {
        if (raw.size != rows.size && raw.size <= 32) {
            ReceiptWrap.join(raw.map { it.line }, raw.map { it.slope }, raw.map { it.height },
                phone = false, ext = true) { i ->
                retry(raw[i].result.box, true)?.takeIf { it.confidence >= .90f }?.text
            }?.let { joined -> return joined.filter { it.confidence >= .50 } }
        }
        ReceiptWrap.join(lines, rows.map { it.slope }, rows.map { it.height },
            config.phoneLineBreaks ?: config.supportsLineBreaks, config.extensionLineBreaks ?: config.supportsLineBreaks) { i ->
            retry(rows[i].result.box, true)?.takeIf { it.confidence >= .90f }?.text
        }?.let { return it }
        val primary = rows.mapNotNull { row -> PhoneRow.parse(row.line.text)?.let { row to it } }
            .minWithOrNull(compareBy({ it.second.backup }, { it.first.box.cy }))
        if (primary != null) {
            val (row, number) = primary
            if (number.complete || row.width / row.height >= row.digits.length * .55) return null
            val revised = retry(row.result.box, true) ?: return null
            val parsed = PhoneRow.parse(revised.text) ?: return null
            if (revised.confidence < .93f || !number.accepts(parsed)) return null
            return lines.map { if (it === row.line) revised.line() else it }
        }
        if (!(config.phoneLineBreaks ?: config.supportsLineBreaks)) return null
        val tail = rows.singleOrNull {
            abs(it.slope) in .08.. .45 && it.line.confidence >= .85 && extensionTail.matches(it.line.text)
        } ?: return null
        val above = rows.filter { it.box.cy < tail.box.cy && tail.box.cy - it.box.cy < 1.6 * tail.height }
        val head = above.filter { abs(it.box.x - tail.box.x) < tail.height && it.digits.length >= 3 }
            .maxByOrNull { it.box.cy }
        val updated = lines.toMutableList()
        val aligned = tail.aligned(tail.box.cx)
        updated[rows.indexOf(tail)] = aligned
        if (head != null) {
            if (!head.digits.startsWith("1") || abs(head.slope - tail.slope) >= .10 || head.width <= head.height * 2) return null
            updated[rows.indexOf(head)] = head.aligned(tail.box.cx)
        } else {
            // 上行只检出标签或漏检时，禁止跨过其他数字，也不能抛弃已读出的标签。
            val overlaps = above.filter { tail.box.cy - it.box.cy < tail.height && it.box.intersects(tail.box) }
            if (!(config.extensionLineBreaks ?: config.supportsLineBreaks) ||
                overlaps.size > 1 || overlaps.any { it.digits.isNotEmpty() }) return null
            val recovered = recoverHead(tail) ?: return null
            val label = overlaps.singleOrNull()
            if (label == null) updated.add(recovered) else {
                if (!recovered.text.startsWith(label.line.text)) return null
                updated[rows.indexOf(label)] = recovered
            }
        }
        val parsed = NumberParser.extract(updated, config.supportsLineBreaks,
            Box(0.0, 0.0, image.width.toDouble(), image.height.toDouble()),
            phoneLineBreaks = config.phoneLineBreaks, extensionLineBreaks = config.extensionLineBreaks)
        return updated.takeIf { parsed.candidates.any { it.kind == ScanKind.virtual && it.box.intersects(aligned.box) } }
    }

    private fun recoverHead(tail: Row): ScanLine? {
        val p = tail.result.box.points.first()
        val h = tail.height
        val dx = h * tail.slope
        val x = p.x + dx * .68
        val y = p.y - h * .68
        val w = min(tail.width * 1.7, image.width - x)
        val rightY = y + w * tail.slope
        fun point(a: Double, b: Double) = PointF(a.toFloat(), b.toFloat())
        val points = listOf(point(x, y), point(x+w, rightY), point(x+w-dx, rightY+h), point(x-dx, y+h))
        if (w <= tail.width || points.any { it.x < 0 || it.y < 0 || it.x > image.width || it.y > image.height }) return null
        val head = retry(OCRBox(points), false) ?: return null
        val suffix = tail.line.text.trim().takeWhile(Char::isDigit)
        if (head.confidence < .88f || !mainPrefix.matches(head.text) ||
            head.text.count(Char::isDigit) + suffix.length != 11) return null
        return head.line().copy(box = Box(x, tail.box.cy - 1.18 * h, w, h))
    }

    private companion object {
        val extensionTail = Regex("""\s*[0-9]{1,8}(?:转|分机|[-_,， ]+)[0-9]{3,4}\s*""")
        val mainPrefix = Regex("""[^\d*＊×^]*1[3-9][0-9]{1,8}""")
    }
}
