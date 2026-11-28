package com.unified.health.driver.coros.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Round-trip tests for `sport_field.proto`.
 */
class SportFieldTest {

    @Test
    fun `FieldValue round-trips every oneof case`() {
        val cases = listOf(
            FieldValue(v_int32 = -7),
            FieldValue(v_int64 = -7_000_000_000L),
            FieldValue(v_uint32 = 142),
            FieldValue(v_uint64 = 9_000_000_000L),
            FieldValue(v_double = 42.195),
            FieldValue(v_float = 3.5f),
            FieldValue(v_bool = true),
            FieldValue(v_string = "COROS PACE 3"),
            FieldValue(data_type = FieldValueType.V_DOUBLE.value),
            FieldValue(unit_type = UnitType.UNIT_TYPE_KM.value),
            FieldValue(scale = 100),
        )
        for (original in cases) {
            assertEquals(original, FieldValue.ADAPTER.decode(original.encode()))
        }
    }

    @Test
    fun `FieldValue leaves every other oneof case null`() {
        val value = FieldValue(v_uint32 = 142)
        assertEquals(142, value.v_uint32)
        assertNull(value.v_int32)
        assertNull(value.v_double)
        assertNull(value.v_string)
        assertNull(value.data_type)
    }

    @Test
    fun `SportItemPb round-trips a FieldType-keyed map of fields`() {
        val original = SportItemPb(
            fields = mapOf(
                FieldType.FIELD_TYPE_AVG_HEARTRATE.value to FieldValue(v_uint32 = 142),
                FieldType.FIELD_TYPE_DISTANCE.value to FieldValue(v_double = 5_000.0),
                FieldType.FIELD_TYPE_SPORT_TYPE.value to FieldValue(v_uint32 = 8),
            ),
        )
        val decoded = SportItemPb.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(3, decoded.fields.size)
        assertEquals(142, decoded.fields.getValue(FieldType.FIELD_TYPE_AVG_HEARTRATE.value).v_uint32)
    }

    @Test
    fun `SportSummaryPb round-trips a single summary item`() {
        val original = SportSummaryPb(
            summary = SportItemPb(fields = mapOf(FieldType.FIELD_TYPE_CALORIES.value to FieldValue(v_uint32 = 512))),
        )
        assertEquals(original, SportSummaryPb.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `SportLapPb round-trips a repeated list of laps`() {
        val original = SportLapPb(
            lap = listOf(
                SportItemPb(fields = mapOf(FieldType.FIELD_TYPE_LAP_INDEX.value to FieldValue(v_uint32 = 0))),
                SportItemPb(fields = mapOf(FieldType.FIELD_TYPE_LAP_INDEX.value to FieldValue(v_uint32 = 1))),
            ),
        )
        val decoded = SportLapPb.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(2, decoded.lap.size)
    }

    @Test
    fun `FieldType carries every one of the 132 recovered values`() {
        assertEquals(132, FieldType.entries.size)
        assertEquals(0, FieldType.FIELD_TYPE_SPORT_MODE.value)
        assertEquals(11, FieldType.FIELD_TYPE_START_TIMESTAMP.value)
        assertEquals(116, FieldType.FIELD_TYPE_DISTANCE.value)
        assertEquals(126, FieldType.FIELD_TYPE_AVG_HEARTRATE.value)
        assertEquals(214, FieldType.FIELD_TYPE_SUMMARY_FASTEST_1852M.value)
    }

    @Test
    fun `UnitType and FieldValueType carry their recovered values`() {
        assertEquals(9, UnitType.entries.size)
        assertEquals(6, UnitType.UNIT_TYPE_KM.value)
        assertEquals(10, FieldValueType.entries.size)
        assertEquals(9, FieldValueType.V_STRING.value) // deliberately not contiguous with V_BOOL=7
    }
}
