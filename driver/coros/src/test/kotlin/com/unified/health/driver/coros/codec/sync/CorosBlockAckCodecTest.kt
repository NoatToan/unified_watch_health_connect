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

    // Golden bytes from `rea-output/coros/spec/qa/sport_index_ack.log` (Q2), settling how the three transfer kinds
    // populate the ack's optional `extra` trailer.

    @Test
    fun `a tag-88 sport file ack carries its DeviceFileInfo trailer (14 bytes) on every ack, not just the first`() {
        val ack = CorosBlockAckCodec.buildAck(
            newFileOffset = 4096,
            status = CorosBlockAckCodec.ACK_STATUS_ACCEPT,
            dataIndex = 88,
            extra = CorosBlockRequestCodec.RequestVariant.File(fileType = 0, fileId = 3),
        )
        assertEquals("00100000 01 58 00000000 03000000".replace(" ", ""), ack.toHex())
    }

    @Test
    fun `a record-entry ack carries a length-prefixed header when one is currently known`() {
        val header = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20) // 20 bytes, matches the worked example's 0x14 length.
        val ack = CorosBlockAckCodec.buildAck(
            newFileOffset = 4096,
            status = CorosBlockAckCodec.ACK_STATUS_ACCEPT,
            dataIndex = 3,
            extra = CorosBlockRequestCodec.RequestVariant.Header(header),
        )
        assertEquals("00100000 01 03 14".replace(" ", "") + header.toHex(), ack.toHex())
    }

    @Test
    fun `daily's ack (and a record entry's before it earns a header) carries no extra at all (6 bytes)`() {
        val ack = CorosBlockAckCodec.buildAck(newFileOffset = 4096, status = CorosBlockAckCodec.ACK_STATUS_ACCEPT, dataIndex = 5)
        assertEquals("00100000 01 05".replace(" ", ""), ack.toHex())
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
