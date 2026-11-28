package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.FieldValueType

/**
 * `FieldValue`'s "Value -> scalar" formula (`D_sport_blocks.md` §8 [V], exact Java formula from
 * `W4ActivityLibUtil.java:26-44`), made tolerant of the TS-task schema addendum: `sport_field.proto`'s
 * `FieldValue` is no longer a `oneof` (see its own KDoc), so more than one case can be simultaneously
 * present on a decoded message — spec D §8 itself: "on the wire a FieldValue carries a value oneof
 * (1-8) *and* the metadata fields 20/21/22 simultaneously". [FieldValue.data_type] (field 20) is used,
 * when present, to pick which `v_*` field is authoritative; when absent, whichever `v_*` field
 * happens to be non-null is used instead (tolerant either way, per the addendum). [FieldValue.scale]
 * (field 22) is applied only when present and `> 1` ("Apply the spec D §8 scale/unit formula only
 * when the corresponding fields are present; otherwise use the raw value") — a `FieldValue` with no
 * `scale` at all is read as the vendor's own `s <= 1` row (raw value, unscaled).
 */
internal object CorosSportFieldValues {

    /** Numeric scalar (the `s > 1`/`s <= 1` formula applied), or null for a `v_bool`/`v_string`/unrecognised `FieldValue`. */
    fun numeric(value: FieldValue): Double? {
        val scale = value.scale?.takeIf { it > 1 }
        return when (value.data_type) {
            FieldValueType.V_INT32.value -> value.v_int32?.let { scaleIntegerTruncating(it.toLong(), scale) }
            FieldValueType.V_UINT32.value -> value.v_uint32?.let { scaleIntegerTruncating(unsignedInt(it), scale) }
            FieldValueType.V_INT64.value -> value.v_int64?.let { scaleDouble(it.toDouble(), scale) }
            FieldValueType.V_UINT64.value -> value.v_uint64?.let { scaleDouble(unsignedLongToDouble(it), scale) }
            FieldValueType.V_DOUBLE.value -> value.v_double?.let { scaleDouble(it, scale) }
            FieldValueType.V_FLOAT.value -> value.v_float?.let { scaleDouble(it.toDouble(), scale) }
            else -> inferNumeric(value, scale)
        }
    }

    /** String scalar, for the rare field that carries one (e.g. a custom sport name); null otherwise. */
    fun string(value: FieldValue): String? = value.v_string

    private fun inferNumeric(value: FieldValue, scale: Int?): Double? {
        // Local vals, not `value.v_*` again: a property declared in another module (the Wire-
        // generated FieldValue, in :driver:coros-proto) cannot be smart-cast after a null check.
        val vInt32 = value.v_int32
        val vUint32 = value.v_uint32
        val vInt64 = value.v_int64
        val vUint64 = value.v_uint64
        val vDouble = value.v_double
        val vFloat = value.v_float
        return when {
            vInt32 != null -> scaleIntegerTruncating(vInt32.toLong(), scale)
            vUint32 != null -> scaleIntegerTruncating(unsignedInt(vUint32), scale)
            vInt64 != null -> scaleDouble(vInt64.toDouble(), scale)
            vUint64 != null -> scaleDouble(unsignedLongToDouble(vUint64), scale)
            vDouble != null -> scaleDouble(vDouble, scale)
            vFloat != null -> scaleDouble(vFloat.toDouble(), scale)
            else -> null
        }
    }

    /** `v_int32`/`v_uint32` with `s > 1`: *integer* division, then widened to double (§8 "integer `v/s` boxed float"). */
    private fun scaleIntegerTruncating(v: Long, scale: Int?): Double = if (scale == null) v.toDouble() else (v / scale).toDouble()

    private fun scaleDouble(v: Double, scale: Int?): Double = if (scale == null) v else v / scale

    private fun unsignedInt(v: Int): Long = v.toLong() and 0xFFFFFFFFL

    private fun unsignedLongToDouble(v: Long): Double = if (v >= 0) v.toDouble() else v.toULong().toDouble()
}
