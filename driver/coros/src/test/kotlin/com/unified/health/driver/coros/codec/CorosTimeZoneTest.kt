package com.unified.health.driver.coros.codec

import org.junit.Assert.assertEquals
import org.junit.Test

/** Golden vectors from `A2_helpers.md` §2. */
class CorosTimeZoneTest {

    @Test
    fun `UTC+7`() {
        assertEquals(0x1C, CorosTimeZone.quarterHourByte(offsetSeconds = 420 * 60))
        assertEquals(0x0E, CorosTimeZone.halfHourByte(offsetSeconds = 420 * 60))
    }

    @Test
    fun `UTC-5 wraps to a negative byte`() {
        assertEquals(0xEC, CorosTimeZone.quarterHourByte(offsetSeconds = -300 * 60))
        assertEquals(0xF6, CorosTimeZone.halfHourByte(offsetSeconds = -300 * 60))
    }

    @Test
    fun `UTC+5-30`() {
        assertEquals(0x16, CorosTimeZone.quarterHourByte(offsetSeconds = 330 * 60))
        assertEquals(0x0B, CorosTimeZone.halfHourByte(offsetSeconds = 330 * 60))
    }

    @Test
    fun `UTC+0`() {
        assertEquals(0x00, CorosTimeZone.quarterHourByte(offsetSeconds = 0))
        assertEquals(0x00, CorosTimeZone.halfHourByte(offsetSeconds = 0))
    }
}
