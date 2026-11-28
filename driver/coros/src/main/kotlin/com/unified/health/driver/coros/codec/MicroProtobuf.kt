package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * Hand-rolled minimal protobuf wire-format codec: unsigned varints and length-delimited fields
 * only (wire types 0 and 2), which is the entire subset `BleCmdPb`/`BleCmdPayloadPb` need for
 * [CorosHrProto] (D-113/D-114: this module must not depend on `:driver:coros-proto` — see that
 * module's own `.proto` files for the authoritative, DeepSeek-verified field numbers this driver's
 * encoders/decoders are written against).
 *
 * TODO(coros-protocol): once `:driver:coros-proto` (Wire-generated from those same `.proto` files)
 * is wired into this module's dependencies, [CorosHrProto] should switch to the generated
 * `MasterSend`/`SlaveAck`/`SlaveNotify`/`HrSample` types and this file can be deleted.
 */
internal object MicroProtobuf {
    const val WIRE_TYPE_VARINT = 0
    const val WIRE_TYPE_LENGTH_DELIMITED = 2

    fun tag(fieldNumber: Int, wireType: Int): Int = (fieldNumber shl 3) or wireType
}

/** Minimal protobuf writer: varints and length-delimited fields, builder-style like [com.unified.health.core.ble.protocol.ByteWriter]. */
internal class ProtoWriter {
    private val writer = com.unified.health.core.ble.protocol.ByteWriter()

    fun varintField(fieldNumber: Int, value: Long) = apply {
        writer.u8(MicroProtobuf.tag(fieldNumber, MicroProtobuf.WIRE_TYPE_VARINT))
        writeVarint(value)
    }

    fun bytesField(fieldNumber: Int, value: ByteArray) = apply {
        writer.u8(MicroProtobuf.tag(fieldNumber, MicroProtobuf.WIRE_TYPE_LENGTH_DELIMITED))
        writeVarint(value.size.toLong())
        writer.bytes(value)
    }

    /** Wraps [body] as one length-delimited embedded-message field (used for `repeated` entries). */
    fun messageField(fieldNumber: Int, body: ByteArray) = bytesField(fieldNumber, body)

    private fun writeVarint(value: Long) {
        var remaining = value
        while (true) {
            val byte = (remaining and 0x7F).toInt()
            remaining = remaining ushr 7
            if (remaining == 0L) {
                writer.u8(byte)
                return
            }
            writer.u8(byte or 0x80)
        }
    }

    fun toByteArray(): ByteArray = writer.toByteArray()
}

/** One decoded protobuf field: its number, wire type and raw value (varint value or length-delimited bytes). */
internal class ProtoField(val number: Int, val wireType: Int, val varint: Long, val bytes: ByteArray?)

/**
 * Minimal protobuf reader. [fields] walks the whole message once; callers pick out the field
 * numbers/wire types they expect and ignore the rest (forward-compatible with unknown fields, as
 * proto3 requires).
 */
internal class ProtoReader(private val data: ByteArray) {

    fun fields(): List<ProtoField> {
        val reader = com.unified.health.core.ble.protocol.ByteReader(data)
        val result = mutableListOf<ProtoField>()
        while (reader.hasRemaining) {
            val tagByte = readVarint(reader)
            val fieldNumber = (tagByte ushr 3).toInt()
            val wireType = (tagByte and 0x7).toInt()
            when (wireType) {
                MicroProtobuf.WIRE_TYPE_VARINT -> result += ProtoField(fieldNumber, wireType, readVarint(reader), null)
                MicroProtobuf.WIRE_TYPE_LENGTH_DELIMITED -> {
                    val length = readVarint(reader)
                    if (length < 0 || length > reader.remaining) {
                        throw MalformedPayloadException("Protobuf field $fieldNumber length $length exceeds ${reader.remaining} remaining bytes")
                    }
                    result += ProtoField(fieldNumber, wireType, length, reader.bytes(length.toInt()))
                }
                else -> throw MalformedPayloadException("Unsupported protobuf wire type $wireType on field $fieldNumber")
            }
        }
        return result
    }

    private fun readVarint(reader: com.unified.health.core.ble.protocol.ByteReader): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (shift >= 64) throw MalformedPayloadException("Protobuf varint longer than 64 bits")
            val byte = reader.u8()
            result = result or ((byte.toLong() and 0x7F) shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}
