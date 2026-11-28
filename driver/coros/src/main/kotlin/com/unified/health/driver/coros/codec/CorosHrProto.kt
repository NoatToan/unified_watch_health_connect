package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * Encode/decode for the outer generic-master-command protobuf envelope (cmd 204) and the live-HR
 * inner messages (inner cmd 205), per `driver/coros-proto`'s `.proto` files (field numbers
 * DeepSeek-verified against the decompiled `FileDescriptorProto` bytes, see those files' headers)
 * and the worked byte examples in `A_connection_transport.md` §5.3/§7.
 *
 * TODO(coros-protocol): this is a hand-rolled minimal encoder/decoder so this module does not have
 * to depend on the in-progress `:driver:coros-proto` (Wire) module; switch to the generated types
 * once that module is wired in (tracked for the TS task).
 */
internal object CorosHrProto {

    /** `BleCmdDefPb.CmdE.HRM_BROADCAST`: inner command id carried inside cmd 204's MasterSend/SlaveAck/SlaveNotify. */
    const val HRM_BROADCAST_CMD = 205

    /** `SlaveAckCmd.protocol_ret == 1` means success, same convention as every other COROS command. */
    const val PROTOCOL_RET_SUCCESS = 1

    /**
     * `MasterSend{send_list=[{cmd, extra_data}]}` — the cmd 204 outer envelope the phone writes.
     * [extraData] is the already-encoded inner message (e.g. [encodeHrmBroadcastSwitch]).
     */
    fun encodeMasterSend(cmd: Int, extraData: ByteArray): ByteArray {
        val inner = ProtoWriter().varintField(1, cmd.toLong()).bytesField(2, extraData).toByteArray()
        return ProtoWriter().messageField(1, inner).toByteArray()
    }

    /**
     * `HrmBroadcastSwitch{onoff, sport_start_utc}`. `sportStartUtc` is omitted from the wire when 0,
     * matching the worked example (`HrmBroadcastSwitch{onoff:1}` encodes as just `08 01`, 2 bytes —
     * a proto3 encoder does not emit a singular field at its default value).
     */
    fun encodeHrmBroadcastSwitch(onoff: Int, sportStartUtc: Long = 0L): ByteArray {
        val writer = ProtoWriter().varintField(1, onoff.toLong())
        if (sportStartUtc != 0L) writer.varintField(2, sportStartUtc)
        return writer.toByteArray()
    }

    /**
     * Parses a cmd 204 payload as either `SlaveAck` (ack_list) or `SlaveNotify` (notify_list) — both
     * use field 1 for their repeated list, so the outer shape alone cannot tell them apart; this
     * inspects the *first* embedded item's field 2 wire type (varint `protocol_ret` for an ack item,
     * length-delimited `extra_data` for a notify item) to decide, then decodes every item the same
     * way (a single frame is never a mix of the two).
     */
    fun decodeSlaveMessage(payload: ByteArray): CorosSlaveMessage {
        val items = ProtoReader(payload).fields()
            .filter { it.number == 1 && it.wireType == MicroProtobuf.WIRE_TYPE_LENGTH_DELIMITED }
            .map { requireNotNull(it.bytes) }
        if (items.isEmpty()) {
            throw MalformedPayloadException("COROS slave message (${payload.size} bytes) has no ack_list/notify_list entries")
        }
        val looksLikeAck = ProtoReader(items.first()).fields()
            .any { it.number == 2 && it.wireType == MicroProtobuf.WIRE_TYPE_VARINT }
        return if (looksLikeAck) {
            CorosSlaveMessage.Ack(items.map(::decodeAckItem))
        } else {
            CorosSlaveMessage.Notify(items.map(::decodeNotifyItem))
        }
    }

    /** `HrSample{sport_start_utc, timestamp_s, heart_rate}`, the `extra_data` of a notify item whose cmd is [HRM_BROADCAST_CMD]. */
    fun decodeHrSample(bytes: ByteArray): CorosHrSample {
        val fields = ProtoReader(bytes).fields()
        return CorosHrSample(
            sportStartUtc = fields.firstOrNull { it.number == 1 }?.varint ?: 0L,
            timestampSeconds = fields.firstOrNull { it.number == 2 }?.varint ?: 0L,
            heartRate = fields.firstOrNull { it.number == 3 }?.varint?.toInt() ?: 0,
        )
    }

    private fun decodeAckItem(bytes: ByteArray): CorosSlaveAckItem {
        val fields = ProtoReader(bytes).fields()
        val cmd = fields.firstOrNull { it.number == 1 }?.varint?.toInt()
            ?: throw MalformedPayloadException("SlaveAckCmd missing field 1 (cmd)")
        val ret = fields.firstOrNull { it.number == 2 }?.varint?.toInt()
            ?: throw MalformedPayloadException("SlaveAckCmd missing field 2 (protocol_ret)")
        return CorosSlaveAckItem(cmd, ret, fields.firstOrNull { it.number == 3 }?.bytes ?: ByteArray(0))
    }

    private fun decodeNotifyItem(bytes: ByteArray): CorosSlaveNotifyItem {
        val fields = ProtoReader(bytes).fields()
        val cmd = fields.firstOrNull { it.number == 1 }?.varint?.toInt()
            ?: throw MalformedPayloadException("SlaveNotifyCmd missing field 1 (cmd)")
        return CorosSlaveNotifyItem(cmd, fields.firstOrNull { it.number == 2 }?.bytes ?: ByteArray(0))
    }
}

internal data class CorosSlaveAckItem(val cmd: Int, val protocolRet: Int, val extraData: ByteArray)
internal data class CorosSlaveNotifyItem(val cmd: Int, val extraData: ByteArray)
internal data class CorosHrSample(val sportStartUtc: Long, val timestampSeconds: Long, val heartRate: Int)

internal sealed interface CorosSlaveMessage {
    data class Ack(val items: List<CorosSlaveAckItem>) : CorosSlaveMessage
    data class Notify(val items: List<CorosSlaveNotifyItem>) : CorosSlaveMessage
}
