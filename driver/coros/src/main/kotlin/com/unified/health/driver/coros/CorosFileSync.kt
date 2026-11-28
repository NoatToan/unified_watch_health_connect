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

    data object Daily : CorosSyncWorkItem {
        override val dataIndex = DAILY_DATA_INDEX
        override val fileKey = "daily"
    }

    companion object {
        /**
         * [V] DeepSeek re-read of `uc/z0.java:36,56,74,78` and `version2/m0.java:502,533`
         * (`scratchpad/sport_index_ack.log`, settling the open question an earlier re-read had only
         * flagged as a side observation): the cmd 124/125 `data_index` byte for a sport file is the
         * *literal tag* of the cmd 186 reply entry it came from, not a fixed `0` — every tag-88
         * (`SynFileInfo`) entry's `file_id_arr` elements each become their own transfer, all sharing
         * `data_index = 88`, distinguished from one another only by the `DeviceFileInfo` (`file_type`,
         * `file_id`) trailer on the 124 request / 125 ack, never by `data_index` itself. There is no
         * `new uc.f1(0)` anywhere in the recovered sources. v1 only ever lists `SynFileType.SPORT`
         * (tag 88, `file_type == 0`) entries as work items ([queryAndListSportFiles]); any other cmd
         * 186 entry tag (e.g. 89 or a record entry) would need its *own* tag as `data_index` and a
         * `SynBlockHeader`-only identity instead of a `DeviceFileInfo` — [CorosBlockTransfer] already
         * supports that shape generically, but nothing here constructs a work item for it (brief item
         * 2b: "voice/sysinfo/syslog skipped").
         */
        const val SPORT_DATA_INDEX = 88

        /** `version2/j0.java:20` [V] (`scratchpad/sport_index_ack.log`): hardcoded, never looked up from a cmd 186 reply. */
        const val DAILY_DATA_INDEX = 5
    }
}

/**
 * The sync engine `CorosSession.sync()` delegates to once [CorosHoldBackFlag.HISTORY_SYNC_ENABLED]
 * is on (task brief item 2): cmd 186 header query for sport files, cmd 124/125 block transfer per
 * file via [CorosBlockTransfer], daily (index 5) fetched directly with no header query (§1.9), and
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
 * re-requested at all (Garmin-style whole-file dedup, `GarminFileSync`'s own KDoc) — this driver
 * never re-derives "already fully synced" purely from the watch's own `block_exsit` signal the way
 * the vendor app does, which is a deliberate simplification (see the final report).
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
        val completed = loadCompletedSportFileIds().toMutableSet()

        val sportFileIds = queryAndListSportFiles(lastSyncHeader)
        progress.report(DIRECTORY_SHARE, "Đang kiểm tra dữ liệu trên đồng hồ...")

        val workItems: List<CorosSyncWorkItem> = sportFileIds.map { CorosSyncWorkItem.Sport(SPORT_FILE_TYPE, it) } + CorosSyncWorkItem.Daily
        var delivered = 0
        workItems.forEachIndexed { index, item ->
            progress.report(
                DIRECTORY_SHARE + (1f - DIRECTORY_SHARE) * index / workItems.size,
                "Đang tải dữ liệu từ đồng hồ (${index + 1}/${workItems.size})...",
            )
            if (item is CorosSyncWorkItem.Sport && item.fileId in completed) return@forEachIndexed
            try {
                val outcome = downloadOne(item)
                delivered += deliver(item, outcome.bytes, sink)
                if (item is CorosSyncWorkItem.Sport) {
                    completed += item.fileId
                    saveCompletedSportFileIds(completed)
                    lastSyncHeader = withUpdatedHeader(lastSyncHeader, item.fileId, outcome.lastHeader)
                    saveLastSyncHeader(lastSyncHeader)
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

    private suspend fun queryAndListSportFiles(lastSyncHeader: LastSyncHeader): List<Int> {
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
            CorosSyncHeaderQuery.sportFileIds(response).filter { (fileType, _) -> fileType == SPORT_FILE_TYPE }.map { it.second }
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "cmd 186 header query failed (${e.message}); sport files skipped this sync")
            emptyList()
        } catch (e: GattException) {
            Log.w(TAG, "cmd 186 header query failed (${e.message}); sport files skipped this sync")
            emptyList()
        }
    }

    private suspend fun downloadOne(item: CorosSyncWorkItem): CorosBlockTransfer.DownloadOutcome {
        val initialVariant = when (item) {
            is CorosSyncWorkItem.Sport -> CorosBlockRequestCodec.RequestVariant.File(item.fileType, item.fileId)
            CorosSyncWorkItem.Daily -> CorosBlockRequestCodec.RequestVariant.None
        }
        return blockTransfer.download(item.fileKey, item.dataIndex, CorosSyncMode.AUTO_BACKGROUND, initialVariant)
    }

    private suspend fun deliver(item: CorosSyncWorkItem, bytes: ByteArray, sink: HealthRecordSink): Int {
        val now = clock.instant()
        return when (item) {
            is CorosSyncWorkItem.Sport -> {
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
    }
}
