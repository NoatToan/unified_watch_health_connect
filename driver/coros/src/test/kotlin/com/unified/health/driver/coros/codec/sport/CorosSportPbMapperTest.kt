package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.driver.coros.proto.FieldType
import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.FieldValueType
import com.unified.health.driver.coros.proto.SportItemPb
import com.unified.health.driver.coros.proto.SportLapPb
import com.unified.health.driver.coros.proto.SportSummaryPb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CorosSportPbMapperTest {

    private fun uint32(v: Int) = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = v)
    private fun uint64(v: Long) = FieldValue(data_type = FieldValueType.V_UINT64.value, v_uint64 = v)
    private fun double(v: Double) = FieldValue(data_type = FieldValueType.V_DOUBLE.value, v_double = v)

    /** The exact payload from `C_daily_native.md` §7.4 / `CorosSportInfoPbSplitterTest`'s vector. */
    @Test
    fun `maps the spec C section 7_4 SportSummaryPb vector (start_timestamp, sport_type)`() {
        val bytes = "0a150a0b080b12072080a8e288fd310a06080412021864".hexToBytes()
        val pb = SportSummaryPb.ADAPTER.decode(bytes)

        val summary = CorosSportPbMapper.summary(pb)!!

        assertEquals(Instant.ofEpochMilli(1_717_200_000_000L), summary.start)
        assertEquals(100, summary.sportType)
    }

    @Test
    fun `maps a full summary with distance, calories and heart rate`() {
        val pb = SportSummaryPb(
            summary = SportItemPb(
                fields = mapOf(
                    FieldType.FIELD_TYPE_START_TIMESTAMP.value to uint64(1_700_000_000_000L),
                    FieldType.FIELD_TYPE_END_TIMESTAMP.value to uint64(1_700_003_600_000L),
                    FieldType.FIELD_TYPE_SPORT_TYPE.value to uint32(100),
                    FieldType.FIELD_TYPE_DISTANCE.value to double(5_000.0),
                    FieldType.FIELD_TYPE_CALORIES.value to uint32(300),
                    FieldType.FIELD_TYPE_AVG_HEARTRATE.value to uint32(145),
                    FieldType.FIELD_TYPE_MAX_HEARTRATE.value to uint32(178),
                ),
            ),
        )

        val summary = CorosSportPbMapper.summary(pb)!!

        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), summary.start)
        assertEquals(Instant.ofEpochMilli(1_700_003_600_000L), summary.end)
        assertEquals(5_000.0, summary.distanceMeters, 0.001)
        assertEquals(300, summary.activeKcal)
        assertEquals(145, summary.avgHeartRate)
        assertEquals(178, summary.maxHeartRate)
    }

    @Test
    fun `end falls back to start when end_timestamp is absent`() {
        val pb = SportSummaryPb(summary = SportItemPb(fields = mapOf(FieldType.FIELD_TYPE_START_TIMESTAMP.value to uint64(1_700_000_000_000L))))
        val summary = CorosSportPbMapper.summary(pb)!!
        assertEquals(summary.start, summary.end)
    }

    @Test
    fun `a SportSummaryPb with no summary item at all is null`() {
        assertNull(CorosSportPbMapper.summary(SportSummaryPb()))
    }

    @Test
    fun `laps map utc_ms, duration and pause into start-end`() {
        val lapPb = SportLapPb(
            lap = listOf(
                SportItemPb(
                    fields = mapOf(
                        FieldType.FIELD_TYPE_UTC_MS.value to uint64(1_700_000_600_000L),
                        FieldType.FIELD_TYPE_DURATION_MS.value to uint64(600_000L),
                    ),
                ),
            ),
        )

        val laps = CorosSportPbMapper.laps(lapPb)

        assertEquals(1, laps.size)
        assertEquals(Instant.ofEpochMilli(1_700_000_600_000L), laps[0].end)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000L), laps[0].start)
    }

    @Test
    fun `a lap with no utc_ms is dropped`() {
        val lapPb = SportLapPb(lap = listOf(SportItemPb(fields = emptyMap())))
        assertTrue(CorosSportPbMapper.laps(lapPb).isEmpty())
    }
}
