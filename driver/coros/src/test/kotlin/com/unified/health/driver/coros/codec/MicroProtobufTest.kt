package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MicroProtobufTest {

    @Test
    fun `single-byte varint`() {
        val bytes = ProtoWriter().varintField(1, 1L).toByteArray()
        assertEquals("0801", bytes.toHex())
        val field = ProtoReader(bytes).fields().single()
        assertEquals(1, field.number)
        assertEquals(MicroProtobuf.WIRE_TYPE_VARINT, field.wireType)
        assertEquals(1L, field.varint)
    }

    @Test
    fun `multi-byte varint, field number 1 (cmd 205)`() {
        // Matches the worked example's "08 CD 01" (A doc §5.3 item 3).
        val bytes = ProtoWriter().varintField(1, 205L).toByteArray()
        assertEquals("08cd01", bytes.toHex())
        assertEquals(205L, ProtoReader(bytes).fields().single().varint)
    }

    @Test
    fun `varint at the 7-bit boundary (128)`() {
        val bytes = ProtoWriter().varintField(1, 128L).toByteArray()
        assertEquals("088001", bytes.toHex())
        assertEquals(128L, ProtoReader(bytes).fields().single().varint)
    }

    @Test
    fun `varint at the 14-bit boundary (16384)`() {
        val bytes = ProtoWriter().varintField(1, 16384L).toByteArray()
        assertEquals(16384L, ProtoReader(bytes).fields().single().varint)
    }

    @Test
    fun `length-delimited field round-trips its bytes`() {
        val payload = byteArrayOf(0x08, 0x01)
        val bytes = ProtoWriter().bytesField(2, payload).toByteArray()
        assertEquals("1202" + payload.toHex(), bytes.toHex())
        val field = ProtoReader(bytes).fields().single()
        assertEquals(2, field.number)
        assertEquals(MicroProtobuf.WIRE_TYPE_LENGTH_DELIMITED, field.wireType)
        assertArrayEquals(payload, field.bytes)
    }

    @Test
    fun `multiple fields in one message`() {
        val bytes = ProtoWriter().varintField(1, 7L).varintField(2, 1L).toByteArray()
        val fields = ProtoReader(bytes).fields()
        assertEquals(listOf(1 to 7L, 2 to 1L), fields.map { it.number to it.varint })
    }

    @Test
    fun `truncated length-delimited field is malformed`() {
        // Declares a 5-byte value but only 2 bytes follow.
        val bytes = byteArrayOf(0x0A, 0x05, 0x01, 0x02)
        assertThrows(MalformedPayloadException::class.java) { ProtoReader(bytes).fields() }
    }

    @Test
    fun `unsupported wire type is malformed`() {
        val bytes = byteArrayOf(0x0D) // field 1, wire type 5 (32-bit) — not implemented
        assertThrows(MalformedPayloadException::class.java) { ProtoReader(bytes).fields() }
    }

    @Test
    fun `truncated varint is malformed`() {
        val bytes = byteArrayOf(0x08, 0x80.toByte()) // continuation bit set, then nothing
        assertThrows(MalformedPayloadException::class.java) { ProtoReader(bytes).fields() }
    }
}
