package com.unified.health.driver.coros.codec

/**
 * COROS V2 command-channel framing: `[cmd u8][remaining u8][chunk]`, with an 8-bit running-sum
 * checksum appended to the last packet only while `is_check_cmd` is on (A2 §3.1/§3.2, A §5.1).
 *
 * This is the "normal channel" framing used on [com.unified.health.driver.coros.CorosUuids.COMMAND_WRITE]/
 * [com.unified.health.driver.coros.CorosUuids.COMMAND_NOTIFY]. It does **not** cover the optional
 * `w` channel (3-byte header, no checksum, A2 §3.1 "Special channel `w`") or the bulk data channel
 * (`z`/`A`, no cmd/countdown/checksum at all, A2 §3.3) — this driver never writes to `w`, and the
 * data-channel header shape lives in [CorosDataChannelHeader] for TS.
 */
internal object CorosFraming {

    /** `[cmd][remaining]` header size, subtracted from the packet size to get the chunk budget. */
    private const val HEADER_SIZE = 2

    /** 8-bit running sum over the original payload bytes only, mod 256 (A2 §3.1). */
    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return sum
    }

    /**
     * Splits one `[cmd]`+`payload` message into ready-to-write packets.
     *
     * @param packetSize `N` from the link (A §2); must be large enough for the 2-byte header plus
     *  at least one payload/checksum byte.
     * @param checksumEnabled the session's current `is_check_cmd` state (A doc §4.2: toggled by the
     *  bind response for the rest of the session).
     */
    fun encode(cmd: Int, payload: ByteArray, packetSize: Int, checksumEnabled: Boolean): List<ByteArray> {
        require(cmd in 0..0xFF) { "cmd $cmd does not fit in one byte" }
        val chunkSize = packetSize - HEADER_SIZE
        require(chunkSize > 0) { "packetSize $packetSize too small for the $HEADER_SIZE-byte frame header" }
        // Empty payload is always `[cmd][0x00]` (A2 §3.1), never `[cmd][0x00][checksum-of-nothing]`.
        if (payload.isEmpty()) return listOf(byteArrayOf(cmd.toByte(), 0))
        val checksumByte = if (checksumEnabled) checksum(payload) else null
        val effectiveLength = payload.size + if (checksumByte != null) 1 else 0

        val packetCount = (effectiveLength + chunkSize - 1) / chunkSize
        return List(packetCount) { index ->
            val remaining = packetCount - 1 - index
            val chunkStart = index * chunkSize
            val chunkEnd = minOf(chunkStart + chunkSize, payload.size)
            val isLastPacket = index == packetCount - 1
            val out = ByteArrayOutputBuilder(HEADER_SIZE + chunkSize + 1)
            out.add(cmd)
            out.add(remaining)
            if (chunkStart < payload.size) out.add(payload, chunkStart, chunkEnd)
            if (isLastPacket && checksumByte != null) out.add(checksumByte)
            out.toByteArray()
        }
    }

    /** Tiny append-only byte buffer so [encode] does not pull in a JDK stream for a handful of bytes. */
    private class ByteArrayOutputBuilder(capacity: Int) {
        private var buffer = ByteArray(capacity)
        private var size = 0

        fun add(value: Int) = ensure(1).let { buffer[size++] = value.toByte() }

        fun add(source: ByteArray, from: Int, to: Int) {
            val count = to - from
            ensure(count)
            source.copyInto(buffer, size, from, to)
            size += count
        }

        private fun ensure(extra: Int) {
            if (size + extra > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + extra))
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }
}

/** One reassembled command-channel message, or a reported reassembly failure. */
internal sealed interface CorosFrameEvent {

    /** `equals`/`hashCode` use [payload]'s *contents*, not its identity (a plain `data class` would not). */
    class Delivered(val cmd: Int, val payload: ByteArray) : CorosFrameEvent {
        override fun equals(other: Any?): Boolean =
            other is Delivered && cmd == other.cmd && payload.contentEquals(other.payload)

        override fun hashCode(): Int = 31 * cmd + payload.contentHashCode()

        override fun toString(): String = "Delivered(cmd=$cmd, payload=${payload.joinToString(",") { "%02x".format(it) }})"
    }

    data class ChecksumError(val cmd: Int) : CorosFrameEvent
}

/**
 * Rebuilds command-channel messages from GATT notifications (A2 §3.2, `uc.k1.receiveCmd`). Each
 * BLE notification is already exactly one `[cmd][remaining][chunk(+checksum)]` packet — unlike some
 * other vendors' framing, COROS never concatenates or splits packets across notification
 * boundaries — so this only needs to join *multiple packets of the same message* keyed by `cmd`,
 * not resynchronise an arbitrary byte stream.
 *
 * Not thread-safe: feed it from a single coroutine (the notification-reading loop).
 *
 * @param applyBindExemption whether a single-packet cmd 165 (CONNECT_BOND) message skips the
 *  checksum strip (A2 §3.2). This is evidenced only for the **phone's** receive side (parsing the
 *  watch's bind *response*) — [com.unified.health.driver.coros.transport.CorosCommandChannel] always
 *  wants the default `true`. Test doubles that instead parse what the *phone* wrote (a bind
 *  *request*, e.g. a fake watch) should pass `false`: nothing documents the same exemption on a real
 *  watch's own receiver, and the request's trailing byte is a genuine checksum there.
 */
internal class CorosFrameReassembler(private val applyBindExemption: Boolean = true) {

    private val buffers = HashMap<Int, ByteArrayAccumulator>()

    /**
     * @param checksumEnabled the session's current `is_check_cmd` state, read at the moment this
     *  packet completes a message (checksum presence is a session-wide toggle, A2 §3.1).
     * @return the event for this packet, or null while a multi-packet message is still assembling.
     */
    fun feed(packet: ByteArray, checksumEnabled: Boolean): CorosFrameEvent? {
        if (packet.size < 2) return null // Malformed: shorter than the fixed [cmd][remaining] header.
        val cmd = packet[0].toInt() and 0xFF
        val remaining = packet[1].toInt() and 0xFF

        // "len <= 2 -> delivered as-is (no cache/checksum)" (A2 §3.2), independent of `remaining`.
        if (packet.size <= 2) return CorosFrameEvent.Delivered(cmd, ByteArray(0))

        if (remaining != 0) {
            buffers.getOrPut(cmd) { ByteArrayAccumulator() }.append(packet, 2, packet.size)
            return null
        }

        val cache = buffers.remove(cmd)
        if (cache == null) {
            // Single-packet message. The cmd==165 (CONNECT_BOND) exemption only applies here: a bind
            // response always fits in one packet (17 bytes), so the generic cache-exists checksum
            // validation below never has to special-case it (A2 §3.2 note).
            val body = packet.copyOfRange(2, packet.size)
            val stripChecksum = checksumEnabled && (cmd != BIND_CMD || !applyBindExemption)
            return if (!stripChecksum || body.isEmpty()) {
                CorosFrameEvent.Delivered(cmd, body)
            } else {
                CorosFrameEvent.Delivered(cmd, body.copyOf(body.size - 1))
            }
        }

        // Multi-packet final chunk.
        // TODO(coros-protocol): A2 §3.2 only documents the checksums-off/cmd==165 exemption for the
        // *no-cache* (single-packet) path. We assume here that `checksumEnabled` governs the final
        // chunk of a multi-packet message the same way (one session-wide toggle controls whether any
        // packet ever carries a trailing checksum byte, A2 §3.1), but this specific combination
        // (checksums off *and* a message spanning multiple packets) is not in a worked example.
        // Verify against a real watch or an HCI snoop log before relying on it in production.
        if (!checksumEnabled) {
            cache.append(packet, 2, packet.size)
            return CorosFrameEvent.Delivered(cmd, cache.toByteArray())
        }
        // `packet.size >= 3` is guaranteed here (the `packet.size <= 2` case already returned above),
        // so there is always at least the trailing checksum byte to read at `packet.size - 1`.
        cache.append(packet, 2, packet.size - 1)
        val expected = packet[packet.size - 1].toInt() and 0xFF
        val actual = CorosFraming.checksum(cache.toByteArray())
        return if (expected == actual) {
            CorosFrameEvent.Delivered(cmd, cache.toByteArray())
        } else {
            CorosFrameEvent.ChecksumError(cmd)
        }
    }

    /** Drops any in-progress multi-packet message for [cmd] (e.g. after a [CorosFrameEvent.ChecksumError]). */
    fun discard(cmd: Int) {
        buffers.remove(cmd)
    }

    private class ByteArrayAccumulator {
        private var buffer = ByteArray(32)
        private var size = 0

        fun append(source: ByteArray, from: Int, to: Int) {
            val count = to - from
            if (count <= 0) return
            if (size + count > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + count))
            source.copyInto(buffer, size, from, to)
            size += count
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }

    private companion object {
        /** CONNECT_BOND (A §4.1); exempt from the no-cache checksum strip (A2 §3.2). */
        const val BIND_CMD = 0xA5
    }
}
