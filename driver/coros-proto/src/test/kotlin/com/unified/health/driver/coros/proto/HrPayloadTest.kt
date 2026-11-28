package com.unified.health.driver.coros.proto

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Round-trip tests for `hr_payload.proto`.
 */
class HrPayloadTest {

    @Test
    fun `HrmBroadcastSwitch round-trips onoff and sport_start_utc`() {
        val original = HrmBroadcastSwitch(onoff = 1, sport_start_utc = 1_732_000_000)
        assertEquals(original, HrmBroadcastSwitch.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `HrmBroadcastSwitch disable uses the proto3 zero default for the unset field`() {
        val original = HrmBroadcastSwitch(onoff = 0)
        assertEquals(0, original.sport_start_utc)
        assertEquals(original, HrmBroadcastSwitch.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `HrSample round-trips sport_start_utc, timestamp_s and heart_rate`() {
        val original = HrSample(sport_start_utc = 1_732_000_000, timestamp_s = 1_732_000_123, heart_rate = 142)
        val decoded = HrSample.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(142, decoded.heart_rate)
    }
}
