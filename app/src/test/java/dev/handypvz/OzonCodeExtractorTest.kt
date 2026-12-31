package dev.handypvz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class OzonCodeExtractorTest {
    @Test
    fun `preserves complete eight and nine digit codes`() {
        assertEquals(OzonCodeExtractor.Extract.Code("12345678*1234"), OzonCodeExtractor.parse("\"12345678*1234\""))
        assertEquals(OzonCodeExtractor.Extract.Code("123456789*1234"), OzonCodeExtractor.parse("\"123456789*1234\""))
    }

    @Test
    fun `accepts grouped digits and nonbreaking spaces`() {
        assertEquals(OzonCodeExtractor.Extract.Code("123456789*1234"), OzonCodeExtractor.parse("123 456 789 * 12\u00a034"))
        assertEquals(OzonCodeExtractor.Extract.Code("12345678*1234"), OzonCodeExtractor.parse("1234\u202f5678*1234"))
    }

    @Test
    fun `does not truncate longer or incomplete numbers`() {
        for (text in listOf("1234567*1234", "1234567890*1234", "12 3456 7890*1234", "12345678*12345", "12345678*123")) {
            assertEquals(text, OzonCodeExtractor.Extract.None, OzonCodeExtractor.parse(text))
        }
    }

    @Test
    fun `finds a valid code after another candidate and distinguishes login`() {
        assertEquals(OzonCodeExtractor.Extract.Code("123456789*1234"),
            OzonCodeExtractor.parse("1234567890*1234\n123456789*1234"))
        assertEquals(OzonCodeExtractor.Extract.Login, OzonCodeExtractor.parse("\"__LOGIN__\""))
    }

    @Test
    fun `distinguishes antibot challenge from login and none`() {
        assertEquals(OzonCodeExtractor.Extract.Challenge, OzonCodeExtractor.parse("\"__CHALLENGE__\""))
        assertEquals(OzonCodeExtractor.Extract.Login, OzonCodeExtractor.parse("\"__LOGIN__\""))
        assertEquals(OzonCodeExtractor.Extract.None, OzonCodeExtractor.parse("\"\""))
    }

    private fun statuses(vararg values: String): String = "\"__ORDER_STATUSES__:" +
        values.joinToString("|") { URLEncoder.encode(it, "UTF-8") } + "\""

    @Test
    fun `only known non pickup order statuses establish no order`() {
        assertEquals(OzonCodeExtractor.Extract.NoOrder, OzonCodeExtractor.parse(statuses("Доставим 2 января", "Получен 29 декабря")))
        assertEquals(OzonCodeExtractor.Extract.NoOrder, OzonCodeExtractor.parse(statuses("В пути", "Отменён")))
        for (unknown in listOf("Готов к получению", "Неизвестный статус", "Доставлен", "")) {
            assertEquals(unknown, OzonCodeExtractor.Extract.None, OzonCodeExtractor.parse(statuses("Доставим завтра", unknown)))
        }
        assertEquals(OzonCodeExtractor.Extract.None, OzonCodeExtractor.parse("\"__ORDER_STATUSES__:%XX\""))
    }

    @Test
    fun `no order requires consecutive observations`() {
        val confirmation = OzonNoOrderConfirmation()
        repeat(2) { confirmation.observe(OzonCodeExtractor.Extract.NoOrder) }
        assertFalse(confirmation.confirmed())
        confirmation.observe(null)
        repeat(2) { confirmation.observe(OzonCodeExtractor.Extract.NoOrder) }
        assertFalse(confirmation.confirmed())
        confirmation.observe(OzonCodeExtractor.Extract.NoOrder)
        assertTrue(confirmation.confirmed())
        confirmation.observe(OzonCodeExtractor.Extract.None)
        assertFalse(confirmation.confirmed())
    }

    @Test
    fun `no order observations preserve a fresh code but can replace stale state`() {
        assertTrue(preserveFreshOzonCode(true, "12345678*1234", 20000, 20000))
        assertFalse(preserveFreshOzonCode(true, "12345678*1234", 19999, 20000))
        assertFalse(preserveFreshOzonCode(false, "12345678*1234", 20000, 20000))
        assertFalse(preserveFreshOzonCode(true, null, 20000, 20000))
    }
}
