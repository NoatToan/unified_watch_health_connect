package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.ble.protocol.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDailyRecordScannerTest {

    @Test
    fun `spec C section 7 1 vector decodes to exactly three records consuming the whole blob`() {
        val blob = ("ef03a55a00000178563412000000c1839100000a97131c000073008095534800" +
            "d10503000a97131c462d374e1821020000000000000000000000000000").hexToBytes()
        assertEquals(61, blob.size)

        val result = CorosDailyRecordScanner.scan(blob)

        assertTrue("no warnings expected: ${result.warnings}", result.warnings.isEmpty())
        assertEquals(3, result.records.size)
        assertEquals(0, result.records[0].tag)
        assertEquals("000a97131c0000".hexToBytes().toList(), result.records[0].payload.toList())
        assertEquals(1, result.records[1].tag)
        assertEquals("8095534800".hexToBytes().toList(), result.records[1].payload.toList())
        assertEquals(8, result.records[2].tag)
        assertEquals(
            "03000a97131c462d374e1821020000000000000000000000000000".hexToBytes().toList(),
            result.records[2].payload.toList(),
        )
    }

    @Test
    fun `spec C section 7 1 whole blob CRC uses a zero seed`() {
        val blob = ("ef03a55a00000178563412000000c1839100000a97131c000073008095534800" +
            "d10503000a97131c462d374e1821020000000000000000000000000000").hexToBytes()
        val expected = CorosDailyCrc16.compute(blob, init = CorosDailyCrc16.WHOLE_BLOB_INIT)
        assertEquals(expected, CorosDailyRecordScanner.scan(blob).blobCrc16)
    }

    @Test
    fun `fitness exercise vector from spec C section 7 2 decodes after a block header`() {
        val blob = CorosDailyTestBlobs.blockHeader(unitCount = 1) + ("d500" + "8095538595535ae001c02b").hexToBytes()
        val result = CorosDailyRecordScanner.scan(blob)
        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.records.size)
        assertEquals(2, result.records[0].tag)
        assertEquals("8095538595535ae001c02b".hexToBytes().toList(), result.records[0].payload.toList())
    }

    @Test
    fun `ppg hrv vector from spec C section 7 3 decodes after a block header`() {
        val blob = CorosDailyTestBlobs.blockHeader(unitCount = 1) +
            ("6109" + "01" + "000a97131c53010000e015641f001e00dc000000a00000001801000024000000000000").hexToBytes()
        val result = CorosDailyRecordScanner.scan(blob)
        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.records.size)
        assertEquals(8, result.records[0].tag)
        assertEquals(36, result.records[0].payload.size)
    }

    @Test
    fun `a compact v1 record decodes correctly even though no official vector uses it`() {
        val hrmPayload = byteArrayOf(0x80.toByte(), 0x95.toByte(), 0x53, 72, 0)
        val blob = CorosDailyTestBlobs.blockHeader(unitCount = 1) + CorosDailyTestBlobs.compactV1Record(tag = 1, payload = hrmPayload)
        val result = CorosDailyRecordScanner.scan(blob)
        assertTrue(result.warnings.isEmpty())
        assertEquals(1, result.records.size)
        assertEquals(1, result.records[0].tag)
        assertEquals(hrmPayload.toList(), result.records[0].payload.toList())
    }

    @Test
    fun `garbage bytes before the first header are skipped and coalesced into one warning`() {
        val garbage = byteArrayOf(1, 2, 3, 4, 5)
        val timePayload = ByteArray(CorosFitnessTime.SIZE)
        val blob = garbage + CorosDailyTestBlobs.blockHeader(1) + CorosDailyTestBlobs.mainV1Record(0, timePayload)

        val result = CorosDailyRecordScanner.scan(blob)

        assertEquals(1, result.records.size)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("Skipped 5"))
    }

    @Test
    fun `a block header with a bad CRC is rejected and the scan resynchronizes on the next header`() {
        val corrupted = CorosDailyTestBlobs.blockHeader(1).also { it[13] = (it[13].toInt() xor 0xFF).toByte() }
        val timePayload = ByteArray(CorosFitnessTime.SIZE)
        val blob = corrupted + CorosDailyTestBlobs.blockHeader(1) + CorosDailyTestBlobs.mainV1Record(0, timePayload)

        val result = CorosDailyRecordScanner.scan(blob)

        assertEquals(1, result.records.size)
        assertEquals(0, result.records[0].tag)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("Skipped 16"))
    }

    @Test
    fun `a record declaring a length past the end of the blob stops the scan with a warning`() {
        val rhmPayload = ByteArray(27) // subtype byte + 26-byte DailyRhm struct, all zero is fine for framing
        val fullRecord = CorosDailyTestBlobs.mainV1Record(tag = 8, payload = rhmPayload)
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(0, ByteArray(CorosFitnessTime.SIZE)) +
            CorosDailyTestBlobs.mainV1Record(1, ByteArray(CorosFitnessHrm.SIZE)) +
            fullRecord.copyOf(fullRecord.size - 15) // truncate: header declares more than remains

        val result = CorosDailyRecordScanner.scan(blob)

        assertEquals(2, result.records.size) // the two earlier, complete records are still returned
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("exceeding"))
        assertTrue(result.warnings[0], result.warnings[0].contains("stopping scan"))
    }

    @Test
    fun `a blob with no valid v2 header anywhere decodes to zero records and one warning`() {
        val blob = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val result = CorosDailyRecordScanner.scan(blob)
        assertEquals(0, result.records.size)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("Skipped 8"))
    }

    @Test
    fun `an empty blob decodes to zero records and no warnings`() {
        val result = CorosDailyRecordScanner.scan(ByteArray(0))
        assertTrue(result.records.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }
}
