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
     * Builds the cmd 125 request: `new_file_offset i32 LE, ack_status u8, data_index u8, extra` (§1.6
     * [V] DeepSeek re-read of `uc/f1.java:487-531,517-526`, `rea-output/coros/spec/qa/sport_index_ack.log`).
     * [extra] mirrors [CorosBlockRequestCodec.RequestVariant] because it is the same per-transfer
     * identity marker the 124 request carries, with one difference in priority: here `File` always
     * wins over `Header` when both would apply (the log's own worked examples — `DeviceFileInfo F !=
     * null` is checked *before* `SynBlockHeader z != null` for this payload, the opposite order from
     * the 124 request's own variant selection, see [CorosBlockTransfer]'s KDoc).
     *
     * - `File(fileType, fileId)`: `i32 file_type LE, i32 file_id LE` (14-byte payload total) — a
     *   tag-88 (`SynFileInfo`/`DeviceFileInfo`) sport-file transfer, every ack, not just the first.
     * - `Header(bytes)`: `u8 header_len, header` — a record-entry transfer that currently has a
     *   `SynBlockHeader` to report (its `DeviceFileInfo` is always null, so `File` never applies here).
     * - `None`: nothing appended (6-byte payload) — daily, and a record-entry transfer before it has
     *   earned its first header.
     */
    fun buildAck(
        newFileOffset: Int,
        status: Int,
        dataIndex: Int,
        extra: CorosBlockRequestCodec.RequestVariant = CorosBlockRequestCodec.RequestVariant.None,
    ): ByteArray {
        val writer = ByteWriter(14).u32le(newFileOffset.toLong()).u8(status).u8(dataIndex)
        when (extra) {
            is CorosBlockRequestCodec.RequestVariant.None -> Unit
            is CorosBlockRequestCodec.RequestVariant.File -> writer.u32le(extra.fileType.toLong()).u32le(extra.fileId.toLong())
            is CorosBlockRequestCodec.RequestVariant.Header -> writer.u8(extra.bytes.size).bytes(extra.bytes)
        }
        return writer.toByteArray()
    }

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
