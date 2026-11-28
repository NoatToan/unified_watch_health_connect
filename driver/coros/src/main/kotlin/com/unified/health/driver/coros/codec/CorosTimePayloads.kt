package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import java.time.Instant

/**
 * SYNC_TIME (cmd 140) and the passive reply to device-initiated cmd 8 (A2 §4, correcting
 * `A_connection_transport.md` §5.3 item 2 and §6: the on-wire epoch is the *device* epoch, and the
 * time-zone byte order is half-hour then quarter-hour).
 */
internal object CorosTimePayloads {

    /** `unix - 2014-01-01T00:00:00Z`, the device's own epoch (A2 §4, `util.e.d()`). */
    const val DEVICE_EPOCH_UNIX_SECONDS = 1_388_534_400L

    fun toDeviceEpochSeconds(instant: Instant): Long {
        val deviceSeconds = instant.epochSecond - DEVICE_EPOCH_UNIX_SECONDS
        require(deviceSeconds >= 0) { "Instant $instant is before the device epoch (2014-01-01T00:00:00Z)" }
        return deviceSeconds
    }

    /**
     * SYNC_TIME (cmd 140) payload, 9 bytes: `utc u32 LE (device epoch) | f u8 | d u8 | timeFormat u8
     * | ms u16 LE` (A2 §4). `timeFormat` is 1 for 12-hour, 0 for 24-hour.
     */
    fun syncTimePayload(instant: Instant, offsetSeconds: Int, is24Hour: Boolean): ByteArray {
        val ms = (instant.toEpochMilli() % 1000L).toInt().let { if (it < 0) it + 1000 else it }
        return ByteWriter(9)
            .u32le(toDeviceEpochSeconds(instant))
            .u8(CorosTimeZone.halfHourByte(offsetSeconds))
            .u8(CorosTimeZone.quarterHourByte(offsetSeconds))
            .u8(if (is24Hour) 0 else 1)
            .u16le(ms)
            .toByteArray()
    }

    /**
     * Passive reply to device-initiated cmd 8, 7 bytes: `utc u32 LE (device epoch) | f u8 | d u8 |
     * 12h u8` (A2 §4). The vendor app rounds to the nearest second ("+500 ms"); [instant] should
     * already be truncated to whole seconds by the caller's clock, so no further rounding happens
     * here.
     */
    fun cmd8ReplyPayload(instant: Instant, offsetSeconds: Int, is24Hour: Boolean): ByteArray =
        ByteWriter(7)
            .u32le(toDeviceEpochSeconds(instant))
            .u8(CorosTimeZone.halfHourByte(offsetSeconds))
            .u8(CorosTimeZone.quarterHourByte(offsetSeconds))
            .u8(if (is24Hour) 0 else 1)
            .toByteArray()

    /**
     * What device-initiated cmd 8 carries, once reassembled (A2 §4). [reserved] is frame byte 2 /
     * payload byte 0: read but **never** interpreted (`TODO(coros-protocol)` below) — it is
     * UNRESOLVED in the evidence, not confirmed to be a charging flag.
     */
    data class Cmd8Notification(val reserved: Int, val batteryPercent: Int?)

    /**
     * Parses an inbound cmd 8 payload (post `[cmd,0]` strip). The app reads frame byte 3 (= payload
     * byte 1) as the battery percent (A2 §4); a payload shorter than 2 bytes carries no battery
     * reading. [Cmd8Notification.reserved] (payload byte 0) is read but given no meaning:
     * TODO(coros-protocol): confirm on a real watch whether this is a charging-state flag, as the
     * byte's position (right before the battery percent) might suggest, or something else entirely —
     * the decompiled app never reads it.
     */
    fun parseCmd8Notification(payload: ByteArray): Cmd8Notification? {
        if (payload.isEmpty()) return null
        val reader = ByteReader(payload)
        val reserved = reader.u8()
        val battery = if (reader.hasRemaining) reader.u8().takeIf { it in 0..100 } else null
        return Cmd8Notification(reserved, battery)
    }
}
