package vn.io.vouy.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.io.vouy.app.notifications.LunarReminderScheduler

class LunarParserTest {

    @Test
    fun parseLpdshvMarkdown_extractsEventsAndChantCount() {
        val sample = """
            | Ngày dương lịch | Thứ | Âm lịch | Ngày lễ / Sự kiện | Số biến | Ghi chú |
            | --- | --- | --- | --- | --- | --- |
            | 17/02/2026 | Ba | 01/01 | **Mùng 1 Tết Nguyên Đán** | **27 biến** | Đầu năm an lạc |
            | 03/03/2026 | Ba | 15/01 | Rằm Tháng Giêng | 21 biến | Thượng Nguyên |
        """.trimIndent()

        val parsed = LunarReminderScheduler.parseLpdshvMarkdown(sample)
        assertEquals(2, parsed.size)
        assertTrue(parsed.containsKey("17/02"))
        assertEquals("Mùng 1 Tết Nguyên Đán", parsed["17/02"]?.eventName)
        assertEquals(27, parsed["17/02"]?.maxCount)
        assertEquals("01/01", parsed["17/02"]?.lunarKey)
        assertEquals(21, parsed["03/03"]?.maxCount)
    }

    @Test
    fun parseLpdshvMarkdown_handlesJsonWrappedCachePayload() {
        val jsonPayload = """{"ts":1764740000000,"text":"| Ngày dương lịch | Thứ | Âm lịch | Ngày lễ | Số biến | Ghi chú |\n|---|---|---|---|---|---|\n| 31/05/2026 | CN | 15/04 | Phật Đản | 49 biến | Đại lễ |"}"""
        val parsed = LunarReminderScheduler.parseLpdshvMarkdown(jsonPayload)
        assertEquals(1, parsed.size)
        assertEquals("Phật Đản", parsed["31/05"]?.eventName)
        assertEquals(49, parsed["31/05"]?.maxCount)
    }
}
