package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Golden 17-byte CONNECT_BOND request/response from `A2_helpers.md` §5. */
class CorosBindFramesTest {

    @Test
    fun `builds the exact 17-byte worked request (userId 1, UTC+7, English, 24h, metric)`() {
        val bondId = CorosBondId.bondId(com.unified.health.core.ble.protocol.ByteWriter(8).u64le(1L).toByteArray())
        val request = CorosBindFrames.buildRequest(
            bondId = bondId,
            now = Instant.ofEpochSecond(1_764_316_800L),
            offsetSeconds = 7 * 3600,
            is24Hour = true,
            metric = true,
            language = CorosLocalePreferences.ENGLISH,
        )
        assertEquals(CorosBindFrames.REQUEST_SIZE, request.size)
        assertEquals("0193 67a5 3200 fc65 161c 0120 0700 0000 80".replace(" ", ""), request.toHex())

        val frame = CorosFraming.encode(CorosBindFrames.CMD, request, packetSize = 20, checksumEnabled = true).single()
        assertEquals(
            "a50001 9367a532 00fc6516 1c01 2007000000 800d".replace(" ", ""),
            frame.toHex(),
        )
    }

    @Test
    fun `imperial and 12h flip bits 0 and 1`() {
        val request = CorosBindFrames.buildRequest(
            bondId = ByteArray(4),
            now = Instant.ofEpochSecond(1_764_316_800L),
            offsetSeconds = 0,
            is24Hour = false,
            metric = false,
            language = CorosLocalePreferences.ENGLISH,
        )
        val flags = request[11].toInt() and 0xFF
        assertEquals(0x01 or 0x02 or 0x20, flags)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `buildRequest requires a 4-byte bondId`() {
        CorosBindFrames.buildRequest(
            bondId = ByteArray(3),
            now = Instant.ofEpochSecond(1_764_316_800L),
            offsetSeconds = 0,
            is24Hour = true,
            metric = true,
            language = CorosLocalePreferences.ENGLISH,
        )
    }

    @Test
    fun `parses a SUCCESS response and the version-mtu word`() {
        // state|version byte: state=1 (SUCCESS), version=3 -> 0x31. mac bytes arbitrary. union opaque.
        // word (LE u16): vendor_id=5, lock_mode=1, lock_state=1, ble_mtu=7, res_ota=1, is_check_cmd=1.
        val word = 5 or (1 shl 6) or (1 shl 8) or (7 shl 9) or (1 shl 14) or (1 shl 15)
        val payload = byteArrayOf(0x31) +
            byteArrayOf(1, 2, 3, 4, 5, 6) + // ble_mac
            ByteArray(8) + // union, opaque
            byteArrayOf((word and 0xFF).toByte(), ((word ushr 8) and 0xFF).toByte())
        val response = CorosBindFrames.parseResponse(payload)

        assertEquals(CorosBindState.Success, response.bondState)
        assertEquals(3, response.version)
        assertEquals("06:05:04:03:02:01", response.macAddressString())
        assertEquals(5, response.vendorId)
        assertEquals(1, response.vendorLockMode)
        assertTrue(response.vendorLockState)
        assertEquals(7, response.bleMtu)
        assertTrue(response.resOta)
        assertTrue(response.isCheckCmd)
    }

    @Test
    fun `every documented failure state parses and its user message has no developer diagnostics`() {
        val states = mapOf(
            2 to CorosBindState.BondByOther,
            3 to CorosBindState.Unactivated,
            4 to CorosBindState.UnAuth,
            5 to CorosBindState.AuthFailed,
            6 to CorosBindState.NotPaired,
            0 to CorosBindState.Recovery,
            15 to CorosBindState.BeforeBind,
        )
        for ((wire, expected) in states) {
            val payload = byteArrayOf(wire.toByte()) + ByteArray(16)
            val response = CorosBindFrames.parseResponse(payload)
            assertEquals(expected, response.bondState)
            if (expected != CorosBindState.Success) {
                val message = response.bondState.userMessage()
                assertTrue("message should not be blank", message.isNotBlank())
                listOf("HCI", "UUID", "0x", "snoop").forEach { term ->
                    assertFalse("message leaked developer text '$term': $message", message.contains(term, ignoreCase = true))
                }
            }
        }
    }

    @Test
    fun `an unmapped nibble decodes to Unknown and still has a safe message`() {
        val response = CorosBindFrames.parseResponse(byteArrayOf(9) + ByteArray(16))
        assertEquals(CorosBindState.Unknown(9), response.bondState)
        assertTrue(response.bondState.userMessage().contains("9"))
    }

    @Test(expected = com.unified.health.core.ble.protocol.MalformedPayloadException::class)
    fun `a short response payload is malformed`() {
        CorosBindFrames.parseResponse(ByteArray(16))
    }
}
