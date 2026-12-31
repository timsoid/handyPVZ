package dev.handypvz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WbOrderStatusTest {

    /** WB always renders this personal QR block, regardless of order state. */
    private val qrBlockText =
        "Покажите QR‑код или назовите код 123 456, чтобы получить заказ у курьера или в пункте выдачи"

    @Test
    fun `ready statuses classify as ready`() {
        for (status in listOf("Готов к получению", "В пункте выдачи", "Можно забирать")) {
            assertTrue("expected ready for: $status", classifyPage(listOf(status), qrBlockText).hasReady)
        }
    }

    @Test
    fun `assembling order with always-present qr block is not ready`() {
        val status = classifyPage(listOf("Сборка"), qrBlockText)
        assertFalse(status.hasReady)
        assertTrue(status.hasInTransit)
    }

    @Test
    fun `in transit statuses are in transit but not ready`() {
        for (text in listOf("В пути", "Оформлен", "Отправлен", "Едет в пункт выдачи", "Сборка", "Дата изменилась")) {
            val status = classifyPage(listOf(text), qrBlockText)
            assertFalse("unexpected ready for: $text", status.hasReady)
            assertTrue("expected in transit for: $text", status.hasInTransit)
        }
    }

    @Test
    fun `one ready among assembling orders is ready`() {
        assertTrue(classifyPage(listOf("Сборка", "Готов к получению"), qrBlockText).hasReady)
    }

    @Test
    fun `unrecognised status is ambiguous rather than ready`() {
        val status = classifyPage(listOf("Неизвестный статус"), qrBlockText)
        assertFalse(status.hasReady)
        assertTrue(status.hasUnknown)
    }

    @Test
    fun `unknown order alongside in transit does not clear a potentially ready pickup`() {
        val status = classifyPage(listOf("Дата изменилась", "Неизвестный статус"), qrBlockText)
        assertEquals(
            WbFetchResult.CodeUnavailable,
            WbFetcher.finalResult(false, status.hasReady, status.hasInTransit, status.isEmpty, status.hasUnknown)
        )
    }

    @Test
    fun `changed delivery dates with personal QR mean orders are in transit`() {
        val status = classifyPage(listOf("Дата изменилась", "Дата изменилась"), qrBlockText)
        assertEquals(
            WbFetchResult.NoOrder(hasInTransit = true),
            WbFetcher.finalResult(false, status.hasReady, status.hasInTransit, status.isEmpty, status.hasUnknown)
        )
    }

    @Test
    fun `qr block text alone is never ready when page has no statuses`() {
        val status = classifyPage(emptyList(), qrBlockText)
        assertFalse(status.hasReady)
    }

    @Test
    fun `page wide transit text without rendered card is ambiguous`() {
        val status = classifyPage(emptyList(), "В пути. $qrBlockText")
        assertEquals(WbFetchResult.CodeUnavailable, WbFetcher.finalResult(false, status.hasReady, status.hasInTransit, status.isEmpty))
    }

    @Test
    fun `transient unknown can recover but a ready observation prevents clearing`() {
        val transit = WbFetchResult.NoOrder(hasInTransit = true)
        val tracker = WbObservationTracker()
        tracker.observe(WbFetchResult.CodeUnavailable)
        repeat(2) { tracker.observe(transit) }
        assertEquals(WbFetchResult.CodeUnavailable, tracker.result())
        tracker.observe(transit)
        assertEquals(transit, tracker.result())
        tracker.observe(WbFetchResult.CodeUnavailable, hasReady = true)
        repeat(3) { tracker.observe(transit) }
        assertEquals(WbFetchResult.CodeUnavailable, tracker.result())
    }

    @Test
    fun `missing observation breaks WB no order streak`() {
        val tracker = WbObservationTracker()
        val transit = WbFetchResult.NoOrder(hasInTransit = true)
        repeat(2) { tracker.observe(transit) }
        tracker.observe(null)
        repeat(2) { tracker.observe(transit) }
        assertEquals(WbFetchResult.CodeUnavailable, tracker.result())
    }

    @Test
    fun `empty marker classifies as empty`() {
        assertTrue(classifyPage(emptyList(), "Заказов пока нет").isEmpty)
    }

    @Test
    fun `assembling order resolves to no order in transit`() {
        val status = classifyPage(listOf("Сборка"), qrBlockText)
        val result = WbFetcher.finalResult(
            loginSeen = false,
            hasReady = status.hasReady,
            hasInTransit = status.hasInTransit,
            isEmpty = status.isEmpty
        )
        assertEquals(WbFetchResult.NoOrder(hasInTransit = true), result)
    }

    @Test
    fun `ready product never downgrades to no order`() {
        val status = classifyPage(listOf("Готов к получению"), qrBlockText)
        val result = WbFetcher.finalResult(
            loginSeen = false,
            hasReady = status.hasReady,
            hasInTransit = status.hasInTransit,
            isEmpty = status.isEmpty
        )
        assertFalse(result is WbFetchResult.NoOrder)
    }

    @Test
    fun `empty page resolves to no order without in transit`() {
        val result = WbFetcher.finalResult(
            loginSeen = false,
            hasReady = false,
            hasInTransit = false,
            isEmpty = true
        )
        assertEquals(WbFetchResult.NoOrder(hasInTransit = false), result)
    }

    @Test
    fun `loaded page without order evidence remains ambiguous`() {
        assertEquals(
            WbFetchResult.CodeUnavailable,
            WbFetcher.finalResult(false, false, false, false)
        )
    }
}
