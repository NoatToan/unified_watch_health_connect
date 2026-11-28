package com.unified.health.driver.coros

import android.util.Log
import com.unified.health.core.ble.HealthRecordSink
import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.SyncProgress
import com.unified.health.core.ble.driver.SyncRequest
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.WearableVendor
import com.unified.health.driver.coros.codec.daily.CorosDailyDecoder
import com.unified.health.driver.coros.codec.sport.CorosSportFileDecoder
import com.unified.health.driver.coros.codec.sync.CorosBlockRequestCodec
import com.unified.health.driver.coros.codec.sync.CorosSyncHeaderQuery
import com.unified.health.driver.coros.codec.sync.CorosSyncMode
import com.unified.health.driver.coros.proto.LastSyncHeader
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.transport.CorosCommandChannel
import java.io.IOException
import java.time.Clock

/** Which data-channel file one [CorosFileSync] work item is. */
private sealed interface CorosSyncWorkItem {
    val dataIndex: Int
    val fileKey: String

    data class Sport(val fileType: Int, val fileId: Int) : CorosSyncWorkItem {
        override val dataIndex = SPORT_DATA_INDEX
        override val fileKey = "sport:$fileType:$fileId"
    }

    /**
     * A cmd 186 "record" entry (any reply tag other than 88, including 89) whose own
     * `SynRecordInfo` already hands over a complete `SynBlockHeader` — unlike [Sport], there is no
     * `DeviceFileInfo` at all, so [header] both seeds the very first 124 request (as a
     * [CorosBlockRequestCodec.RequestVariant.Header], not [CorosBlockRequestCodec.RequestVariant.File])
     * and anchors [fileKey]'s dedupe identity.
     *
     * [V] DeepSeek re-read of `uc/f1.java:1443-1456`/`vc/h.java:122-183`/`SyncParamKt.java:51-54`
     * (`rea-output/coros/spec/qa/record_entry_identity.log`, Q1, asked specifically because an earlier pass had
     * only guessed `block_header.file_index`/`block_id` as plausible candidates): the vendor's own
     * cross-sync "same item" identity for a non-tag-89 record is `start_utc + sport_type +
     * random_flag + device_type + device_id` (`SyncParamKt.getSportName`) plus the block `index` —
     * **not** `file_index` (tag-89-only, part of a filename, never used for an ordinary record) or
     * `block_id` (a version/progress counter bumped as a record advances, never an item id — zero
     * non-generated-code call sites use it as one). [fileKey] reuses that five-field tuple, applied
     * uniformly to every tag including 89 for simplicity (v1 does not replicate tag 89's own,
     * slightly different filename-based vendor cache), so a record entry can never collide with a
     * tag-88 sport file's own `fileId`-keyed identity.
     */
    data class SportRecord(val tag: Int, val header: SynBlockHeader) : CorosSyncWorkItem {
        override val dataIndex = tag
        override val fileKey =
            "record:$tag:${header.start_utc}:${header.sport_type}:${header.random_flag}:${header.device_type}:${header.device_id}"
    }

    data object Daily : CorosSyncWorkItem {
        override val dataIndex = DAILY_DATA_INDEX
        override val fileKey = "daily"
    }

    companion object {
        /**
         * [V] DeepSeek re-read of `uc/z0.java:36,56,74,78` and `version2/m0.java:502,533`
         * (`rea-output/coros/spec/qa/sport_index_ack.log`, settling the open question an earlier re-read had only
         * flagged as a side observation): the cmd 124/125 `data_index` byte for a sport file is the
         * *literal tag* of the cmd 186 reply entry it came from, not a fixed `0` — every tag-88
         * (`SynFileInfo`) entry's `file_id_arr` elements each become their own transfer, all sharing
         * `data_index = 88`, distinguished from one another only by the `DeviceFileInfo` (`file_type`,
         * `file_id`) trailer on the 124 request / 125 ack, never by `data_index` itself. There is no
         * `new uc.f1(0)` anywhere in the recovered sources.
         */
        const val SPORT_DATA_INDEX = 88

        /** `version2/j0.java:20` [V] (`rea-output/coros/spec/qa/sport_index_ack.log`): hardcoded, never looked up from a cmd 186 reply. */
        const val DAILY_DATA_INDEX = 5
    }
}

/**
 * The sync engine `CorosSession.sync()` delegates to once [CorosHoldBackFlag.HISTORY_SYNC_ENABLED]
 * is on (task brief item 2): cmd 186 header query for sport files — both tag-88 `SynFileInfo` files
 * and any other-tag `SynRecordInfo` record whose own header says `file_type == SPORT`
 * (`rea-output/coros/spec/qa/sport_index_ack.log` Q1) — cmd 124/125 block transfer per file via
 * [CorosBlockTransfer], daily (index 5) fetched directly with no header query (§1.9), and
 * incremental-sync state persisted through [credentials]/[credentialWriter] — the same per-device
 * store [CorosSession] already uses for the bind user id (see its own KDoc for why this, not a new
 * `core:ble` addition, is the "smallest addition").
 *
 * Incremental state is a single [LastSyncHeader] blob (`:driver:coros-proto`) under one credential
 * key, repurposed as a *local persistence format* rather than its original wire-protocol role (the
 * spec itself: "this v2 path serializes neither" `LastSyncHeader` nor `UserSyncHeader` over BLE,
 * §1.3) — [CredentialReader]/[CredentialWriter] expose no "list every stored key" operation, so one
 * blob covering every sport file index is the only way to track "which files have a resume header"
 * without a `core:ble` change. A sport file whose index is in [completedFileIds] is never
 * re-requested at all (Garmin-style whole-file dedup, `GarminFileSync`'s own KDoc); a record entry
 * gets the same whole-item dedup through a *separate* string-keyed set ([completedRecordKeys]) so
 * the two can never collide, but — unlike a tag-88 sport file — never gets a persisted per-entry
 * resume header at all: DeepSeek's own re-read (`rea-output/coros/spec/qa/record_entry_identity.log`, "practical
 * implication") shows the vendor's per-tag incremental-header cache slot really is keyed by the bare
 * `dataIndex`/tag alone, which for tag 88 would collide every sport file into one slot — the same
 * open question this file's own `SPORT_DATA_INDEX` KDoc already flagged, now with stronger evidence;
 * replicating it for record entries too is out of scope for this change, so v1 instead sends a
 * record entry's cmd-186-supplied header unmodified on the first request and otherwise behaves like
 * a from-scratch download every sync (safe, just not maximally bandwidth-efficient — this driver
 * never re-derives "already fully synced" purely from the watch's own `block_exsit` signal the way
 * the vendor app does either, a deliberate simplification already noted in the final report).
 *
 * `ForceOverrideMark` round-trips through the same blob (so a future "force a full re-sync" feature
 * has somewhere to persist its marks) but nothing in v1 ever sets one — out of scope, see brief item
 * 2d's own wording ("the first sync is a full sync" is still exactly what happens without it).
 */
internal class CorosFileSync(
    private val channel: CorosCommandChannel,
    private val blockTransfer: CorosBlockTransfer,
    private val credentials: CredentialReader,
    private val credentialWriter: CredentialWriter,
    private val clock: Clock,
) {
    suspend fun sync(request: SyncRequest, sink: HealthRecordSink, progress: SyncProgress): Int {
        progress.report(0f, "Đang kiểm tra dữ liệu trên đồng hồ...")
        var lastSyncHeader = loadLastSyncHeader()
        val completedSport = loadCompletedSportFileIds().toMutableSet()
        val completedRecords = loadCompletedRecordKeys().toMutableSet()

        val (sportFileIds, sportRecordHeaders) = queryWorkItemSources(lastSyncHeader)
        progress.report(DIRECTORY_SHARE, "Đang kiểm tra dữ liệu trên đồng hồ...")

        val workItems: List<CorosSyncWorkItem> =
            sportFileIds.map { CorosSyncWorkItem.Sport(SPORT_FILE_TYPE, it) } +
                sportRecordHeaders.map { (tag, header) -> CorosSyncWorkItem.SportRecord(tag, header) } +
                CorosSyncWorkItem.Daily
        var delivered = 0
        workItems.forEachIndexed { index, item ->
            progress.report(
                DIRECTORY_SHARE + (1f - DIRECTORY_SHARE) * index / workItems.size,
                "Đang tải dữ liệu từ đồng hồ (${index + 1}/${workItems.size})...",
            )
            val alreadySynced = when (item) {
                is CorosSyncWorkItem.Sport -> item.fileId in completedSport
                is CorosSyncWorkItem.SportRecord -> item.fileKey in completedRecords
                CorosSyncWorkItem.Daily -> false
            }
            if (alreadySynced) return@forEachIndexed
            try {
                val outcome = downloadOne(item)
                delivered += deliver(item, outcome.bytes, sink)
                when (item) {
                    is CorosSyncWorkItem.Sport -> {
                        completedSport += item.fileId
                        saveCompletedSportFileIds(completedSport)
                        lastSyncHeader = withUpdatedHeader(lastSyncHeader, item.fileId, outcome.lastHeader)
                        saveLastSyncHeader(lastSyncHeader)
                    }
                    is CorosSyncWorkItem.SportRecord -> {
                        completedRecords += item.fileKey
                        saveCompletedRecordKeys(completedRecords)
                    }
                    CorosSyncWorkItem.Daily -> Unit
                }
            } catch (e: CorosBlockTransferException) {
                Log.w(TAG, "Sync of ${item.fileKey} failed: ${e.message}")
            } catch (e: WearableProtocolException) {
                Log.w(TAG, "Sync of ${item.fileKey} failed: ${e.message}")
            } catch (e: GattException) {
                Log.w(TAG, "Sync of ${item.fileKey} failed: ${e.message}")
            }
        }

        progress.report(1f, "Hoàn tất")
        return delivered
    }

    /** @return `(tag-88 sport file ids, sport-type record (tag, header) pairs)` discovered by the cmd 186 query. */
    private suspend fun queryWorkItemSources(lastSyncHeader: LastSyncHeader): Pair<List<Int>, List<Pair<Int, SynBlockHeader>>> {
        val storedHeaderSlots = lastSyncHeader.block_headers.mapValues { it.value.encode() }
            // [I]: the cmd 186 request's per-entry key is a single byte; a real fileId may exceed
            // that range. TODO(coros-protocol): confirm against a real watch whether fileId truncation
            // to its low byte ever collides two different files' resume state in the SAME request.
            .mapKeys { it.key and 0xFF }
        return try {
            val payload = CorosSyncHeaderQuery.buildRequest(storedHeaders = storedHeaderSlots)
            val reply = channel.request(CMD_HEADER_QUERY, payload, timeoutMs = HEADER_QUERY_TIMEOUT_MS)
            val response = CorosSyncHeaderQuery.parseResponse(reply)
            if (response.warnings.isNotEmpty()) Log.w(TAG, "cmd 186 response warnings: ${response.warnings}")
            val sportFileIds = CorosSyncHeaderQuery.sportFileIds(response).filter { (fileType, _) -> fileType == SPORT_FILE_TYPE }.map { it.second }
            sportFileIds to CorosSyncHeaderQuery.sportRecordEntries(response)
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "cmd 186 header query failed (${e.message}); sport files skipped this sync")
            emptyList<Int>() to emptyList()
        } catch (e: GattException) {
            Log.w(TAG, "cmd 186 header query failed (${e.message}); sport files skipped this sync")
            emptyList<Int>() to emptyList()
        }
    }

    private suspend fun downloadOne(item: CorosSyncWorkItem): CorosBlockTransfer.DownloadOutcome {
        val initialVariant = when (item) {
            is CorosSyncWorkItem.Sport -> CorosBlockRequestCodec.RequestVariant.File(item.fileType, item.fileId)
            // The cmd 186 reply already handed over a complete header for this entry — sent
            // unmodified (this driver computes no `block_exsit` verdict of its own to rewrite it
            // with, unlike the vendor app; see this class's own KDoc).
            is CorosSyncWorkItem.SportRecord -> CorosBlockRequestCodec.RequestVariant.Header(item.header.encode())
            CorosSyncWorkItem.Daily -> CorosBlockRequestCodec.RequestVariant.None
        }
        return blockTransfer.download(item.fileKey, item.dataIndex, CorosSyncMode.AUTO_BACKGROUND, initialVariant)
    }

    private suspend fun deliver(item: CorosSyncWorkItem, bytes: ByteArray, sink: HealthRecordSink): Int {
        val now = clock.instant()
        return when (item) {
            // A record-entry sport activity is the same W4/block-191 file format as a tag-88 one
            // (brief item 2f's decoder makes no assumption about which cmd 186 shape produced the
            // bytes), so both go through the identical decode-and-store path.
            is CorosSyncWorkItem.Sport, is CorosSyncWorkItem.SportRecord -> {
                val decoded = CorosSportFileDecoder.decode(bytes)
                if (decoded.warnings.isNotEmpty()) Log.w(TAG, "Sport file ${item.fileKey} decode warnings: ${decoded.warnings}")
                sink.onRecords(listOf(HealthRecord.RawPayload(WearableVendor.COROS, SPORT_RAW_KIND, now, bytes)) + decoded.records)
                decoded.records.size
            }
            CorosSyncWorkItem.Daily -> {
                val decoded = CorosDailyDecoder.decode(bytes)
                if (decoded.warnings.isNotEmpty()) Log.w(TAG, "Daily decode warnings: ${decoded.warnings}")
                sink.onRecords(listOf(HealthRecord.RawPayload(WearableVendor.COROS, DAILY_RAW_KIND, now, bytes)) + decoded.records)
                decoded.records.size
            }
        }
    }

    private fun withUpdatedHeader(current: LastSyncHeader, fileId: Int, headerBytes: ByteArray?): LastSyncHeader {
        if (headerBytes == null) return current
        val header = try {
            SynBlockHeader.ADAPTER.decode(headerBytes)
        } catch (e: IOException) {
            Log.w(TAG, "Final SynBlockHeader for file $fileId did not decode (${e.message}); not persisted")
            return current
        }
        return current.copy(block_headers = current.block_headers + (fileId to header))
    }

    private suspend fun loadLastSyncHeader(): LastSyncHeader {
        val bytes = credentials.get(KEY_LAST_SYNC_HEADER) ?: return LastSyncHeader()
        return try {
            LastSyncHeader.ADAPTER.decode(bytes)
        } catch (e: IOException) {
            Log.w(TAG, "Stored LastSyncHeader did not decode (${e.message}); starting fresh (full sync)")
            LastSyncHeader()
        }
    }

    private suspend fun saveLastSyncHeader(header: LastSyncHeader) {
        credentialWriter.put(KEY_LAST_SYNC_HEADER, header.encode())
    }

    private suspend fun loadCompletedSportFileIds(): Set<Int> {
        val bytes = credentials.get(KEY_COMPLETED_SPORT_IDS) ?: return emptySet()
        if (bytes.size % 4 != 0) return emptySet()
        val reader = ByteReader(bytes)
        return buildSet { while (reader.hasRemaining) add(reader.s32le()) }
    }

    private suspend fun saveCompletedSportFileIds(ids: Set<Int>) {
        val writer = ByteWriter(ids.size * 4)
        ids.forEach { writer.u32le(it.toLong()) }
        credentialWriter.put(KEY_COMPLETED_SPORT_IDS, writer.toByteArray())
    }

    /**
     * A record entry's [CorosSyncWorkItem.SportRecord.fileKey] is already a self-delimiting string
     * (never containing a newline), unlike [KEY_COMPLETED_SPORT_IDS]'s fixed-width int encoding — a
     * newline-joined UTF-8 blob keeps this independent of (and so never colliding with) the sport
     * file id set, a *separate* credential key entirely, per this class's own KDoc.
     */
    private suspend fun loadCompletedRecordKeys(): Set<String> {
        val bytes = credentials.get(KEY_COMPLETED_RECORD_KEYS) ?: return emptySet()
        return bytes.toString(Charsets.UTF_8).split('\n').filterTo(mutableSetOf()) { it.isNotEmpty() }
    }

    private suspend fun saveCompletedRecordKeys(keys: Set<String>) {
        credentialWriter.put(KEY_COMPLETED_RECORD_KEYS, keys.joinToString("\n").toByteArray(Charsets.UTF_8))
    }

    companion object {
        private const val TAG = "CorosFileSync"
        private const val CMD_HEADER_QUERY = 186
        private const val HEADER_QUERY_TIMEOUT_MS = 30_000L // B §1.2: "sends one command-186 query and waits 30 s".

        /** `SynFileType.SYN_FILE_TYPE_SPORT`. */
        private const val SPORT_FILE_TYPE = 0

        const val SPORT_RAW_KIND = "coros.sport"
        const val DAILY_RAW_KIND = "coros.daily"

        /** Share of the progress bar given to the directory/header query. */
        private const val DIRECTORY_SHARE = 0.05f

        const val KEY_LAST_SYNC_HEADER = "coros.sync.last_header"
        const val KEY_COMPLETED_SPORT_IDS = "coros.sync.completed_sport_ids"
        const val KEY_COMPLETED_RECORD_KEYS = "coros.sync.completed_record_keys"
    }
}
