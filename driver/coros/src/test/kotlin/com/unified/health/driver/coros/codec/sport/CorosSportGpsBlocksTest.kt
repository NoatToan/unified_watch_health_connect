package com.unified.health.driver.coros.codec.sport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vectors from `D_sport_blocks.md` §9.3 (GPS types 101/102, two points each). */
class CorosSportGpsBlocksTest {

    private fun i32le(vararg values: Int): ByteArray {
        val out = ByteArray(values.size * 4)
        values.forEachIndexed { i, v ->
            out[i * 4] = (v and 0xFF).toByte()
            out[i * 4 + 1] = ((v ushr 8) and 0xFF).toByte()
            out[i * 4 + 2] = ((v ushr 16) and 0xFF).toByte()
            out[i * 4 + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun `zips latitude and longitude by index with the documented 1e7 scale`() {
        val blocks = mapOf(
            CorosSportGpsBlocks.TYPE_LATITUDE to i32le(210_278_000, 210_278_010),
            CorosSportGpsBlocks.TYPE_LONGITUDE to i32le(1_058_340_000, 1_058_340_010),
        )

        val samples = CorosSportGpsBlocks.zip(blocks)

        assertEquals(2, samples.size)
        assertEquals(21.0278, samples[0].latitude, 1e-9)
        assertEquals(105.834, samples[0].longitude, 1e-9)
        assertEquals(21.027801, samples[1].latitude, 1e-9)
        assertEquals(105.834001, samples[1].longitude, 1e-9)
    }

    @Test
    fun `altitude and speed use the 1e4 scale and time is unix seconds`() {
        val blocks = mapOf(
            CorosSportGpsBlocks.TYPE_LATITUDE to i32le(210_278_000),
            CorosSportGpsBlocks.TYPE_LONGITUDE to i32le(1_058_340_000),
            CorosSportGpsBlocks.TYPE_ALTITUDE to i32le(123_4500),
            CorosSportGpsBlocks.TYPE_SPEED to i32le(30_000),
            CorosSportGpsBlocks.TYPE_TIME to i32le(1_700_000_000),
        )

        val sample = CorosSportGpsBlocks.zip(blocks).single()

        assertEquals(123.45, sample.altitudeMeters!!, 1e-9)
        assertEquals(3.0, sample.speedMps!!, 1e-9)
        assertEquals(1_700_000_000L, sample.time!!.epochSecond)
    }

    @Test
    fun `no longitude block means no points at all`() {
        assertTrue(CorosSportGpsBlocks.zip(mapOf(CorosSportGpsBlocks.TYPE_LATITUDE to i32le(1))).isEmpty())
    }

    @Test
    fun `a missing latitude array defaults to 0, which (0,0) then rejects as invalid`() {
        val blocks = mapOf(CorosSportGpsBlocks.TYPE_LONGITUDE to i32le(0))
        assertTrue(CorosSportGpsBlocks.zip(blocks).isEmpty())
    }

    @Test
    fun `an out-of-range longitude is rejected`() {
        val blocks = mapOf(
            CorosSportGpsBlocks.TYPE_LATITUDE to i32le(0),
            CorosSportGpsBlocks.TYPE_LONGITUDE to i32le(2_000_000_000), // 200 degrees, out of range
        )
        assertTrue(CorosSportGpsBlocks.zip(blocks).isEmpty())
    }
}
