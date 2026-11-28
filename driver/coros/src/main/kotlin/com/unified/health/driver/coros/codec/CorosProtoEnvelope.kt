package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * Disambiguates cmd 204's outer envelope. `SlaveAck` and `SlaveNotify`
 * (`:driver:coros-proto`'s `command_envelope.proto`) are structurally identical on the wire: both
 * declare a single `repeated <EmbeddedType> field = 1`, so a generated `ADAPTER.decode` cannot tell
 * them apart by shape alone. Picking the wrong one is not merely cosmetic: `SlaveAckCmd.protocol_ret`
 * (field 2) is a varint, `SlaveNotifyCmd.extra_data` (field 2) is length-delimited, and decoding one
 * shape's bytes with the other's adapter can silently misread field 2's bytes as the wrong kind of
 * value (Wire does not reject a wire-type mismatch for every field the way it does for a genuinely
 * truncated length-delimited value) — so the right message type must be chosen *before* handing the
 * bytes to a generated adapter, not after.
 *
 * This walks just enough of the wire format by hand to pick the right adapter — never a full
 * decoder: it reads field 1's repeated length-delimited entries generically (identical for both
 * message shapes) and peeks field 2's wire type inside the first entry. Everything else keeps going
 * through the Wire-generated `SlaveAckCmd`/`SlaveNotifyCmd` adapters once the right one is chosen
 * (see [com.unified.health.driver.coros.CorosLiveHeartRate]).
 */
internal object CorosProtoEnvelope {
    private const val WIRE_TYPE_VARINT = 0
    private const val WIRE_TYPE_LENGTH_DELIMITED = 2
    private const val FIELD_1 = 1
    private const val FIELD_2 = 2
    private const val FIELD_3 = 3

    /** Every length-delimited field-1 entry's raw bytes, in order (field 1 is `repeated` in both `SlaveAck`/`SlaveNotify`). */
    fun repeatedField1Entries(payload: ByteArray): List<ByteArray> {
        val reader = ByteReader(payload)
        val entries = mutableListOf<ByteArray>()
        while (reader.hasRemaining) {
            val (fieldNumber, wireType) = readTag(reader)
            when (wireType) {
                WIRE_TYPE_LENGTH_DELIMITED -> {
                    val bytes = reader.bytes(readVarint(reader).toInt())
                    if (fieldNumber == FIELD_1) entries += bytes
                }
                WIRE_TYPE_VARINT -> readVarint(reader)
                else -> throw MalformedPayloadException("Unsupported wire type $wireType in COROS envelope field $fieldNumber")
            }
        }
        return entries
    }

    /**
     * True when [entry] looks like a `SlaveAckCmd` (`cmd`=1 varint, `protocol_ret`=2 varint,
     * `extra_data`=3 bytes) rather than a `SlaveNotifyCmd` (`cmd`=1 varint, `extra_data`=2 bytes).
     *
     * Field 2's wire type alone is not reliable: proto3 omits a scalar field from the wire entirely
     * when it equals its zero value, so an ack with `protocol_ret == 0` (the failure/refused case —
     * exercised by [com.unified.health.driver.coros.CorosSessionTest]'s refused-broadcast test)
     * carries **no field 2 at all**, indistinguishable by field 2 alone from a notify item whose
     * `extra_data` also happens to be absent. Field 3 only ever exists on an ack item, so its
     * presence (in any encoding) is the strongest signal; field 2's wire type is the tie-breaker; a
     * fully degenerate entry (neither field 2 nor field 3 present, i.e. just `cmd`) defaults to ack,
     * matching the common "simple failure ack" shape — a notify with no `extra_data` at all carries
     * no usable payload and does not occur in practice.
     */
    fun looksLikeAckItem(entry: ByteArray): Boolean {
        val reader = ByteReader(entry)
        var field2IsVarint: Boolean? = null
        while (reader.hasRemaining) {
            val (fieldNumber, wireType) = readTag(reader)
            if (fieldNumber == FIELD_3) return true
            if (fieldNumber == FIELD_2) field2IsVarint = wireType == WIRE_TYPE_VARINT
            when (wireType) {
                WIRE_TYPE_VARINT -> readVarint(reader)
                WIRE_TYPE_LENGTH_DELIMITED -> reader.skip(readVarint(reader).toInt())
                else -> throw MalformedPayloadException("Unsupported wire type $wireType in COROS envelope item field $fieldNumber")
            }
        }
        return field2IsVarint ?: true
    }

    private fun readTag(reader: ByteReader): Pair<Int, Int> {
        val tag = readVarint(reader)
        return (tag ushr 3).toInt() to (tag and 0x7).toInt()
    }

    private fun readVarint(reader: ByteReader): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (shift >= 64) throw MalformedPayloadException("COROS envelope varint longer than 64 bits")
            val byte = reader.u8()
            result = result or ((byte.toLong() and 0x7F) shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}
