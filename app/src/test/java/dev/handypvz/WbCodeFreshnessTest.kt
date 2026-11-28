package dev.handypvz

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WbCodeFreshnessTest {
    private val zone: ZoneId = ZoneId.of("Europe/Moscow")

    @Test
    fun `expiresAt wins over savedAt`() {
        val now = 1_000_000_000_000L
        assertFalse(StoredWbCode("q", expiresAt = now + 1_000, savedAt = 0).isStale(now))
        assertTrue(StoredWbCode("q", expiresAt = now - 1, savedAt = now).isStale(now))
    }

    @Test
    fun `no expiry falls back to the save day`() {
        val today = LocalDate.now(zone).toEpochDay()
        val todayStart = LocalDate.ofEpochDay(today).atStartOfDay(zone).toInstant().toEpochMilli()
        val yesterdayStart = LocalDate.ofEpochDay(today - 1).atStartOfDay(zone).toInstant().toEpochMilli()
        assertFalse(StoredWbCode("q", null, savedAt = todayStart).isStale(today = today))
        assertTrue(StoredWbCode("q", null, savedAt = yesterdayStart).isStale(today = today))
    }

    @Test
    fun `unknown expiry and save time is treated as fresh`() {
        assertFalse(StoredWbCode("q", null, null).isStale())
    }
}
