package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.driver.coros.proto.HrSample
import com.unified.health.driver.coros.proto.SlaveAck
import com.unified.health.driver.coros.proto.SlaveAckCmd
import com.unified.health.driver.coros.proto.SlaveNotify
import com.unified.health.driver.coros.proto.SlaveNotifyCmd
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden vectors from `A_connection_transport.md` §5.3 items 3-4 / §7, now against the Wire-generated types. */
class CorosSlaveMessageCodecTest {

    @Test
    fun `decodes the worked SlaveAck example (A doc section 5_3 item 4)`() {
        val payload = SlaveAck(ack_list = listOf(SlaveAckCmd(cmd = 205, protocol_ret = 1))).encode()

        val message = CorosSlaveMessageCodec.decode(payload)

        assertTrue(message is CorosSlaveMessage.Ack)
        val item = (message as CorosSlaveMessage.Ack).items.single()
        assertEquals(205, item.cmd)
        assertEquals(1, item.protocol_ret)
    }

    @Test
    fun `decodes a SlaveNotify-shaped payload carrying an HrSample`() {
        val sample = HrSample(sport_start_utc = 1_700_000_000, timestamp_s = 1_700_000_005, heart_rate = 142)
        val payload = SlaveNotify(notify_list = listOf(SlaveNotifyCmd(cmd = 205, extra_data = sample.encodeByteString()))).encode()

        val message = CorosSlaveMessageCodec.decode(payload)

        assertTrue(message is CorosSlaveMessage.Notify)
        val item = (message as CorosSlaveMessage.Notify).items.single()
        assertEquals(205, item.cmd)
        val decodedSample = HrSample.ADAPTER.decode(item.extra_data)
        assertEquals(1_700_000_000, decodedSample.sport_start_utc)
        assertEquals(1_700_000_005, decodedSample.timestamp_s)
        assertEquals(142, decodedSample.heart_rate)
    }

    @Test
    fun `a message with no ack_list_notify_list entries is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosSlaveMessageCodec.decode(ByteArray(0)) }
    }

    @Test
    fun `a refused ack (protocol_ret 0, omitted from the wire) is still classified Ack`() {
        // See CorosProtoEnvelope.looksLikeAckItem's KDoc: proto3 omits protocol_ret==0 from the
        // wire entirely, so this must not be misclassified as a notify item with no payload.
        val payload = SlaveAck(ack_list = listOf(SlaveAckCmd(cmd = 205, protocol_ret = 0))).encode()

        val message = CorosSlaveMessageCodec.decode(payload)

        assertTrue(message is CorosSlaveMessage.Ack)
        assertEquals(0, (message as CorosSlaveMessage.Ack).items.single().protocol_ret)
    }

    @Test
    fun `an ack-shaped message with multiple items decodes every one through SlaveAckCmd`() {
        val payload = SlaveAck(
            ack_list = listOf(SlaveAckCmd(cmd = 205, protocol_ret = 1), SlaveAckCmd(cmd = 206, protocol_ret = 0)),
        ).encode()

        val message = CorosSlaveMessageCodec.decode(payload) as CorosSlaveMessage.Ack

        assertEquals(listOf(205 to 1, 206 to 0), message.items.map { it.cmd to it.protocol_ret })
    }

    @Test
    fun `a notify-shaped message with an unrelated cmd still decodes (caller filters by cmd)`() {
        val payload = SlaveNotify(notify_list = listOf(SlaveNotifyCmd(cmd = 1, extra_data = "other".encodeUtf8()))).encode()

        val message = CorosSlaveMessageCodec.decode(payload) as CorosSlaveMessage.Notify

        assertEquals(1, message.items.single().cmd)
    }
}
