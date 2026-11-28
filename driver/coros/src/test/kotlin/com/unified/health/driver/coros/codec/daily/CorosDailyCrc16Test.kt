package com.unified.health.driver.coros.codec.daily

import org.junit.Assert.assertEquals
import org.junit.Test

class CorosDailyCrc16Test {

    @Test
    fun `check value matches CRC16 CCITT FALSE`() {
        assertEquals(0x29B1, CorosDailyCrc16.compute("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `whole blob seed of zero differs from the CCITT FALSE seed`() {
        val data = "123456789".toByteArray(Charsets.US_ASCII)
        val withZeroInit = CorosDailyCrc16.compute(data, init = CorosDailyCrc16.WHOLE_BLOB_INIT)
        assertEquals(0x31C3, withZeroInit)
    }

    @Test
    fun `block header sub header vector from spec C section 7 1`() {
        // sub-header bytes from the §7.1 test vector, CRC over the first 12 bytes should be 0x83C1.
        val sub = byteArrayOf(
            0xA5.toByte(), 0x5A, 0x00, 0x00, 0x01, 0x78, 0x56, 0x34, 0x12, 0x00, 0x00, 0x00, 0xC1.toByte(), 0x83.toByte(),
        )
        assertEquals(0x83C1, CorosDailyCrc16.compute(sub, length = 12))
    }

    @Test
    fun `offset and length restrict the computed range`() {
        val data = byteArrayOf(0x00, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x00)
        assertEquals(0x29B1, CorosDailyCrc16.compute(data, offset = 1, length = 9))
    }
}
