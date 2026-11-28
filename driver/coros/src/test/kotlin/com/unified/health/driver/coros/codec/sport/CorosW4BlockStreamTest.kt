package com.unified.health.driver.coros.codec.sport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosW4BlockStreamTest {

    @Test
    fun `scans two consecutive blocks`() {
        val stream = w4Block(128, byteArrayOf(1, 2, 3)) + w4Block(129, byteArrayOf(4, 5))

        val result = CorosW4BlockStream.scan(stream)

        assertTrue(result.warnings.isEmpty())
        assertEquals(listOf(128 to listOf<Byte>(1, 2, 3), 129 to listOf<Byte>(4, 5)), result.blocks.map { it.type to it.payload.toList() })
    }

    @Test
    fun `a bad CRC drops only that block but keeps the stream aligned`() {
        val goodPayload = byteArrayOf(9, 9)
        val badBlock = w4Block(1, byteArrayOf(1, 2, 3)).also { it[5] = (it[5].toInt() xor 0xFF).toByte() }
        val goodBlock = w4Block(2, goodPayload)

        val result = CorosW4BlockStream.scan(badBlock + goodBlock)

        assertEquals(1, result.blocks.size)
        assertEquals(2, result.blocks[0].type)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("CRC error"))
    }

    @Test
    fun `a declared length past the end of the stream stops the scan`() {
        val truncated = byteArrayOf(5) + byteArrayOf(100, 0, 0, 0) + byteArrayOf(0x12, 0x34) + byteArrayOf(1, 2, 3)

        val result = CorosW4BlockStream.scan(truncated)

        assertTrue(result.blocks.isEmpty())
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("length error"))
    }

    @Test
    fun `an empty stream has no blocks and no warnings`() {
        val result = CorosW4BlockStream.scan(ByteArray(0))
        assertTrue(result.blocks.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `an unknown block type is still scanned and returned (mapping is the caller's job)`() {
        val result = CorosW4BlockStream.scan(w4Block(250, byteArrayOf(7)))
        assertEquals(250, result.blocks.single().type)
    }
}
