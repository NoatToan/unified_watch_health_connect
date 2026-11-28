package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.proto.SynFileInfo
import com.unified.health.driver.coros.proto.SynFileType
import com.unified.health.driver.coros.proto.SynRecordInfo
import java.io.IOException

/**
 * cmd 186 (0xBA) sync-header query (`B_sync_dataformats.md` §1.2 [V] `J:.../version2/l0.java:192-228`,
 * `J:uc/z0.java:24-89`). v1 always requests the vendor's own default file types `{0, 2, 3}` (brief
 * item 2b). Two shapes carry sport data: a tag-88 `SynFileInfo.file_id_arr` ([sportFileIds], their
 * cmd 124/125 `data_index` is the entry's own tag, `88`, not `file_type`/`file_id` — see
 * [com.unified.health.driver.coros.CorosFileSync.SPORT_DATA_INDEX]'s KDoc) and any other-tag entry
 * (including 89) whose `SynRecordInfo.block_header.file_type` is `SPORT` ([sportRecordEntries],
 * `data_index` = that entry's own tag — `rea-output/coros/spec/qa/sport_index_ack.log` Q1). Daily (index 5) never
 * goes through this query at all (§1.9); a non-sport record entry (voice note, sysinfo, syslog) is
 * parsed but ignored, same as before.
 */
internal object CorosSyncHeaderQuery {

    private const val SUM_CMD = 0x02
    private const val RESPONSE_MAGIC = 0x02
    private const val EXPECTED_STATUS = 1

    /** Every other tag (including 89, `SynRecordInfo`) decodes the same way; see [Entry.RecordInfo]. */
    private const val TAG_SYN_FILE_INFO = 88

    /** The vendor's own default requested types: SPORT(0), VOICE_NOTE_INDEX(2), SYSINFO_RECORD(3) (§1.2 [V]). */
    val DEFAULT_REQUESTED_TYPES: List<Int> = listOf(0, 2, 3)

    /**
     * Builds the cmd 186 request: `0x02, n_types, type[n_types]` then, only when [storedHeaders] is
     * non-empty, `n_headers, (file_index, header_len, header[header_len])×` (§1.2/§1.3). The
     * `n_headers` byte (and the whole repeat section) is omitted entirely — not sent as a zero — when
     * there is nothing stored yet, per the spec's own wording ("omitted when there are no saved
     * headers"); TODO(coros-protocol): confirm this against a real watch or HCI snoop log, since a
     * fixed-layout binary protocol more commonly still sends an explicit zero count.
     *
     * @param storedHeaders `fileId -> serialized SynBlockHeader bytes` this driver persisted from a
     *  previous sync (`CorosFileSync`'s incremental-sync state), one entry per previously-touched
     *  sport file. Named `file_index` on the wire (§1.3), which collides in name only with the
     *  unrelated `data_index`/cmd-186-entry-tag concept `CorosFileSync.SPORT_DATA_INDEX`'s KDoc
     *  describes — this map's own key is `fileId`, not that. TODO(coros-protocol): unconfirmed by the
     *  same evidence that settled `SPORT_DATA_INDEX`; verify against a real watch whether the wire
     *  `file_index` here is really keyed by `fileId` the way this driver assumes, given a hint in that
     *  same evidence that the vendor app may round-trip its own `data_index` through a same-named
     *  field elsewhere (`rea-output/coros/spec/qa/sport_index_ack.log`) — if so, every sport file sharing
     *  `data_index = 88` would collide under one stored-header slot, which this driver does not do.
     */
    fun buildRequest(types: List<Int> = DEFAULT_REQUESTED_TYPES, storedHeaders: Map<Int, ByteArray> = emptyMap()): ByteArray {
        val writer = ByteWriter(16 + storedHeaders.values.sumOf { it.size + 2 })
            .u8(SUM_CMD)
            .u8(types.size)
        types.forEach { writer.u8(it) }
        if (storedHeaders.isNotEmpty()) {
            writer.u8(storedHeaders.size)
            storedHeaders.forEach { (fileIndex, header) ->
                require(header.size <= 0xFF) { "Stored header for file index $fileIndex is ${header.size} bytes, more than a u8 length can carry" }
                writer.u8(fileIndex).u8(header.size).bytes(header)
            }
        }
        return writer.toByteArray()
    }

    /** One `(tag, payload)` entry from a cmd 186 response that this driver recognises. */
    sealed interface Entry {
        data class FileInfo(val info: SynFileInfo) : Entry
        data class RecordInfo(val info: SynRecordInfo, val tag: Int) : Entry
    }

    data class Response(val status: Int, val fileCount: Int, val entries: List<Entry>, val warnings: List<String>) {
        /** `status` must be 1 for a valid answer (§1.2); this driver still returns whatever it could parse otherwise. */
        val isOk: Boolean get() = status == EXPECTED_STATUS
    }

    /**
     * Parses `uc.z0`'s response shape: `status, 0x02, file_count, entry_count,
     * (tag, len, payload[len])×` (§1.2). `tag == 88` decodes as [SynFileInfo]; every other tag
     * (including 89) decodes as [SynRecordInfo] — a malformed individual entry is recorded as a
     * warning and skipped, never thrown, so one bad entry does not lose the whole response.
     */
    fun parseResponse(payload: ByteArray): Response {
        if (payload.size < MIN_RESPONSE_SIZE) {
            throw MalformedPayloadException("cmd 186 response is ${payload.size} bytes, need at least $MIN_RESPONSE_SIZE")
        }
        val reader = ByteReader(payload)
        val status = reader.u8()
        val magic = reader.u8()
        val warnings = mutableListOf<String>()
        if (magic != RESPONSE_MAGIC) warnings += "cmd 186 response magic byte was $magic, expected $RESPONSE_MAGIC"
        val fileCount = reader.u8()
        val entryCount = reader.u8()
        val entries = mutableListOf<Entry>()
        repeat(entryCount) {
            if (reader.remaining < 2) {
                warnings += "cmd 186 response truncated before entry $it of $entryCount"
                return@repeat
            }
            val tag = reader.u8()
            val length = reader.u8()
            if (reader.remaining < length) {
                warnings += "cmd 186 response entry $it (tag $tag) declares $length bytes, only ${reader.remaining} remain"
                return@repeat
            }
            val entryPayload = reader.bytes(length)
            try {
                entries += when (tag) {
                    TAG_SYN_FILE_INFO -> Entry.FileInfo(SynFileInfo.ADAPTER.decode(entryPayload))
                    else -> Entry.RecordInfo(SynRecordInfo.ADAPTER.decode(entryPayload), tag)
                }
            } catch (e: IOException) {
                // Wire throws okio.EOFException (an IOException) for a malformed embedded message;
                // one bad entry is a warning, never a reason to drop the whole response.
                warnings += "cmd 186 response entry $it (tag $tag) failed to decode: ${e.message}"
            }
        }
        return Response(status, fileCount, entries, warnings)
    }

    /** Every `(file_type, file_id)` pair this driver can act on: `SynFileInfo.file_id_arr` under `tag == 88`. */
    fun sportFileIds(response: Response): List<Pair<Int, Int>> =
        response.entries.filterIsInstance<Entry.FileInfo>()
            .flatMap { entry -> entry.info.file_id_arr.map { entry.info.file_type to it } }

    /**
     * Every `(tag, SynBlockHeader)` record entry — any reply tag other than 88, including 89 —
     * whose own `block_header.file_type` is `SPORT` (`rea-output/coros/spec/qa/sport_index_ack.log` Q1: "tag 89 →
     * `SyncParam(89, SynRecordInfo)`... any other tag t → `SyncParam(t, SynRecordInfo)`", both
     * synced by the vendor app; [com.unified.health.driver.coros.CorosFileSync] is the only caller
     * that decides which `file_type`s besides `SPORT` to skip). An entry with no `block_header` at
     * all cannot be classified (there is nothing to read `file_type` from) and is excluded — the
     * returned header is therefore always non-null, unlike [SynRecordInfo.block_header] itself.
     */
    fun sportRecordEntries(response: Response): List<Pair<Int, SynBlockHeader>> =
        response.entries.filterIsInstance<Entry.RecordInfo>()
            .mapNotNull { entry ->
                entry.info.block_header
                    ?.takeIf { it.file_type == SynFileType.SYN_FILE_TYPE_SPORT.value }
                    ?.let { entry.tag to it }
            }

    private const val MIN_RESPONSE_SIZE = 4
}
