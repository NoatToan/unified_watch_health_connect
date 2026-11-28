package com.unified.health.driver.coros.codec.daily

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CorosDailyBitFieldTest {

    @Test
    fun `byte aligned fields read like plain little endian integers`() {
        val data = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        assertEquals(0x12L, data.bitsLE(0, 8))
        assertEquals(0x3412L, data.bitsLE(0, 16))
        assertEquals(0x78563412L, data.bitsLE(0, 32))
    }

    @Test
    fun `fields crossing a byte boundary match the fitness exercise vector`() {
        // spec C §7.2: payload 80 95 53 85 95 53 5a e0 01 c0 2b
        val payload = byteArrayOf(
            0x80.toByte(), 0x95.toByte(), 0x53, 0x85.toByte(), 0x95.toByte(), 0x53, 0x5a, 0xe0.toByte(), 0x01, 0xc0.toByte(), 0x2b,
        )
        assertEquals(0x539580L, payload.bitsLE(0, 24))
        assertEquals(0x539585L, payload.bitsLE(24, 24))
        assertEquals(90L, payload.bitsLE(48, 10))
        assertEquals(120L, payload.bitsLE(58, 18))
        assertEquals(700L, payload.bitsLE(76, 12))
    }

    @Test
    fun `a 32 bit field spanning five bytes matches the ppg hrv vector`() {
        // spec C §7.3 bitstream (ppg_hrv payload from byte 5 on); rmssd = 42 at bit offset 3, width 32.
        val bitstream = byteArrayOf(
            0x53, 0x01, 0x00, 0x00, 0xe0.toByte(), 0x15, 0x64, 0x1f, 0x00, 0x1e, 0x00, 0xdc.toByte(),
            0x00, 0x00, 0x00, 0xa0.toByte(), 0x00, 0x00, 0x00, 0x01, 0x80.toByte(), 0x10, 0x00, 0x00,
            0x24, 0x00, 0x00, 0x00, 0x00, 0x00,
        )
        assertEquals(3L, bitstream.bitsLE(0, 3))
        assertEquals(42L, bitstream.bitsLE(3, 32))
        assertEquals(55L, bitstream.bitsLE(90, 32))
    }

    @Test
    fun `reading past the end zero pads instead of throwing`() {
        val data = byteArrayOf(0xFF.toByte())
        assertEquals(0xFFL, data.bitsLE(0, 16))
        assertEquals(0x00L, data.bitsLE(8, 8))
    }

    @Test
    fun `width above 32 bits is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { byteArrayOf(0).bitsLE(0, 33) }
    }
}
