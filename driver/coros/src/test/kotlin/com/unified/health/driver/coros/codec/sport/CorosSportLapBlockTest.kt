package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

/**
 * Vector from `D_sport_blocks.md` §9.2 (one run lap) — 191 bytes including the W4DataBlock header.
 * Its base fields (recordUtc/duration/pause/distance/calories/HR/elevGain/descent) are confirmed
 * correct; its run-trailer bytes are **not** (see [CorosSportLapBlock]'s class KDoc) — cadence is
 * tested separately below with a hand-built trailer, cited against the DeepSeek re-read.
 */
class CorosSportLapBlockTest {

    private val vector = (
        "81b80000004fbe00000755005c000000000001000060ea000000000000400d03" +
            "0050c3000096aa64140000000024ca942700000001000000000000002a000000" +
            "001e000000230000000000000000000000000000000000000000000000000000" +
            "000000555c00e80300006e000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "00000000000000000000000000000000000000000000000000000000000000"
        ).hexToBytes()

    @Test
    fun `parses the worked lap vector's base fields`() {
        val payload = vector.copyOfRange(7, 7 + 184)

        val lap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_BIKE) // kind irrelevant to base fields

        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), lap.end)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L - 600_000L), lap.start)
        assertEquals(2_000.0, lap.distanceMeters, 0.001)
        assertEquals(50_000, lap.calories)
        assertEquals(150, lap.avgHeartRate)
        assertEquals(170, lap.maxHeartRate)
        assertEquals(30.0, lap.ascentMeters)
        assertEquals(35.0, lap.descentMeters)
    }

    @Test
    fun `ascent and descent come from the base fields regardless of kind`() {
        val payload = vector.copyOfRange(7, 7 + 184)
        val runLap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_RUN)
        val bikeLap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_BIKE)
        assertEquals(runLap.ascentMeters, bikeLap.ascentMeters)
        assertEquals(runLap.descentMeters, bikeLap.descentMeters)
    }

    /**
     * Hand-built trailer, per the DeepSeek re-read of `ItemNewLapInfoPackage.unpackRun`
     * (`rea-output/coros/spec/qa/ts_block129_trailer.log`): relative to the trailer start (record offset 92),
     * `+0 i32 step`, `+4 u16 avgStepLen`, `+6 u8 avgCadence`, `+7 u8 maxCadence`.
     */
    private fun vectorWithTrailer(step: Int, avgStepLen: Int, avgCadence: Int, maxCadence: Int): ByteArray {
        val base = vector.copyOfRange(7, 7 + 184).copyOf(100) // pad out to cover the whole trailer region.
        val trailer = ByteWriter(8).u32le(step.toLong()).u16le(avgStepLen).u8(avgCadence).u8(maxCadence).toByteArray()
        trailer.copyInto(base, 92)
        return base
    }

    @Test
    fun `avgCadence and maxCadence are read from the corrected run-trailer offsets`() {
        val payload = vectorWithTrailer(step = 1000, avgStepLen = 110, avgCadence = 85, maxCadence = 92)

        val lap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_RUN)

        assertEquals(85, lap.avgCadence)
        assertEquals(92, lap.maxCadence)
    }

    @Test
    fun `cadence stays null for a non-run kind even when the trailer bytes are present`() {
        val payload = vectorWithTrailer(step = 1000, avgStepLen = 110, avgCadence = 85, maxCadence = 92)

        val lap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_BIKE)

        assertNull(lap.avgCadence)
        assertNull(lap.maxCadence)
    }

    @Test
    fun `cadence stays null when the block is too short to carry a trailer at all`() {
        val payload = vector.copyOfRange(7, 7 + 70) // long enough for the base fields, ends well before offset 92.

        val lap = CorosSportLapBlock.parse(payload, kind = CorosSportType.KIND_RUN)

        assertNull(lap.avgCadence)
        assertNull(lap.maxCadence)
    }

    @Test
    fun `a block shorter than the base region is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosSportLapBlock.parse(ByteArray(10), CorosSportType.KIND_RUN) }
    }
}
