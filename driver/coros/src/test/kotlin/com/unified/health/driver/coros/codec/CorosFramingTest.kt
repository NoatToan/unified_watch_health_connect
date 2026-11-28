package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosFramingTest {

    // --- CorosFraming.encode: worked vectors (A2 §3.4) ---

    @Test
    fun `3-byte payload, checksum off`() {
        val packets = CorosFraming.encode(0x90, byteArrayOf(0x11, 0x22, 0x33), packetSize = 20, checksumEnabled = false)
        assertEquals(listOf("90 00 11 22 33"), packets.map { it.spacedHex() })
    }

    @Test
    fun `3-byte payload, checksum on`() {
        val packets = CorosFraming.encode(0x90, byteArrayOf(0x11, 0x22, 0x33), packetSize = 20, checksumEnabled = true)
        assertEquals(listOf("90 00 11 22 33 66"), packets.map { it.spacedHex() })
    }

    @Test
    fun `50-byte payload splits into 3 packets of 20,20,17 bytes (A2 §3_4)`() {
        val payload = ByteArray(50) { it.toByte() }
        val packets = CorosFraming.encode(0x90, payload, packetSize = 20, checksumEnabled = true)
        assertEquals(3, packets.size)
        assertEquals(listOf(20, 20, 17), packets.map { it.size })
        assertEquals("9002".hexToBytes().toHex(), packets[0].copyOf(2).toHex())
        assertEquals("9001".hexToBytes().toHex(), packets[1].copyOf(2).toHex())
        assertEquals("9000".hexToBytes().toHex(), packets[2].copyOf(2).toHex())
        // Reassemble the chunks (post 2-byte header, dropping the trailing checksum on the last) and
        // confirm they reconstruct the original 50-byte payload in order.
        val rebuilt = packets[0].copyOfRange(2, 20) + packets[1].copyOfRange(2, 20) + packets[2].copyOfRange(2, 16)
        assertEquals(payload.toHex(), rebuilt.toHex())
        assertEquals(0xC9, packets[2].last().toInt() and 0xFF)
    }

    @Test
    fun `HR broadcast enable, outer cmd 204 (A doc §5_3 item 3)`() {
        // MasterSend{send_list=[{cmd:205, extra_data:HrmBroadcastSwitch{onoff:1}}]}
        val payload = "0A 07 08 CD 01 12 02 08 01".replace(" ", "").hexToBytes()
        val packets = CorosFraming.encode(0xCC, payload, packetSize = 20, checksumEnabled = true)
        assertEquals(listOf("CC 00 0A 07 08 CD 01 12 02 08 01 04"), packets.map { it.spacedHex() })
    }

    @Test
    fun `CONNECT_BOND request (A2 §5 worked example)`() {
        val payload = "01 93 67 A5 32 00 FC 65 16 1C 01 20 07 00 00 00 80".replace(" ", "").hexToBytes()
        val packets = CorosFraming.encode(0xA5, payload, packetSize = 20, checksumEnabled = true)
        assertEquals(
            listOf("A5 00 01 93 67 A5 32 00 FC 65 16 1C 01 20 07 00 00 00 80 0D"),
            packets.map { it.spacedHex() },
        )
    }

    @Test
    fun `empty payload, checksum on, is cmd and zero remaining only`() {
        val packets = CorosFraming.encode(0xA3, ByteArray(0), packetSize = 20, checksumEnabled = true)
        assertEquals(listOf("A3 00"), packets.map { it.spacedHex() })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `cmd must fit one byte`() {
        CorosFraming.encode(0x100, byteArrayOf(1), packetSize = 20, checksumEnabled = false)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `packetSize must leave room for the frame header`() {
        CorosFraming.encode(0x90, byteArrayOf(1), packetSize = 2, checksumEnabled = false)
    }

    // --- CorosFraming.checksum ---

    @Test
    fun `checksum wraps modulo 256`() {
        assertEquals(0, CorosFraming.checksum(byteArrayOf(0x01, 0xFF.toByte())))
        assertEquals(0x66, CorosFraming.checksum(byteArrayOf(0x11, 0x22, 0x33)))
    }

    // --- CorosFrameReassembler ---

    @Test
    fun `round-trips a single-packet message through encode then feed`() {
        val payload = byteArrayOf(0x11, 0x22, 0x33)
        val packets = CorosFraming.encode(0x90, payload, packetSize = 20, checksumEnabled = true)
        val reassembler = CorosFrameReassembler()
        val event = reassembler.feed(packets.single(), checksumEnabled = true)
        assertEquals(CorosFrameEvent.Delivered(0x90, payload), event)
    }

    @Test
    fun `round-trips a multi-packet message through encode then feed`() {
        val payload = ByteArray(50) { it.toByte() }
        val packets = CorosFraming.encode(0x90, payload, packetSize = 20, checksumEnabled = true)
        val reassembler = CorosFrameReassembler()
        assertNull(reassembler.feed(packets[0], checksumEnabled = true))
        assertNull(reassembler.feed(packets[1], checksumEnabled = true))
        val event = reassembler.feed(packets[2], checksumEnabled = true)
        assertEquals(CorosFrameEvent.Delivered(0x90, payload), event)
    }

    @Test
    fun `len less or equal 2 is delivered as-is with an empty payload`() {
        val reassembler = CorosFrameReassembler()
        val event = reassembler.feed(byteArrayOf(0x90.toByte(), 0x00), checksumEnabled = true)
        assertEquals(CorosFrameEvent.Delivered(0x90, ByteArray(0)), event)
    }

    @Test
    fun `too-short packet is dropped silently (not even a header)`() {
        val reassembler = CorosFrameReassembler()
        assertNull(reassembler.feed(byteArrayOf(0x90.toByte()), checksumEnabled = true))
    }

    @Test
    fun `cmd 165 single-packet reply is delivered without stripping a checksum byte`() {
        // A2 §3.2: the no-cache checksum strip is exempt for cmd 165 (bond replies carry no
        // trailing checksum byte even when checksums are globally enabled).
        val bondReplyBody = ByteArray(17) { (it + 1).toByte() }
        val frame = byteArrayOf(0xA5.toByte(), 0x00) + bondReplyBody
        val reassembler = CorosFrameReassembler()
        val event = reassembler.feed(frame, checksumEnabled = true)
        assertEquals(CorosFrameEvent.Delivered(0xA5, bondReplyBody), event)
    }

    @Test
    fun `a single-packet non-165 message strips the last byte without validating it`() {
        // A2 §3.2: "if no cache, deliver raw when checksums off or cmd==165, else strip the last
        // byte" — note this path never *validates* the checksum, only the multi-packet path does.
        val reassembler = CorosFrameReassembler()
        val frame = byteArrayOf(0x90.toByte(), 0x00, 0x11, 0x22, 0x33, 0xFF.toByte()) // wrong checksum
        val event = reassembler.feed(frame, checksumEnabled = true)
        assertEquals(CorosFrameEvent.Delivered(0x90, byteArrayOf(0x11, 0x22, 0x33)), event)
    }

    @Test
    fun `multi-packet message with a corrupted checksum is reported and the cache is dropped`() {
        val payload = ByteArray(50) { it.toByte() }
        val packets = CorosFraming.encode(0x90, payload, packetSize = 20, checksumEnabled = true).toMutableList()
        packets[2] = packets[2].copyOf().also { it[it.size - 1] = (it.last() + 1).toByte() } // corrupt checksum
        val reassembler = CorosFrameReassembler()
        assertNull(reassembler.feed(packets[0], checksumEnabled = true))
        assertNull(reassembler.feed(packets[1], checksumEnabled = true))
        val event = reassembler.feed(packets[2], checksumEnabled = true)
        assertEquals(CorosFrameEvent.ChecksumError(0x90), event)

        // The cache was dropped: a fresh single-packet message for the same cmd is unaffected.
        val fresh = CorosFraming.encode(0x90, byteArrayOf(0x01), packetSize = 20, checksumEnabled = true).single()
        assertEquals(CorosFrameEvent.Delivered(0x90, byteArrayOf(0x01)), reassembler.feed(fresh, checksumEnabled = true))
    }

    @Test
    fun `multi-packet message with checksums off is delivered without a trailing checksum byte`() {
        val payload = ByteArray(50) { it.toByte() }
        val packets = CorosFraming.encode(0x90, payload, packetSize = 20, checksumEnabled = false)
        val reassembler = CorosFrameReassembler()
        assertNull(reassembler.feed(packets[0], checksumEnabled = false))
        assertNull(reassembler.feed(packets[1], checksumEnabled = false))
        val event = reassembler.feed(packets[2], checksumEnabled = false)
        assertEquals(CorosFrameEvent.Delivered(0x90, payload), event)
    }

    @Test
    fun `discard drops an in-progress multi-packet cache for one cmd`() {
        val packets = CorosFraming.encode(0x90, ByteArray(50) { it.toByte() }, packetSize = 20, checksumEnabled = true)
        val reassembler = CorosFrameReassembler()
        assertNull(reassembler.feed(packets[0], checksumEnabled = true))
        reassembler.discard(0x90)
        // The final packet now has no cache to append to, so it is treated as a (malformed) single packet.
        val event = reassembler.feed(packets[2], checksumEnabled = true)
        assertTrue(event is CorosFrameEvent.Delivered)
    }

    private fun ByteArray.spacedHex(): String = toHex().uppercase().chunked(2).joinToString(" ")
}
