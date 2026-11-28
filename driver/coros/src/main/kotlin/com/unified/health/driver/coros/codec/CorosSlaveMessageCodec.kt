package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.driver.coros.proto.SlaveAckCmd
import com.unified.health.driver.coros.proto.SlaveNotifyCmd

/** Decoded shape of a cmd 204 payload, once [CorosSlaveMessageCodec] has picked the right one. */
internal sealed interface CorosSlaveMessage {
    data class Ack(val items: List<SlaveAckCmd>) : CorosSlaveMessage
    data class Notify(val items: List<SlaveNotifyCmd>) : CorosSlaveMessage
}

/**
 * Decodes a cmd 204 payload (`:driver:coros-proto`'s `SlaveAck`/`SlaveNotify`) using
 * [CorosProtoEnvelope] to pick the right message shape before handing each entry to the matching
 * Wire-generated adapter (see that object's KDoc for why the shape must be chosen first).
 */
internal object CorosSlaveMessageCodec {

    fun decode(payload: ByteArray): CorosSlaveMessage {
        val entries = CorosProtoEnvelope.repeatedField1Entries(payload)
        if (entries.isEmpty()) {
            throw MalformedPayloadException("COROS slave message (${payload.size} bytes) has no ack_list/notify_list entries")
        }
        val looksLikeAck = CorosProtoEnvelope.looksLikeAckItem(entries.first())
        return if (looksLikeAck) {
            CorosSlaveMessage.Ack(entries.map { SlaveAckCmd.ADAPTER.decode(it) })
        } else {
            CorosSlaveMessage.Notify(entries.map { SlaveNotifyCmd.ADAPTER.decode(it) })
        }
    }
}
