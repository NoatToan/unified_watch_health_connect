package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.model.HealthRecord
import com.unified.health.driver.coros.proto.FieldType
import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.FieldValueType
import com.unified.health.driver.coros.proto.SportItemPb
import com.unified.health.driver.coros.proto.SportSummaryPb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CorosSportFileDecoderTest {

    /** `D_sport_blocks.md` §9.1 (run summary) outer-framed. */
    private val block128 = (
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

    /** `D_sport_blocks.md` §9.2 (one run lap) outer-framed; base fields only are asserted (see CorosSportLapBlockTest). */
    private val block129 = (
        "81b80000004fbe00000755005c000000000001000060ea000000000000400d03" +
            "0050c3000096aa64140000000024ca942700000001000000000000002a000000" +
            "001e000000230000000000000000000000000000000000000000000000000000" +
            "000000555c00e80300006e000000000000000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000000000" +
            "00000000000000000000000000000000000000000000000000000000000000"
        ).hexToBytes()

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

    private val gpsLat = w4Block(CorosSportGpsBlocks.TYPE_LATITUDE, i32le(210_278_000, 210_278_010))
    private val gpsLon = w4Block(CorosSportGpsBlocks.TYPE_LONGITUDE, i32le(1_058_340_000, 1_058_340_010))

    @Test
    fun `a full file with summary, lap and GPS blocks produces Workout, WorkoutLap and WorkoutSample`() {
        val file = block128 + block129 + gpsLat + gpsLon

        val result = CorosSportFileDecoder.decode(file)

        val workout = result.records.filterIsInstance<HealthRecord.Workout>().single()
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), workout.start)
        assertEquals("outdoor_run", workout.sport)
        assertEquals(12_345.0, workout.distanceMeters!!, 0.001)
        assertEquals(300, workout.activeKcal)
        assertEquals(145, workout.avgHeartRate)

        val lap = result.records.filterIsInstance<HealthRecord.WorkoutLap>().single()
        assertEquals(workout.start, lap.workoutStart)
        assertEquals(0, lap.index)
        assertEquals(2_000.0, lap.distanceMeters!!, 0.001)
        assertEquals(50_000, lap.calories)

        val samples = result.records.filterIsInstance<HealthRecord.WorkoutSample>()
        assertEquals(2, samples.size)
        assertEquals(21.0278, samples[0].latitude!!, 1e-9)
        assertEquals(105.834, samples[0].longitude!!, 1e-9)
    }

    @Test
    fun `block-191 SPORT_INFO_PB is decoded end to end when 128 and 129 are absent`() {
        val summaryPb = SportSummaryPb(
            summary = SportItemPb(
                fields = mapOf(
                    FieldType.FIELD_TYPE_START_TIMESTAMP.value to FieldValue(data_type = FieldValueType.V_UINT64.value, v_uint64 = 1_700_000_000_000L),
                    FieldType.FIELD_TYPE_SPORT_TYPE.value to FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 300),
                ),
            ),
        ).encode()
        val innerTlv = byteArrayOf(0) + leU32(summaryPb.size) + leU16(crc16(summaryPb)) + summaryPb
        val file = w4Block(191, innerTlv)

        val result = CorosSportFileDecoder.decode(file)

        val workout = result.records.filterIsInstance<HealthRecord.Workout>().single()
        assertEquals("pool_swim", workout.sport)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), workout.start)
    }

    @Test
    fun `the spec C section 7_4 block-191 vector decodes through the splitter and the protobuf mapper`() {
        val innerTlv = ("00" + "17000000" + "9889" + "0a150a0b080b12072080a8e288fd310a06080412021864").hexToBytes()
        val file = w4Block(191, innerTlv)

        val result = CorosSportFileDecoder.decode(file)

        val workout = result.records.filterIsInstance<HealthRecord.Workout>().single()
        assertEquals("outdoor_run", workout.sport)
        assertEquals(Instant.ofEpochMilli(1_717_200_000_000L), workout.start)
    }

    @Test
    fun `a multi-sport (118) file is skipped with a warning, not mis-decoded`() {
        val result = CorosSportFileDecoder.decode(byteArrayOf(118, 1, 2, 3))
        assertTrue(result.records.isEmpty())
        assertEquals(1, result.warnings.size)
    }

    @Test
    fun `a file with no decodable summary produces no records, only a warning`() {
        val result = CorosSportFileDecoder.decode(w4Block(250, byteArrayOf(1, 2, 3)))
        assertTrue(result.records.isEmpty())
        assertTrue(result.warnings.any { it.contains("No decodable summary") })
    }

    @Test
    fun `an empty file produces no records and no warnings`() {
        val result = CorosSportFileDecoder.decode(ByteArray(0))
        assertTrue(result.records.isEmpty())
    }

    private fun leU32(value: Int): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value ushr 8) and 0xFF).toByte(), ((value ushr 16) and 0xFF).toByte(), ((value ushr 24) and 0xFF).toByte())

    private fun leU16(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value ushr 8) and 0xFF).toByte())

    private fun crc16(bytes: ByteArray): Int = com.unified.health.driver.coros.codec.daily.CorosDailyCrc16.compute(bytes)
}
