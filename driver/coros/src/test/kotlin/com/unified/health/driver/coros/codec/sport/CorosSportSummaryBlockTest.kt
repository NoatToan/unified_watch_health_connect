package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** Vector from `D_sport_blocks.md` §9.1 (run, baseLength 308, diffLength 92) — 413 bytes including the W4DataBlock header. */
class CorosSportSummaryBlockTest {

    /** Full outer-framed vector: `[type=0x80][len=406][crc16=0x2533][payload...]`. */
    private val vector = (
        "80960100003325000634015c00434f524f532050414345203300000000000000" +
            "00000000000000000000000000090024ca94270000001c40a2cf94270000001c" +
            "000800a0860100000144d61200407e0500e093040091b25a3400000014780082" +
            "0000000000d2040a00f4010100f0003200000000000000000000000000000000" +
            "0000000000000000016400000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "00555c00381800006e00f000fa00040100000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000"
        ).hexToBytes()

    @Test
    fun `parses the worked run summary vector`() {
        val payload = vector.copyOfRange(7, 7 + 406)

        val summary = CorosSportSummaryBlock.parse(payload)

        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), summary.start)
        assertEquals(Instant.ofEpochMilli(1_700_003_600_000L), summary.end)
        assertEquals(100, summary.sportType)
        assertEquals(12_345.0, summary.distanceMeters, 0.001)
        assertEquals(300, summary.activeKcal)
        assertEquals(145, summary.avgHeartRate)
        assertEquals(178, summary.maxHeartRate)
    }

    @Test
    fun `the vector's sport type maps to outdoor_run, kind run`() {
        val payload = vector.copyOfRange(7, 7 + 406)
        val summary = CorosSportSummaryBlock.parse(payload)

        assertEquals("outdoor_run", CorosSportType.canonicalName(summary.sportType))
        assertEquals(CorosSportType.KIND_RUN, CorosSportType.kindOf(summary.sportType))
    }

    @Test
    fun `round-trips through the outer W4DataBlock framing too`() {
        val scan = CorosW4BlockStream.scan(vector)

        assertEquals(1, scan.blocks.size)
        assertEquals(128, scan.blocks.single().type)
        val summary = CorosSportSummaryBlock.parse(scan.blocks.single().payload)
        assertEquals(100, summary.sportType)
    }

    @Test
    fun `end equals start plus duration when the end timestamp was not stored`() {
        // §2 fallback: "if endTimestamp == startTimestamp and sportDuration > 0, end = start + duration".
        val payload = vector.copyOfRange(7, 7 + 406).copyOf()
        // Overwrite the end-timestamp i64 field (absolute offset 48) with the start value (39).
        for (i in 0 until 8) payload[48 + i] = payload[39 + i]

        val summary = CorosSportSummaryBlock.parse(payload)

        assertEquals(summary.start.plusMillis(3_600_000L), summary.end)
    }
}
