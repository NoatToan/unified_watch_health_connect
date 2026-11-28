package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosSportInfoPbSplitterTest {

    @Test
    fun `spec C section 7 4 vector splits into one summary record`() {
        val blockPayload = ("00" + "17000000" + "9889" + "0a150a0b080b12072080a8e288fd310a06080412021864").hexToBytes()

        val result = CorosSportInfoPbSplitter.split(blockPayload)

        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.records.size)
        assertEquals(0, result.records[0].recordType)
        assertEquals(23, result.records[0].payload.size)
        assertEquals(
            "0a150a0b080b12072080a8e288fd310a06080412021864".hexToBytes().toList(),
            result.records[0].payload.toList(),
        )
    }

    @Test
    fun `a bad CRC skips only that record and scanning continues`() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val goodCrc = CorosDailyCrc16.compute(payload)
        val badRecord = byteArrayOf(0) + u32le(4) + u16le(goodCrc xor 0xFFFF) + payload
        val goodRecord = byteArrayOf(1) + u32le(4) + u16le(CorosDailyCrc16.compute(payload)) + payload
        val blockPayload = badRecord + goodRecord

        val result = CorosSportInfoPbSplitter.split(blockPayload)

        assertEquals(1, result.records.size)
        assertEquals(1, result.records[0].recordType)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("CRC error"))
    }

    @Test
    fun `a zero length record is dropped but scanning continues`() {
        val payload = byteArrayOf(9, 9)
        val zeroLengthRecord = byteArrayOf(2) + u32le(0) + u16le(0)
        val goodRecord = byteArrayOf(3) + u32le(2) + u16le(CorosDailyCrc16.compute(payload)) + payload

        val result = CorosSportInfoPbSplitter.split(zeroLengthRecord + goodRecord)

        assertEquals(1, result.records.size)
        assertEquals(3, result.records[0].recordType)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("dropped"))
    }

    @Test
    fun `a declared length past the end of the payload stops the scan`() {
        val truncated = byteArrayOf(0) + u32le(100) + u16le(0x1234) + byteArrayOf(1, 2, 3)

        val result = CorosSportInfoPbSplitter.split(truncated)

        assertTrue(result.records.isEmpty())
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("length error"))
    }

    @Test
    fun `an empty payload splits into no records`() {
        val result = CorosSportInfoPbSplitter.split(ByteArray(0))
        assertTrue(result.records.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }

    private fun u32le(value: Long): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(), ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte())

    private fun u16le(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
}
