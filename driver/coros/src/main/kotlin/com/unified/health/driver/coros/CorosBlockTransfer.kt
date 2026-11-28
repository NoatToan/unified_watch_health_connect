package com.unified.health.driver.coros

import android.util.Log
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.driver.coros.codec.CorosDataChannelHeader
import com.unified.health.driver.coros.codec.CorosJamCrc32
import com.unified.health.driver.coros.codec.CorosTimePayloads
import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16
import com.unified.health.driver.coros.codec.sync.CorosBlockAckCodec
import com.unified.health.driver.coros.codec.sync.CorosBlockRequestCodec
import com.unified.health.driver.coros.codec.sync.CorosSyncMode
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.transport.CorosCommandChannel
import com.unified.health.driver.coros.transport.CorosDataChannel
import java.io.IOException
import java.time.Clock

/** One file's block transfer failed after exhausting its retries, or the watch reported a protocol error. */
internal class CorosBlockTransferException(val fileKey: String, message: String) : WearableProtocolException(message)

/**
 * cmd 124/125 block-transfer engine for one file (`B_sync_dataformats.md` §1.4-§1.6, task brief item
 * 2c): requests blocks until the watch reports end-of-file, validates each one's CRC (JAMCRC when the
 * header's own `block_crc32` is non-zero, else CRC16-CCITT-FALSE), retries a bad block up to
 * [MAX_BLOCK_ATTEMPTS] times, and persists progress into [partials] after every accepted block so a
 * later attempt — on a fresh [com.unified.health.driver.coros.CorosSession] after a reconnect — can
 * resume instead of starting over (brief item 2c "resume after a disconnect mid-file").
 *
 * [timezoneQuarterHours] and the clock are read fresh on every block request, like
 * [com.unified.health.driver.coros.transport.CorosTimeKeeper] does, so this does not go stale across
 * a long multi-block download.
 *
 * Variant selection per request (`f1.g()`'s `z`/`F` fields, `J:uc/f1.java:637-667` [V], re-read via
 * DeepSeek on 2026-11-29, `rea-output/coros/spec/qa/ts_block124_variant.log`): a sport (`FILE`) transaction's
 * `file_type`/`file_id` are attached to *every* headerless request, including the one that probes for
 * end-of-file right after the last block was ACKed — not just the first request, which this engine
 * got wrong before that re-read (`NONE` is only ever valid for the daily transaction, which never has
 * a `DeviceFileInfo`). `HEADER` still pre-empts `FILE` whenever a resume header is available, matching
 * `f1.java`'s own `else if` priority (header, then file, else nothing).
 *
 * `dataIndex` itself is **not** a fixed constant per file kind the way an earlier version of this
 * engine assumed: a second DeepSeek re-read (`J:uc/z0.java:36,56,74,78`, `J:version2/m0.java:502,533`
 * [V], `rea-output/coros/spec/qa/sport_index_ack.log`) found it is the literal tag byte of the cmd 186 reply entry
 * this transfer came from — `88` for every tag-88 (`SynFileInfo`/`DeviceFileInfo`) sport file
 * regardless of its `file_id` (never `0`), the entry's own tag for any other (record) entry, and the
 * hardcoded `5` for daily (no cmd 186 query at all). This class stays agnostic to which of those a
 * given [download] call is for — the caller ([CorosFileSync]) passes the right `dataIndex` in, and
 * [DownloadOutcome]/the `fileInfo`/`headerBytes` identity split above already cover a record entry's
 * header-only identification the same way a resumed sport file's does.
 */
internal class CorosBlockTransfer(
    private val channel: CorosCommandChannel,
    private val dataChannel: CorosDataChannel,
    private val partials: CorosPartialFileCache,
    private val clock: Clock,
    private val timezoneQuarterHours: () -> Int,
) {
    /** @property lastHeader the final `SynBlockHeader` bytes the watch handed back; persisted by the caller for the next cmd 186 query. */
    data class DownloadOutcome(val bytes: ByteArray, val lastHeader: ByteArray?)

    /**
     * Downloads one file completely, resuming from [CorosPartialFileCache] when [fileKey] already has
     * a partial entry. [initialVariant] is used for the very first request only when there is nothing
     * to resume from (a brand-new file: [CorosBlockRequestCodec.RequestVariant.File] for a sport file,
     * [CorosBlockRequestCodec.RequestVariant.None] for daily, §1.9).
     */
    suspend fun download(
        fileKey: String,
        dataIndex: Int,
        syncMode: CorosSyncMode,
        initialVariant: CorosBlockRequestCodec.RequestVariant,
    ): DownloadOutcome {
        // Permanent for the whole transfer (never reassigned): a tag-88 (`DeviceFileInfo`) sport file
        // keeps its file_type/file_id for its entire life (this class's KDoc); a record-entry transfer
        // or daily has none, and identifies itself with whatever `headerBytes` currently holds instead
        // (dynamic, round to round) — see [CorosBlockAckCodec.buildAck]'s KDoc for why both the 124
        // request and the 125 ack need this same distinction, in two different priority orders.
        val fileInfo = initialVariant as? CorosBlockRequestCodec.RequestVariant.File
        val resumed = partials.get(fileKey)
        val buffer = GrowableBuffer(resumed?.bytes)
        var offset = buffer.size
        var headerBytes = resumed?.header
        var sentFirstRequest = headerBytes != null

        while (true) {
            // Captured before this round's request/ack reassign it, so the ack below reports whatever
            // header this exact round's request was built from (or null, for a fresh record-entry
            // transfer's first round, or daily, which never has one at all).
            val headerForAck = headerBytes
            val variant = when {
                headerBytes != null -> CorosBlockRequestCodec.RequestVariant.Header(headerBytes)
                // A sport (FILE) transaction keeps its file_type/file_id for its whole life (see this
                // class's KDoc); only a daily (NONE) transaction's one-time initial request falls
                // through to the plain NONE case below once it has already been sent once.
                fileInfo != null -> fileInfo
                !sentFirstRequest -> initialVariant
                else -> CorosBlockRequestCodec.RequestVariant.None
            }
            sentFirstRequest = true
            val descriptor = requestBlock(dataIndex, offset, syncMode, variant)
            if (descriptor.dataIndex != dataIndex) {
                throw CorosBlockTransferException(fileKey, "cmd 124 replied data_index ${descriptor.dataIndex}, expected $dataIndex")
            }
            if (descriptor.status != 0) {
                throw CorosBlockTransferException(fileKey, "cmd 124 replied status ${descriptor.status}")
            }
            if (descriptor.isEndOfFile) break

            val blockSize = blockSizeFor(descriptor)
            // §1.6's "the header's own block_crc32" is *this* response's nextHeader (the one paired
            // with the data-channel bytes about to arrive this round), not the header we may have
            // just sent as our own request's resume marker — those are two different rounds' headers.
            // An earlier version of this line read it from the outgoing request's variant instead,
            // which only ever carried a non-zero block_crc32 by accident, never by design.
            val expectedCrc32 = descriptor.nextHeader?.let { decodeHeaderCrc32(it) }

            if (descriptor.hasOriginal) {
                // block_exsit skip (brief item 2c, "skip block_exsit=1 (advance by block_size)"): the
                // watch reports we already have this block, so it sends no data-channel bytes for it
                // this round.
                //
                // TODO(coros-protocol): this driver has no independent source for a skipped block's
                // real bytes — [CorosPartialFileCache] never outlives a *completed* download (cleared
                // below), so "already have it" can only be true for a reason outside this cache's own
                // lifecycle (e.g. the watch's bookkeeping of an earlier ACK racing a disconnect, so it
                // believes we are further along than we locally recorded). An earlier version of this
                // branch required `buffer` to already cover the skipped span before honouring the
                // skip at all, which made it unreachable dead code given `offset`/`buffer.size` always
                // advance in lockstep elsewhere in this loop. Until real-watch/HCI evidence says
                // otherwise, the skipped span is zero-filled so the file stays the right *length* for
                // the decoder (and `offset` stays in lockstep with `buffer.size`) rather than silently
                // desynchronising the two or refusing to advance at all — a placeholder, not a
                // confirmed-correct reconstruction of that span's bytes.
                buffer.append(ByteArray(blockSize))
                offset += blockSize
                headerBytes = descriptor.nextHeader
                partials.put(fileKey, CorosPartialFileCache.Partial(buffer.toByteArray(), headerBytes))
                continue
            }

            val ackExtra = ackExtra(fileInfo, headerForAck)
            val blockBytes = receiveBlockWithRetries(fileKey, dataIndex, offset, descriptor, blockSize, expectedCrc32, ackExtra)
            buffer.append(blockBytes)
            offset += blockBytes.size
            headerBytes = sendAck(dataIndex, offset, CorosBlockAckCodec.ACK_STATUS_ACCEPT, ackExtra)
            partials.put(fileKey, CorosPartialFileCache.Partial(buffer.toByteArray(), headerBytes))
            // f1.d(): when this block was already known (from its own descriptor) to carry all the
            // remaining data, and the ack reply carried no further header, the real app stops right
            // here rather than sending one more (redundant) 124 request purely to hear "no more data".
            if (descriptor.remainingSize in 1..blockSize && headerBytes == null) break
        }

        partials.clear(fileKey)
        return DownloadOutcome(buffer.toByteArray(), headerBytes)
    }

    private suspend fun requestBlock(
        dataIndex: Int,
        offset: Int,
        syncMode: CorosSyncMode,
        variant: CorosBlockRequestCodec.RequestVariant,
    ): CorosBlockRequestCodec.BlockDescriptor {
        val payload = CorosBlockRequestCodec.buildRequest(
            dataIndex = dataIndex,
            offset = offset,
            syncMode = syncMode,
            nowDeviceSeconds = CorosTimePayloads.toDeviceEpochSeconds(clock.instant()),
            timezoneQuarterHours = timezoneQuarterHours(),
            variant = variant,
        )
        val reply = channel.request(CMD_BLOCK_REQUEST, payload, timeoutMs = BLOCK_REQUEST_TIMEOUT_MS)
        return try {
            CorosBlockRequestCodec.parseResponse(reply)
        } catch (e: MalformedPayloadException) {
            throw WearableProtocolException("Malformed cmd 124 response (${reply.size} bytes): ${e.message}", e)
        }
    }

    /**
     * Reads this block's data-channel bytes, retrying up to [MAX_BLOCK_ATTEMPTS] times total on a
     * CRC mismatch or a data-channel timeout (§1.6: "re-acks/retries" on failure). A failed attempt
     * sends cmd 125 with [CorosBlockAckCodec.ACK_STATUS_RETRY] ("retry same header") before trying
     * the data channel again — the same request is not re-sent, matching the spec's own "retry same
     * header" wording.
     */
    private suspend fun receiveBlockWithRetries(
        fileKey: String,
        dataIndex: Int,
        currentOffset: Int,
        descriptor: CorosBlockRequestCodec.BlockDescriptor,
        blockSize: Int,
        expectedCrc32: Long?,
        ackExtra: CorosBlockRequestCodec.RequestVariant,
    ): ByteArray {
        val header = CorosDataChannelHeader.from(descriptor.supportIndex)
        var lastFailure = "unknown failure"
        repeat(MAX_BLOCK_ATTEMPTS) { attempt ->
            val data = try {
                dataChannel.receiveBlock(blockSize, header, descriptor.packetCountR, DATA_CHANNEL_TIMEOUT_MS)
            } catch (e: WearableProtocolException) {
                lastFailure = e.message ?: "data-channel timeout"
                if (attempt < MAX_BLOCK_ATTEMPTS - 1) sendAckQuietly(dataIndex, currentOffset, CorosBlockAckCodec.ACK_STATUS_RETRY, ackExtra)
                return@repeat
            }
            if (crcValid(data, expectedCrc32, descriptor.blockCrc16)) return data
            lastFailure = "CRC mismatch"
            if (attempt < MAX_BLOCK_ATTEMPTS - 1) sendAckQuietly(dataIndex, currentOffset, CorosBlockAckCodec.ACK_STATUS_RETRY, ackExtra)
        }
        throw CorosBlockTransferException(fileKey, "Block at offset $currentOffset failed after $MAX_BLOCK_ATTEMPTS attempts ($lastFailure)")
    }

    /** [CorosBlockAckCodec.buildAck]'s `extra`: `File` (the transfer's own, permanent identity) always
     *  wins over `Header` (this round's, possibly null) — see that function's own KDoc for why the
     *  priority is reversed from the 124 request's. */
    private fun ackExtra(fileInfo: CorosBlockRequestCodec.RequestVariant.File?, headerBytes: ByteArray?): CorosBlockRequestCodec.RequestVariant =
        fileInfo ?: headerBytes?.let { CorosBlockRequestCodec.RequestVariant.Header(it) } ?: CorosBlockRequestCodec.RequestVariant.None

    private suspend fun sendAck(dataIndex: Int, offset: Int, status: Int, extra: CorosBlockRequestCodec.RequestVariant): ByteArray? {
        val payload = CorosBlockAckCodec.buildAck(offset, status, dataIndex, extra)
        val reply = channel.request(CMD_BLOCK_ACK, payload, timeoutMs = BLOCK_ACK_TIMEOUT_MS)
        return try {
            CorosBlockAckCodec.parseReply(reply)
        } catch (e: MalformedPayloadException) {
            Log.w(TAG, "Malformed cmd 125 reply (${reply.size} bytes): ${e.message}")
            null
        }
    }

    private suspend fun sendAckQuietly(dataIndex: Int, offset: Int, status: Int, extra: CorosBlockRequestCodec.RequestVariant) {
        try {
            sendAck(dataIndex, offset, status, extra)
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "cmd 125 retry-ack failed: ${e.message}")
        } catch (e: GattException) {
            Log.w(TAG, "cmd 125 retry-ack failed: ${e.message}")
        }
    }

    private fun blockSizeFor(descriptor: CorosBlockRequestCodec.BlockDescriptor): Int {
        val nominal = descriptor.effectiveBlockSize
        return if (descriptor.remainingSize in 1 until nominal) descriptor.remainingSize else nominal
    }

    /** `SynBlockHeader.block_crc32`, or null when the header is malformed or the field is 0 ("use CRC16 instead", §1.6). */
    private fun decodeHeaderCrc32(headerBytes: ByteArray): Long? = try {
        SynBlockHeader.ADAPTER.decode(headerBytes).block_crc32.toLong().and(0xFFFFFFFFL).takeIf { it != 0L }
    } catch (e: IOException) {
        null
    }

    private fun crcValid(data: ByteArray, expectedCrc32: Long?, blockCrc16: Int): Boolean =
        if (expectedCrc32 != null) {
            CorosJamCrc32.compute(data) == expectedCrc32
        } else {
            CorosDailyCrc16.compute(data) == blockCrc16
        }

    /** Append-only byte buffer seeded from an optional resume prefix. */
    private class GrowableBuffer(seed: ByteArray?) {
        private var buffer = seed?.copyOf() ?: ByteArray(0)
        var size = seed?.size ?: 0
            private set

        fun append(data: ByteArray) {
            if (data.isEmpty()) return
            if (size + data.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + data.size, MIN_BUFFER_CAPACITY))
            data.copyInto(buffer, size)
            size += data.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(size)
    }

    private companion object {
        const val TAG = "CorosBlockTransfer"
        const val CMD_BLOCK_REQUEST = 124
        const val CMD_BLOCK_ACK = 125

        /** §1.4: "Request timeout 1 s". */
        const val BLOCK_REQUEST_TIMEOUT_MS = 1_000L
        const val BLOCK_ACK_TIMEOUT_MS = 1_000L

        /** Longest silence tolerated for one block's worth of data-channel fragments. */
        const val DATA_CHANNEL_TIMEOUT_MS = 10_000L

        /** Brief item 2c: "at most 3 retries per block then a typed error" — 3 total attempts. */
        const val MAX_BLOCK_ATTEMPTS = 3
        const val MIN_BUFFER_CAPACITY = 16
    }
}
