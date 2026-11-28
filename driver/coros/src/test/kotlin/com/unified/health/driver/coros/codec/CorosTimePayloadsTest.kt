package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** Golden vectors from `A2_helpers.md` §4 (SYNC_TIME cmd 140, cmd 8 reply). */
class CorosTimePayloadsTest {

    private val utcPlus7Seconds = 7 * 3600

    @Test
    fun `device epoch offset`() {
        assertEquals(1_388_534_400L, CorosTimePayloads.DEVICE_EPOCH_UNIX_SECONDS)
        assertEquals(375_782_400L, CorosTimePayloads.toDeviceEpochSeconds(Instant.ofEpochSecond(1_764_316_800L)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects an instant before the device epoch`() {
        CorosTimePayloads.toDeviceEpochSeconds(Instant.ofEpochSecond(0))
    }

    @Test
    fun `SYNC_TIME payload matches the worked example (whole-second instant, UTC+7, 24h)`() {
        val instant = Instant.ofEpochSecond(1_764_316_800L)
        val payload = CorosTimePayloads.syncTimePayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = true)
        assertEquals("00fc65160e1c000000", payload.toHex())
    }

    @Test
    fun `SYNC_TIME payload carries the sub-second remainder`() {
        val instant = Instant.ofEpochSecond(1_764_316_800L, 250_000_000L)
        val payload = CorosTimePayloads.syncTimePayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = true)
        assertEquals(250, (payload[7].toInt() and 0xFF) or ((payload[8].toInt() and 0xFF) shl 8))
    }

    @Test
    fun `SYNC_TIME payload sets the 12h bit when is24Hour is false`() {
        val instant = Instant.ofEpochSecond(1_764_316_800L)
        val payload = CorosTimePayloads.syncTimePayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = false)
        assertEquals(1, payload[6].toInt())
    }

    @Test
    fun `cmd 8 reply payload matches the worked example (same time, UTC+7, 24h)`() {
        val instant = Instant.ofEpochSecond(1_764_316_800L)
        val payload = CorosTimePayloads.cmd8ReplyPayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = true)
        assertEquals("00fc65160e1c00", payload.toHex())
    }

    @Test
    fun `whole frames (via CorosFraming) match the A2 section-4 worked checksum`() {
        val instant = Instant.ofEpochSecond(1_764_316_800L)
        val syncTime = CorosTimePayloads.syncTimePayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = true)
        val syncTimeFrame = CorosFraming.encode(cmd = 0x8C, payload = syncTime, packetSize = 20, checksumEnabled = true).single()
        assertEquals("8c0000fc65160e1c000000a1", syncTimeFrame.toHex())

        val cmd8Reply = CorosTimePayloads.cmd8ReplyPayload(instant, offsetSeconds = utcPlus7Seconds, is24Hour = true)
        val cmd8Frame = CorosFraming.encode(cmd = 0x08, payload = cmd8Reply, packetSize = 20, checksumEnabled = true).single()
        assertEquals("080000fc65160e1c00a1", cmd8Frame.toHex())
    }

    @Test
    fun `parses a cmd 8 notification's reserved byte and battery percent`() {
        val notification = CorosTimePayloads.parseCmd8Notification(byteArrayOf(0x00, 74))
        assertEquals(CorosTimePayloads.Cmd8Notification(reserved = 0, batteryPercent = 74), notification)
    }

    @Test
    fun `a one-byte cmd 8 notification has no battery reading`() {
        val notification = CorosTimePayloads.parseCmd8Notification(byteArrayOf(0x01))
        assertEquals(CorosTimePayloads.Cmd8Notification(reserved = 1, batteryPercent = null), notification)
    }

    @Test
    fun `an out-of-range battery byte is dropped, not clamped`() {
        val notification = CorosTimePayloads.parseCmd8Notification(byteArrayOf(0x00, 0xFE.toByte()))
        assertEquals(null, notification!!.batteryPercent)
    }

    @Test
    fun `an empty cmd 8 payload is unparseable`() {
        assertNull(CorosTimePayloads.parseCmd8Notification(ByteArray(0)))
    }
}
