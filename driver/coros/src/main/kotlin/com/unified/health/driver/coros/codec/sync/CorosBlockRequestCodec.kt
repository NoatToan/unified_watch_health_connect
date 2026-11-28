package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * cmd 124 (0x7C) block request/response (`B_sync_dataformats.md` §1.4/§1.5 [V]
 * `J:uc/f1.java:637-674,822-856`). Pure byte layout only: the request/response round trip itself
 * (timeouts, retries, CRC validation, data-channel receive) is [com.unified.health.driver.coros.CorosFileSync]'s job.
 */
internal object CorosBlockRequestCodec {

    /** `data-channel protocol version` byte, always 3 in every worked example (§1.4). */
    private const val PROTOCOL_VERSION = 3

    /** The 124 request's trailing variant: resuming with a known header, a brand-new file id, or (daily) neither. */
    sealed interface RequestVariant {
        data object None : RequestVariant
        data class Header(val bytes: ByteArray) : RequestVariant
        data class File(val fileType: Int, val fileId: Int) : RequestVariant
    }

    /**
     * Builds the cmd 124 request payload: `dataIndex, offset, syncMode, nowDeviceSeconds, tz15, 3`
     * plus [variant] (§1.4; exactly the layout task brief item 2c quotes). [nowDeviceSeconds] is the
     * phone's current time already converted to the device epoch
     * ([com.unified.health.driver.coros.codec.CorosTimePayloads.toDeviceEpochSeconds]).
     */
    fun buildRequest(
        dataIndex: Int,
        offset: Int,
        syncMode: CorosSyncMode,
        nowDeviceSeconds: Long,
        timezoneQuarterHours: Int,
        variant: RequestVariant,
    ): ByteArray {
        val writer = ByteWriter(32)
            .u8(dataIndex)
            .u32le(offset.toLong())
            .u8(syncMode.wireValue)
            .u32le(nowDeviceSeconds)
            .u8(timezoneQuarterHours)
            .u8(PROTOCOL_VERSION)
        when (variant) {
            is RequestVariant.None -> Unit
            is RequestVariant.Header -> {
                require(variant.bytes.size <= 0xFF) { "Header is ${variant.bytes.size} bytes, more than a u8 length can carry" }
                writer.u8(variant.bytes.size).bytes(variant.bytes)
            }
            is RequestVariant.File -> writer.u32le(variant.fileType.toLong()).u32le(variant.fileId.toLong())
        }
        return writer.toByteArray()
    }

    /**
     * One cmd 124 reply, a.k.a. "block descriptor" (§1.5). Offsets below are payload-relative (the
     * spec's own frame-byte numbers minus 2, since [com.unified.health.driver.coros.transport.CorosCommandChannel.request]
     * already strips the `[cmd, ret-or-remaining]` frame header before a caller sees the payload —
     * the same convention [com.unified.health.driver.coros.codec.CorosDeviceProfileCodec] and
     * [com.unified.health.driver.coros.codec.CorosTimePayloads] already rely on).
     *
     * @property dataAddress payload offset 0-3 (i32 LE); not otherwise used by this driver.
     * @property blockSize payload offset 4-5 (u16 LE); `q` in the spec. 0 means "4096, same as the default" (§1.4).
     * @property remainingSize payload offset 6-9 (i32 LE); `m` in the spec.
     * @property blockCrc16 payload offset 10-11 (u16 LE).
     * @property status payload offset 12 (u8); nonzero = error.
     * @property packetCountR payload offset 14 (u8); `R`, the data-channel ack modulus, when >= 1 (§1.1/§1.6).
     * @property dataIndex payload offset 15 (u8); must equal the requested [buildRequest] `dataIndex`.
     * @property supportIndex payload offset 16 (u8); see [com.unified.health.driver.coros.codec.CorosDataChannelHeader.from].
     * @property hasOriginal payload offset 17 (u8); `== 1` means "use header/next data" — this driver's
     *  block_exsit-skip signal (brief item 2c "Skip block_exsit = 1"): the watch already has this
     *  block as far as it is concerned, so no data-channel bytes follow for it this round — advance by
     *  [blockSize] and move straight to [nextHeader] for the next request (`CorosFileSync`).
     * @property nextHeader payload offset 18 (length byte) + following bytes: a serialized
     *  `SynBlockHeader` (`:driver:coros-proto`) to use for the *next* 124 request, or null when absent.
     */
    data class BlockDescriptor(
        val dataAddress: Int,
        val blockSize: Int,
        val remainingSize: Int,
        val blockCrc16: Int,
        val status: Int,
        val packetSizeHint: Int,
        val packetCountR: Int,
        val dataIndex: Int,
        val supportIndex: Int,
        val hasOriginal: Boolean,
        val nextHeader: ByteArray?,
    ) {
        /** `q == 0 && m == 0` terminates the file with "no (more) data" (§1.5), a normal end-of-file, not an error. */
        val isEndOfFile: Boolean get() = blockSize == 0 && remainingSize == 0

        /** Effective block size for this round: a 0 in the reply still means the 4096 default (§1.4). */
        val effectiveBlockSize: Int get() = if (blockSize > 0) blockSize else DEFAULT_BLOCK_SIZE

        companion object {
            const val DEFAULT_BLOCK_SIZE = 4096
        }
    }

    fun parseResponse(payload: ByteArray): BlockDescriptor {
        if (payload.size < MIN_RESPONSE_SIZE) {
            throw MalformedPayloadException("cmd 124 response is ${payload.size} bytes, need at least $MIN_RESPONSE_SIZE")
        }
        val reader = ByteReader(payload)
        val dataAddress = reader.s32le()
        val blockSize = reader.u16le()
        val remainingSize = reader.s32le()
        val blockCrc16 = reader.u16le()
        val status = reader.u8()
        val packetSizeHint = reader.u8()
        val packetCountR = reader.u8()
        val dataIndex = reader.u8()
        val supportIndex = reader.u8()
        val hasOriginal = reader.u8() == 1
        val nextHeaderLen = reader.u8()
        val nextHeader = if (nextHeaderLen > 0) reader.bytes(nextHeaderLen) else null
        return BlockDescriptor(
            dataAddress, blockSize, remainingSize, blockCrc16, status,
            packetSizeHint, packetCountR, dataIndex, supportIndex, hasOriginal, nextHeader,
        )
    }

    /** Fixed prefix (dataIndex..version) + the one-byte `next_header_len` that always follows `has_original`. */
    private const val MIN_RESPONSE_SIZE = 19
}
