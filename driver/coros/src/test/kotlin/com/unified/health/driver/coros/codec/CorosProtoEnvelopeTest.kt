package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.driver.coros.proto.SlaveAck
import com.unified.health.driver.coros.proto.SlaveAckCmd
import com.unified.health.driver.coros.proto.SlaveNotify
import com.unified.health.driver.coros.proto.SlaveNotifyCmd
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosProtoEnvelopeTest {

    @Test
    fun `repeatedField1Entries extracts every ack_list entry`() {
        val message = SlaveAck(ack_list = listOf(SlaveAckCmd(cmd = 1, protocol_ret = 0), SlaveAckCmd(cmd = 2, protocol_ret = 1)))

        val entries = CorosProtoEnvelope.repeatedField1Entries(message.encode())

        assertEquals(2, entries.size)
        assertEquals(SlaveAckCmd(cmd = 1, protocol_ret = 0), SlaveAckCmd.ADAPTER.decode(entries[0]))
        assertEquals(SlaveAckCmd(cmd = 2, protocol_ret = 1), SlaveAckCmd.ADAPTER.decode(entries[1]))
    }

    @Test
    fun `repeatedField1Entries extracts every notify_list entry`() {
        val message = SlaveNotify(notify_list = listOf(SlaveNotifyCmd(cmd = 205, extra_data = "x".encodeUtf8())))

        val entries = CorosProtoEnvelope.repeatedField1Entries(message.encode())

        assertEquals(1, entries.size)
        assertEquals(SlaveNotifyCmd(cmd = 205, extra_data = "x".encodeUtf8()), SlaveNotifyCmd.ADAPTER.decode(entries.single()))
    }

    @Test
    fun `looksLikeAckItem is true for an ack item with a nonzero protocol_ret (field 2 is a varint)`() {
        val item = SlaveAckCmd(cmd = 205, protocol_ret = 1).encode()
        assertTrue(CorosProtoEnvelope.looksLikeAckItem(item))
    }

    @Test
    fun `looksLikeAckItem is false for a notify item (extra_data is length-delimited at field 2)`() {
        val item = SlaveNotifyCmd(cmd = 205, extra_data = "sample".encodeUtf8()).encode()
        assertFalse(CorosProtoEnvelope.looksLikeAckItem(item))
    }

    /**
     * Regression test (COROS driver history-sync task, see CorosSessionTest's refused-broadcast
     * test): proto3 omits a scalar field from the wire entirely when it equals its zero value, so an
     * ack with `protocol_ret == 0` has no field 2 at all. Field 2 presence alone would misclassify
     * this exact shape as a notify item.
     */
    @Test
    fun `looksLikeAckItem is true for a refused ack (protocol_ret 0, field 2 entirely absent)`() {
        val item = SlaveAckCmd(cmd = 205, protocol_ret = 0).encode()
        assertTrue(CorosProtoEnvelope.looksLikeAckItem(item))
    }

    @Test
    fun `looksLikeAckItem is true whenever field 3 is present, regardless of field 2`() {
        val item = SlaveAckCmd(cmd = 205, protocol_ret = 0, extra_data = "diagnostic".encodeUtf8()).encode()
        assertTrue(CorosProtoEnvelope.looksLikeAckItem(item))
    }

    @Test
    fun `looksLikeAckItem defaults to ack when neither field 2 nor field 3 is present`() {
        val item = SlaveNotifyCmd(cmd = 205).encode() // extra_data defaults to empty and is omitted from the wire
        assertTrue(CorosProtoEnvelope.looksLikeAckItem(item))
    }

    @Test
    fun `unsupported wire type is malformed`() {
        val bytes = byteArrayOf(0x0D) // field 1, wire type 5 (32-bit) — not implemented
        assertThrows(MalformedPayloadException::class.java) { CorosProtoEnvelope.repeatedField1Entries(bytes) }
    }

    @Test
    fun `truncated varint is malformed`() {
        val bytes = byteArrayOf(0x08, 0x80.toByte()) // continuation bit set, then nothing
        assertThrows(MalformedPayloadException::class.java) { CorosProtoEnvelope.repeatedField1Entries(bytes) }
    }

    @Test
    fun `an empty payload has no entries`() {
        assertTrue(CorosProtoEnvelope.repeatedField1Entries(ByteArray(0)).isEmpty())
    }
}
