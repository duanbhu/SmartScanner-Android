package com.paddle.ocr

import com.smartscanner.core.Box
import com.smartscanner.core.ScanLine
import org.junit.Assert.*
import org.junit.Test

class ReceiptWrapTest {
    private fun join(vararg rows: ScanLine, slope: Double = 0.0, phone: Boolean = true,
                     ext: Boolean = true, retry: String? = null) =
        ReceiptWrap.join(rows.toList(), rows.indices.map { if (it == 0) slope else 0.0 },
            rows.map { it.box.height }, phone, ext) { retry }?.firstOrNull()?.text

    @Test fun addressAndTilt() {
        val head = ScanLine("139", .99, Box(180.0,10.0,40.0,30.0))
        val label = ScanLine("公寓10号楼", .94, Box(10.0,10.0,130.0,30.0))
        val tail = ScanLine("00003333", .99, Box(10.0,40.0,70.0,30.0))
        assertEquals("13900003333", join(head,label,tail))
        assertNull(join(head,label,tail,phone=false))
        assertNull(join(head,tail))
        val tilted = ScanLine("139000033", .99, Box(155.0,10.0,70.0,25.0))
        val end = ScanLine("33", .99, Box(10.0,90.0,25.0,25.0))
        assertEquals("13900003333", join(tilted,end,slope = -.47))
        assertNull(join(tilted,end))
    }

    @Test fun rejectPricesQuantitiesAndAmbiguousFields() {
        val tail = ScanLine("003333", .95, Box(10.0,40.0,65.0,30.0))
        fun head(s: String) = ScanLine(s, .90, Box(10.0,10.0,200.0,30.0))
        val address = head("5号楼313张先生13900")
        assertEquals("13900003333",join(address,tail))
        for (s in listOf("商品数量13900","单价13900","订单编号13900","5号楼313室","139****13900"))
            assertNull(join(head(s),tail))
        assertNull(join(address,tail,ScanLine("1.00",.9,Box(120.0,40.0,60.0,30.0))))
        assertNull(join(address,tail,tail))
    }

    @Test fun weakTailRequiresAnExactReread() {
        val head = ScanLine("15500001111转123", .98, Box(10.0,10.0,220.0,32.0))
        val zero = ScanLine("0", .35f.toDouble(), Box(12.0,46.0,11.0,14.0))
        assertTrue(ReceiptWrap.isWeakTail("0", .35f))
        assertFalse(ReceiptWrap.isWeakTail("0", .349f))
        assertFalse(ReceiptWrap.isWeakTail("0", .50f))
        assertFalse(ReceiptWrap.isWeakTail("00", .4f))
        assertFalse(ReceiptWrap.isWeakTail("*", .4f))
        assertEquals(head.text+"0", join(head,zero,retry="0"))
        assertNull(join(head,zero,ext=false,retry="0"))
        assertNull(join(head,zero.copy(confidence=.34),retry="0"))
        assertFalse(join(head,zero,retry="1") == head.text+"0")
        assertFalse(join(head,zero) == head.text+"0")
    }

    @Test fun smallExtensionAndDuplicate() {
        fun head(s: String) = ScanLine(s, .98, Box(10.0,10.0,220.0,32.0))
        val zero = ScanLine("0", .70, Box(12.0,46.0,11.0,14.0))
        val main = "15500001111转123"
        assertEquals(main+"0",join(head(main),zero))
        assertNull(join(head(main),zero,ext=false))
        val duplicate = head("155000011111转123")
        assertEquals("0",join(duplicate,zero,retry="15500001111转124"))
        assertEquals(main+"0",join(duplicate,zero,retry=main))
    }

    @Test fun existingSingleLineLayoutsDoNotTriggerJoining() {
        for (layout in listOf(
            listOf("手机号码:13900003333", "********#1"),
            listOf("手机号码:138****1234", "虚拟号码:15500001111转1234", "备用号码:18600002222转4567"),
            listOf("156****1234", "15500001111转123", "********#5"),
            listOf("17500001111,615", "133****1234", "淘宝闪购 #7"),
            listOf("172****1234", "15500001111转413", "******#1"),
            listOf("手机号码:176****1234", "虚拟号码:15500001111转1872", "备用号码:13100002222转4484"),
            listOf("13300003333", "手机尾号:3333", "****** #66")
        )) {
            val rows = layout.mapIndexed { i, text -> ScanLine(text,.98,Box(10.0,10.0+i*30,210.0,28.0)) }
            assertNull(join(*rows.toTypedArray()))
        }
    }
}
