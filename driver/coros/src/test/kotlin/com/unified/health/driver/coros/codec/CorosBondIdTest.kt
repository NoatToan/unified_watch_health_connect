package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Test

/** Golden vectors from `A2_helpers.md` §1 (bond_id hash, CRC-32/MPEG-2). */
class CorosBondIdTest {

    private fun userIdLeBytes(value: Long): ByteArray = ByteWriter(8).u64le(value).toByteArray()

    @Test
    fun `CRC-32MPEG-2 standard check value`() {
        // Catalogued check value for CRC-32/MPEG-2: CRC("123456789") = 0x0376E6E7 (A2 §1).
        assertEquals(0x0376E6E7, CorosBondId.crc32Mpeg2("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `userId 0x0123456789ABCDEF`() {
        val userId = userIdLeBytes(0x0123456789ABCDEFL)
        assertEquals("efcdab8967452301", userId.toHex())
        assertEquals(0x22B7BDDD.toInt(), CorosBondId.crc32Mpeg2(userId))
        assertEquals("ddbdb722", CorosBondId.bondId(userId).toHex())
    }

    @Test
    fun `userId 1`() {
        val userId = userIdLeBytes(1L)
        assertEquals(0x32A56793.toInt(), CorosBondId.crc32Mpeg2(userId))
        assertEquals("9367a532", CorosBondId.bondId(userId).toHex())
    }

    @Test
    fun `userId 0`() {
        val userId = userIdLeBytes(0L)
        assertEquals(0x6904BB59.toInt(), CorosBondId.crc32Mpeg2(userId))
        assertEquals("59bb0469", CorosBondId.bondId(userId).toHex())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `bondId requires exactly 8 bytes`() {
        CorosBondId.bondId(ByteArray(7))
    }
}
