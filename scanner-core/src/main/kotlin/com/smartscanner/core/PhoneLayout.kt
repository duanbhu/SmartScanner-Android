package com.smartscanner.core

import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 单行补读必须保留原有数字顺序，分机数字和主号码分别校验。 */
class PhoneRow private constructor(val base: String, val extension: String?, val backup: Boolean, private val joined: Boolean) {
    val complete get() = base.length == 11 && base[1] in '3'..'9' &&
        (extension == null || extension.length in 3..4)

    fun accepts(other: PhoneRow): Boolean {
        if (complete || !other.complete || (extension == null) != (other.extension == null)) return false
        fun preserves(before: String, after: String): Boolean {
            var pos = 0
            for (digit in after) if (before.getOrNull(pos) == digit) pos++
            return pos == before.length
        }
        // 转字漏读或被识别为空格时，只有原行末尾完整保留补读分机才允许重定边界。
        if (joined && other.extension != null && !other.joined) {
            val digits = base + extension.orEmpty()
            val prefix = digits.removeSuffix(other.extension)
            return prefix.length in 8..11 && digits.endsWith(other.extension) && preserves(prefix, other.base)
        }
        return preserves(base, other.base) && preserves(extension.orEmpty(), other.extension.orEmpty())
    }

    companion object {
        private val row = Regex("""[^\d*＊×^•]*?(1[0-9]{7,14})(?:(?:转|专|分机|[-_,，.。])([0-9]{0,4}))?""")
        internal fun isBackup(text: String) = text.takeWhile { !it.isDigit() }.contains("备用")

        fun parse(text: String): PhoneRow? {
            val match = row.matchEntire(text.filterNot(Char::isWhitespace)) ?: return null
            val digits = match.groupValues[1]
            val suffix = match.groups[2]?.value
            if (suffix != null && digits.length > 11) return null
            return PhoneRow(digits.take(11), suffix ?: digits.drop(11).ifEmpty { null }, isBackup(text), suffix == null && digits.length > 11)
        }
    }
}

// 只对同列相邻的独立号码排序，距离较远和共用折行的号码仍按瞄准位置选择。
internal fun preferredNumbers(pairs: List<Pair<ScanField, UUID>>, lines: List<ScanLine>): List<Pair<ScanField, UUID>> {
    fun adjacent(a: Box, b: Box): Boolean {
        val h = max(a.height, b.height)
        val small = min(a.height, b.height)
        return !a.empty && !b.empty && small >= h * .45 &&
            abs(a.cy - b.cy) in small * .55..h * 1.9 && abs(a.x - b.x) <= h &&
            min(a.right, b.right) - max(a.x, b.x) >= min(a.width, b.width) * .65
    }
    if (pairs.any { it.first.sharedStart != null || it.first.sharedEnd != null }) return pairs
    val ordered = pairs.sortedBy { it.first.anchor.cy }
    val first = ordered.first()
    val anchor = first.first.anchor
    // 缺位主号可能没有生成候选，防止直接选中下方备用号。
    if (lines.any { line ->
        line.box.cy < anchor.cy && adjacent(line.box, anchor) &&
            PhoneRow.parse(line.text)?.let { !it.complete && !it.backup } == true
    }) return emptyList()
    if (ordered.size == 1 || !ordered.zipWithNext().all { (a, b) -> adjacent(a.first.anchor, b.first.anchor) }) return pairs

    fun rank(field: ScanField): Int {
        val backup = lines.any { it.box == field.anchor && PhoneRow.isBackup(it.text) }
        return (if (backup) 2 else 0) + if (field.candidates.any { it.kind == ScanKind.virtual }) 0 else 1
    }
    if (first.first.risks.isNotEmpty() && rank(first.first) < 2) return listOf(first)
    val best = ordered.filter { it.first.risks.isEmpty() && it.first.candidates.isNotEmpty() }
        .minByOrNull { rank(it.first) } ?: return pairs
    if (ordered.any { (f, _) -> f.anchor.cy < best.first.anchor.cy && f.candidates.isEmpty() &&
            f.baseHint.length >= 8 && rank(f) < 2 }) return emptyList()
    return listOf(best)
}
