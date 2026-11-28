package com.unified.health.driver.coros.codec.daily

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class CorosDailyTimeBaseTest {

    @Test
    fun `device seconds convert using spec C section 7 1 vector`() {
        // raw 0x13970A00 -> unix 1717200000 (2024-06-01T00_00_00Z), per spec C §7.1.
        assertEquals(Instant.parse("2024-06-01T00:00:00Z"), CorosDailyTimeBase.instantFromDeviceSeconds(0x13970A00L))
    }

    @Test
    fun `device minutes multiply by sixty before the epoch offset`() {
        val minutes = 0x539580L
        assertEquals(CorosDailyTimeBase.instantFromDeviceSeconds(minutes * 60), CorosDailyTimeBase.instantFromDeviceMinutes(minutes))
    }

    @Test
    fun `timezone quarter hours convert to seconds`() {
        assertEquals(25_200L, CorosDailyTimeBase.offsetSeconds(28)) // UTC+7
        assertEquals(-18_000L, CorosDailyTimeBase.offsetSeconds(-20)) // UTC-5
    }

    @Test
    fun `local date uses the timezone to cross a day boundary`() {
        // 1717200000 = 2024-06-01T00:00:00Z; UTC+7 pushes the local day to 07:00, still June 1st.
        val instant = Instant.ofEpochSecond(1_717_200_000L)
        assertEquals(LocalDate.of(2024, 6, 1), CorosDailyTimeBase.localDate(instant, 28))
        // Just before midnight UTC, a negative offset (UTC-5) keeps the previous local day.
        val justBeforeMidnight = Instant.parse("2024-06-02T02:00:00Z")
        assertEquals(LocalDate.of(2024, 6, 1), CorosDailyTimeBase.localDate(justBeforeMidnight, -20))
    }

    @Test
    fun `an out of range timezone byte is clamped instead of throwing`() {
        val instant = Instant.parse("2024-06-01T12:00:00Z")
        // 127 quarter-hours (~31.75h) is outside ZoneOffset's +-18:00 limit; must not throw.
        val date = CorosDailyTimeBase.localDate(instant, 127)
        assertEquals(LocalDate.of(2024, 6, 2), date) // clamped to +18:00
    }
}
