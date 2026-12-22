package com.paddle.ocr

import com.smartscanner.core.*
import kotlin.math.abs
import kotlin.math.min

internal object ReceiptWrap {
    fun isWeakTail(text: String, confidence: Float) =
        confidence >= .35f && confidence < .50f && text.length == 1 && text[0] in '0'..'9'

    private val splitExtension = Regex("1[3-9][0-9]{9,10}转[0-9]{3}")
    private val phoneStart = Regex("1[3-9][0-9]{1,7}")
    private val hanEnd = Regex("""[\u4e00-\u9fff]{2}$""")
    private val excluded = Regex("商品|数量|金额|单价|合计|订单|实付|[*＊×￥¥]")

    // 热敏小票行末折回左边缘，按行斜率投影，避免拼入楼号、单价或数量。
    fun join(lines: List<ScanLine>, slopes: List<Double>, heights: List<Double>, phone: Boolean, ext: Boolean,
             reread: (Int) -> String?): List<ScanLine>? {
        if ((!phone && !ext) || lines.size !in 2..32) return null
        var match: Pair<Int, Int>? = null
        var duplicate = false
        var number = ""
        for ((i,a) in lines.withIndex()) {
            if (a.confidence < .82 || abs(slopes[i]) > .60) continue
            val text = a.text.trim()
            val virtual = ext && splitExtension.matches(text)
            val prefix = text.takeLastWhile { it in '0'..'9' }
            val context = text.dropLast(prefix.length).trim()
            if (!virtual && (!phone || !phoneStart.matches(prefix) ||
                (context.isNotEmpty() && (!hanEnd.containsMatchIn(context) || excluded.containsMatchIn(context))))) continue
            val h = heights[i]
            for ((j,b) in lines.withIndex()) {
                val tail = b.text
                if (i == j || a.box.empty || b.box.empty || tail.length != (if (virtual) 1 else 11-prefix.length) || !tail.all { it in '0'..'9' } ||
                    b.confidence < (if (virtual) .35f.toDouble() else .85) ||
                    heights[j] < h * (if (virtual) .35 else .55) || heights[j] > h * 1.55) continue
                val dx = a.box.cx - b.box.cx
                val dy = b.box.cy - a.box.cy
                val gap = dy + slopes[i] * dx
                val left = abs(b.box.x - a.box.x)
                if (virtual) {
                    if (left >= .65*h || gap !in .50*h..1.45*h || b.box.width > h) continue
                    if (text.length == 16 && (text[10] != text[11] || b.confidence < .60)) continue
                } else {
                    val steep = abs(slopes[i]) >= .30 && prefix.length >= 7 && dy > h && abs(gap) <= .70*h
                    if (gap !in .45*h..1.60*h && !steep) continue
                    if (context.isEmpty()) {
                        if (a.box.x <= b.box.right+h || a.confidence < .92) continue
                        val labels = lines.filter { abs(it.box.x-b.box.x) < h && it.box.cy < b.box.cy &&
                            b.box.cy-it.box.cy < 1.8*h && it.text.any(Char::isLetter) }
                        if ((!steep && labels.isEmpty()) || labels.any { excluded.containsMatchIn(it.text) }) continue
                    } else if (left > h || a.box.width < b.box.width * 1.5) continue
                }
                if (lines.indices.any { k ->
                    val c = lines[k].box
                    k != i && k != j && c.x > b.box.right && abs(c.cy-b.box.cy-slopes[i]*(c.cx-b.box.cx)) < .45*h
                }) continue
                if (match != null) return null
                match = i to j
                duplicate = virtual && text.length == 16
                number = if (virtual) text.take(11) + "转" + prefix + tail else prefix + tail
            }
        }
        val (i,j) = match ?: return null
        val a = lines[i]
        val b = lines[j]
        if (duplicate || b.confidence < .60) {
            val read = reread(if (duplicate) i else j)
            val expected = if (duplicate) number.dropLast(1) else b.text
            // 补读必须逐位相符，不能直接截掉疑似重复数字或先返回三位分机。
            if (read?.replace('传','转') != expected)
                return lines.filterNot { it === a }
        }
        val merged = ScanLine(number, min(a.confidence, maxOf(.60, b.confidence)), a.box.union(b.box))
        return lines.filterNot { it === b }.map { if (it === a) merged else it }
    }
}
