package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * cmd 125 (0x7D) block ack (`B_sync_dataformats.md` §1.6 [V] `J:uc/f1.java:487-530,740-764`): sent
 * after a block's data-channel bytes pass CRC, to advance to the next block.
 */
internal object CorosBlockAckCodec {

    const val ACK_STATUS_ACCEPT = 1
    const val ACK_STATUS_RETRY = 0

    /**
     * Builds the cmd 125 request: `new_file_offset i32 LE, ack_status u8, data_index u8` (§1.6).
     *
     * TODO(coros-protocol): a DeepSeek re-read of `uc/f1.java:491-497,517-526` (done for the
     * FILE-variant-persists fix, `scratchpad/ts_block124_variant.log`, a different question) reports
     * the real app *does* append the 8-byte `file_type i32, file_id i32` trailer to every 125 ack of a
     * sport (`DeviceFileInfo`-backed) transaction, not only to the 124 request — stronger than this
     * TODO previously assumed ("might be unnecessary"). This engine still omits it (every ack this
     * driver has sent so far round-trips fine against the fake watch, which does not require it
     * either), so the gap is unverified-but-plausibly-required rather than confirmed-safe; verify
     * against a real watch or HCI snoop log before relying on an ack without it for a sport file.
     */
    fun buildAck(newFileOffset: Int, status: Int, dataIndex: Int): ByteArray =
        ByteWriter(6).u32le(newFileOffset.toLong()).u8(status).u8(dataIndex).toByteArray()

    /**
     * Parses the watch's reply to a cmd 125 ack. Payload offset 0 is read but not interpreted — the
     * spec names only "the next header at byte 3" (frame-relative; payload offset 1, see
     * [com.unified.health.driver.coros.codec.sync.CorosBlockRequestCodec.parseResponse]'s KDoc for
     * the frame/payload offset convention) — TODO(coros-protocol): confirm payload offset 0's meaning
     * (most likely a `protocol_ret`/ack-of-the-ack byte) against a real watch or HCI snoop log.
     *
     * @return the next `SynBlockHeader` bytes to use for the following cmd 124 request, or null when
     *  the reply carries none (e.g. the file is already complete).
     */
    fun parseReply(payload: ByteArray): ByteArray? {
        if (payload.size < MIN_REPLY_SIZE) {
            throw MalformedPayloadException("cmd 125 reply is ${payload.size} bytes, need at least $MIN_REPLY_SIZE")
        }
        val reader = ByteReader(payload)
        reader.u8() // Opaque byte 0; see KDoc.
        val nextHeaderLen = reader.u8()
        return if (nextHeaderLen > 0) reader.bytes(nextHeaderLen) else null
    }

    private const val MIN_REPLY_SIZE = 2
}
