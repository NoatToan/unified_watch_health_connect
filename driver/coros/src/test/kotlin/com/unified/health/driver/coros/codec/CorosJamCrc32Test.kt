package com.unified.health.driver.coros.codec

import org.junit.Assert.assertEquals
import org.junit.Test

class CorosJamCrc32Test {

    @Test
    fun `check value for the standard ASCII test string`() {
        assertEquals(0x340BC6D9L, CorosJamCrc32.compute("123456789".toByteArray()))
    }

    @Test
    fun `empty input`() {
        // JAMCRC("") == init with no final xor == 0xFFFFFFFF.
        assertEquals(0xFFFFFFFFL, CorosJamCrc32.compute(ByteArray(0)))
    }

    @Test
    fun `is the bitwise complement of the standard (zip-style) CRC-32`() {
        val data = "The quick brown fox jumps over the lazy dog".toByteArray()
        val standardCrc32 = java.util.zip.CRC32().apply { update(data) }.value
        assertEquals(standardCrc32 xor 0xFFFFFFFFL, CorosJamCrc32.compute(data))
    }
}
