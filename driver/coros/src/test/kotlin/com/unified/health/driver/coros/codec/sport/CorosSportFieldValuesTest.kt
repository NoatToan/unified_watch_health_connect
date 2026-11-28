package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.FieldValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CorosSportFieldValuesTest {

    @Test
    fun `v_uint32 with s less than or equal 1 is the raw value`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 100)
        assertEquals(100.0, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }

    @Test
    fun `v_uint32 with s greater than 1 is integer division, per the exact Java formula`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 42_195_000, scale = 1_000)
        // 42195000 / 1000 = 42195 (integer division, no remainder here, but the formula is integer
        // regardless): spec D §8 "integer v/s boxed float" for v_uint32/v_int32.
        assertEquals(42_195.0, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }

    @Test
    fun `v_uint32 integer division truncates, unlike a double division`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 7, scale = 2)
        assertEquals(3.0, CorosSportFieldValues.numeric(value)!!, 1e-9) // 7/2 = 3 (int), not 3.5
    }

    @Test
    fun `v_uint64 with s greater than 1 divides as a double`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT64.value, v_uint64 = 1_700_000_000_123L, scale = 1_000)
        assertEquals(1_700_000_000.123, CorosSportFieldValues.numeric(value)!!, 1e-6)
    }

    @Test
    fun `a scale of 1 counts as s less than or equal 1 (unscaled)`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 55, scale = 1)
        assertEquals(55.0, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }

    @Test
    fun `no scale field at all is the raw value, per the addendum`() {
        val value = FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 55)
        assertEquals(55.0, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }

    @Test
    fun `data_type absent falls back to whichever v_ field is set`() {
        val value = FieldValue(v_double = 3.5)
        assertEquals(3.5, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }

    @Test
    fun `v_bool and v_string produce no numeric value`() {
        assertNull(CorosSportFieldValues.numeric(FieldValue(data_type = FieldValueType.V_BOOL.value, v_bool = true)))
        assertNull(CorosSportFieldValues.numeric(FieldValue(data_type = FieldValueType.V_STRING.value, v_string = "x")))
    }

    @Test
    fun `string() reads v_string directly`() {
        assertEquals("COROS PACE 3", CorosSportFieldValues.string(FieldValue(v_string = "COROS PACE 3")))
    }

    /**
     * The addendum's central scenario: a value and `scale` both present on the same decoded
     * `FieldValue` (possible now that it is not a oneof, see its own KDoc) is applied correctly
     * rather than one of the two being silently dropped.
     */
    @Test
    fun `a FieldValue carrying both v_int32 and scale applies the formula, not raw-value fallback`() {
        val value = FieldValue(data_type = FieldValueType.V_INT32.value, v_int32 = 100, scale = 10)
        assertEquals(10.0, CorosSportFieldValues.numeric(value)!!, 1e-9)
    }
}
