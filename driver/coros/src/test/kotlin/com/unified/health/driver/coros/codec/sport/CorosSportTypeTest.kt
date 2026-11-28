package com.unified.health.driver.coros.codec.sport

import org.junit.Assert.assertEquals
import org.junit.Test

class CorosSportTypeTest {

    @Test
    fun `canonical names are lower_snake_case`() {
        assertEquals("outdoor_run", CorosSportType.canonicalName(100))
        assertEquals("pool_swim", CorosSportType.canonicalName(300))
        assertEquals("strength", CorosSportType.canonicalName(402))
        assertEquals("triathlon", CorosSportType.canonicalName(10000))
    }

    @Test
    fun `an unmapped code falls back to a safe generic name, never throwing`() {
        assertEquals("coros_sport_424242", CorosSportType.canonicalName(424242))
    }

    @Test
    fun `kindOf matches the documented specials`() {
        assertEquals(CorosSportType.KIND_RUN, CorosSportType.kindOf(100)) // OUTDOOR_RUN
        assertEquals(CorosSportType.KIND_RUN, CorosSportType.kindOf(105)) // MTN_CLIMB special
        assertEquals(CorosSportType.KIND_BIKE, CorosSportType.kindOf(200)) // OUTDOOR_BIKE
        assertEquals(CorosSportType.KIND_BIKE, CorosSportType.kindOf(650)) // 600-699 special
        assertEquals(CorosSportType.KIND_STRENGTH, CorosSportType.kindOf(402))
        assertEquals(CorosSportType.KIND_SWIM, CorosSportType.kindOf(300))
        assertEquals(CorosSportType.KIND_OUTDOOR_CLIMB, CorosSportType.kindOf(802))
        assertEquals(CorosSportType.KIND_FISH, CorosSportType.kindOf(5))
        assertEquals(CorosSportType.KIND_ROW, CorosSportType.kindOf(700))
        assertEquals(CorosSportType.KIND_HYROX, CorosSportType.kindOf(1200))
    }

    @Test
    fun `sport type 0 through 8 is the documented fish fall-through hole, not an error`() {
        assertEquals(CorosSportType.KIND_FISH, CorosSportType.kindOf(0))
        assertEquals(CorosSportType.KIND_FISH, CorosSportType.kindOf(8))
    }

    @Test
    fun `kindOf falls back to run for an unmapped or out-of-table code, never throwing`() {
        assertEquals(CorosSportType.KIND_RUN, CorosSportType.kindOf(99))
        assertEquals(CorosSportType.KIND_RUN, CorosSportType.kindOf(65535))
    }
}
