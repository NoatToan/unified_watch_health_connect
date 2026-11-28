package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CorosBlockAckCodecTest {

    @Test
    fun `builds the 6-byte ack payload`() {
        val ack = CorosBlockAckCodec.buildAck(newFileOffset = 4096, status = CorosBlockAckCodec.ACK_STATUS_ACCEPT, dataIndex = 5)
        assertEquals("00100000 01 05".replace(" ", ""), ack.toHex())
    }

    @Test
    fun `a retry ack carries status 0`() {
        val ack = CorosBlockAckCodec.buildAck(newFileOffset = 0, status = CorosBlockAckCodec.ACK_STATUS_RETRY, dataIndex = 0)
        assertEquals("00000000 00 00".replace(" ", ""), ack.toHex())
    }

    @Test
    fun `parses a reply carrying a next header`() {
        val payload = ("00" + "03" + "010203").hexToBytes()
        assertEquals(listOf<Byte>(1, 2, 3), CorosBlockAckCodec.parseReply(payload)?.toList())
    }

    @Test
    fun `parses a reply with no next header`() {
        val payload = ("00" + "00").hexToBytes()
        assertNull(CorosBlockAckCodec.parseReply(payload))
    }

    @Test
    fun `a reply shorter than 2 bytes is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosBlockAckCodec.parseReply(ByteArray(1)) }
    }
}
