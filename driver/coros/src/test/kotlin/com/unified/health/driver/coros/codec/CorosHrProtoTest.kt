package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden vectors from `A_connection_transport.md` §5.3 items 3-4 / §7. */
class CorosHrProtoTest {

    @Test
    fun `encodes HrmBroadcastSwitch with onoff only (sport_start_utc omitted at default 0)`() {
        assertEquals("0801", CorosHrProto.encodeHrmBroadcastSwitch(onoff = 1).toHex())
        assertEquals("0800", CorosHrProto.encodeHrmBroadcastSwitch(onoff = 0).toHex())
    }

    @Test
    fun `encodes HrmBroadcastSwitch with a nonzero sport_start_utc`() {
        assertEquals("08011004", CorosHrProto.encodeHrmBroadcastSwitch(onoff = 1, sportStartUtc = 4L).toHex())
    }

    @Test
    fun `encodes the outer MasterSend exactly like the worked example (A doc section 5_3 item 3)`() {
        val extraData = CorosHrProto.encodeHrmBroadcastSwitch(onoff = 1)
        val payload = CorosHrProto.encodeMasterSend(CorosHrProto.HRM_BROADCAST_CMD, extraData)
        assertEquals("0a07 08cd01 1202 0801".replace(" ", ""), payload.toHex())

        val frame = CorosFraming.encode(0xCC, payload, packetSize = 20, checksumEnabled = true).single()
        assertEquals("cc00 0a07 08cd01 1202 0801 04".replace(" ", ""), frame.toHex())
    }

    @Test
    fun `decodes the worked SlaveAck example (A doc section 5_3 item 4)`() {
        val payload = "0a05 08cd01 1001".replace(" ", "").hexToBytes()
        val message = CorosHrProto.decodeSlaveMessage(payload)
        assertTrue(message is CorosSlaveMessage.Ack)
        val item = (message as CorosSlaveMessage.Ack).items.single()
        assertEquals(CorosHrProto.HRM_BROADCAST_CMD, item.cmd)
        assertEquals(CorosHrProto.PROTOCOL_RET_SUCCESS, item.protocolRet)
    }

    @Test
    fun `round-trips MasterSend into a decodable SlaveAck-shaped and Notify-shaped payload`() {
        val hrSample = ProtoWriter().varintField(1, 1_700_000_000L).varintField(2, 1_700_000_005L).varintField(3, 142L).toByteArray()
        val notifyPayload = ProtoWriter().messageField(
            1,
            ProtoWriter().varintField(1, CorosHrProto.HRM_BROADCAST_CMD.toLong()).bytesField(2, hrSample).toByteArray(),
        ).toByteArray()

        val message = CorosHrProto.decodeSlaveMessage(notifyPayload)
        assertTrue(message is CorosSlaveMessage.Notify)
        val item = (message as CorosSlaveMessage.Notify).items.single()
        assertEquals(CorosHrProto.HRM_BROADCAST_CMD, item.cmd)

        val sample = CorosHrProto.decodeHrSample(item.extraData)
        assertEquals(1_700_000_000L, sample.sportStartUtc)
        assertEquals(1_700_000_005L, sample.timestampSeconds)
        assertEquals(142, sample.heartRate)
    }

    @Test
    fun `decodeHrSample defaults missing fields to zero`() {
        val sample = CorosHrProto.decodeHrSample(ByteArray(0))
        assertEquals(0L, sample.sportStartUtc)
        assertEquals(0L, sample.timestampSeconds)
        assertEquals(0, sample.heartRate)
    }

    @Test
    fun `a message with no ack_list_notify_list entries is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosHrProto.decodeSlaveMessage(ByteArray(0)) }
    }

    @Test
    fun `a lone item with no field 2 at all is classified Notify, not Ack`() {
        // Field 2's wire type decides ack-vs-notify (class doc); with no field 2 present the first
        // item looks like neither, and the fallback is Notify.
        val noFieldTwo = ProtoWriter().messageField(1, ProtoWriter().varintField(1, 205L).toByteArray()).toByteArray()
        assertTrue(CorosHrProto.decodeSlaveMessage(noFieldTwo) is CorosSlaveMessage.Notify)
    }

    @Test
    fun `an ack-shaped message whose second item is missing protocol_ret is malformed`() {
        val wellFormed = ProtoWriter().varintField(1, 205L).varintField(2, 1L).toByteArray()
        val missingRet = ProtoWriter().varintField(1, 206L).toByteArray() // no field 2 at all
        val payload = ProtoWriter().messageField(1, wellFormed).messageField(1, missingRet).toByteArray()
        assertThrows(MalformedPayloadException::class.java) { CorosHrProto.decodeSlaveMessage(payload) }
    }
}
