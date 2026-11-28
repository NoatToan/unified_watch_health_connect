package com.unified.health.driver.coros

import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.SyncRequest
import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.testing.RecordingSink
import com.unified.health.driver.coros.codec.CorosJamCrc32
import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16
import com.unified.health.driver.coros.codec.sport.w4Block
import com.unified.health.driver.coros.codec.sync.CorosBlockAckCodec
import com.unified.health.driver.coros.proto.FieldType
import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.FieldValueType
import com.unified.health.driver.coros.proto.SportItemPb
import com.unified.health.driver.coros.proto.SportSummaryPb
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.proto.SynFileType
import com.unified.health.driver.coros.testing.FakeCorosWatch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Session-level tests of the cmd 124/125/186 sync engine ([CorosFileSync]/[CorosBlockTransfer]),
 * scripted through [FakeCorosWatch] exactly like [CorosSessionTest]: a full sport+daily sync, resuming
 * a partial download, CRC retry/exhaustion, incremental per-file headers, and the D-112 hold-back
 * flag. [CorosBlockTransferTest] covers the typed-exception and block_exsit outcomes more precisely,
 * one level down.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CorosFileSyncTest {

    private class FakeCredentialStore(seed: Map<String, ByteArray> = emptyMap()) : CredentialReader, CredentialWriter {
        private val values = seed.toMutableMap()
        override suspend fun get(key: String): ByteArray? = values[key]
        override suspend fun put(key: String, value: ByteArray) {
            values[key] = value
        }
        override suspend fun remove(key: String) {
            values.remove(key)
        }
    }

    private fun TestScope.config(
        store: FakeCredentialStore = FakeCredentialStore(),
        partialFileCache: CorosPartialFileCache = CorosPartialFileCache(),
        historySyncEnabled: Boolean = true,
    ) = CorosSessionConfig(
        dispatcher = StandardTestDispatcher(testScheduler),
        credentials = store,
        credentialWriter = store,
        partialFileCache = partialFileCache,
        historySyncEnabled = historySyncEnabled,
    )

    /** A block-191 (`SPORT_INFO_PB`) sport file small enough to fit in one block of a generous block size. */
    private fun sportFileBytes(): ByteArray {
        val summaryPb = SportSummaryPb(
            summary = SportItemPb(
                fields = mapOf(
                    FieldType.FIELD_TYPE_START_TIMESTAMP.value to FieldValue(data_type = FieldValueType.V_UINT64.value, v_uint64 = 1_700_000_000_000L),
                    FieldType.FIELD_TYPE_SPORT_TYPE.value to FieldValue(data_type = FieldValueType.V_UINT32.value, v_uint32 = 300),
                ),
            ),
        ).encode()
        val innerTlv = ByteWriter(7 + summaryPb.size)
            .u8(0)
            .u32le(summaryPb.size.toLong())
            .u16le(CorosDailyCrc16.compute(summaryPb))
            .bytes(summaryPb)
            .toByteArray()
        return w4Block(191, innerTlv)
    }

    /** `CorosDailyDecoderTest`'s own "spec C section 7.1" vector: decodes to HeartRate/SpO2/Stress/RestingHeartRate. */
    private fun dailyBlobBytes(): ByteArray = (
        "ef03a55a00000178563412000000c1839100000a97131c000073008095534800" +
            "d10503000a97131c462d374e1821020000000000000000000000000000"
        ).hexToBytes()

    private fun ackStatusOf(payload: ByteArray): Int = ByteReader(payload).let {
        it.s32le() // new_file_offset, not needed here.
        it.u8()
    }

    @Test
    fun `a full sync downloads a sport file and the daily blob, decoding both into health records`() = runTest {
        val sport = sportFileBytes()
        val daily = dailyBlobBytes()
        val watch = FakeCorosWatch().apply {
            blockSize = 256 // big enough that both files fit in a single block each.
            addSportFile(fileId = 7, bytes = sport)
            dailyBytes = daily
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()
        val reported = mutableListOf<Float>()

        val delivered = session.sync(SyncRequest(since = null), sink) { fraction, _ -> reported += fraction }

        val sportRaw = sink.records.filterIsInstance<HealthRecord.RawPayload>().single { it.kind == "coros.sport" }
        assertArrayEquals(sport, sportRaw.bytes)
        val dailyRaw = sink.records.filterIsInstance<HealthRecord.RawPayload>().single { it.kind == "coros.daily" }
        assertArrayEquals(daily, dailyRaw.bytes)

        val workout = sink.records.filterIsInstance<HealthRecord.Workout>().single()
        assertEquals("pool_swim", workout.sport)
        assertTrue(sink.records.any { it is HealthRecord.HeartRate })
        assertTrue("decoded records from both files must count towards delivered", delivered >= 2)
        assertEquals(1f, reported.last())
        session.close()
    }

    /** A `SynBlockHeader` with `file_type = SPORT`, otherwise distinguishable by its identity fields. */
    private fun sportRecordHeader(startUtc: Int, sportType: Int = 1, deviceId: Int = 5) = SynBlockHeader(
        file_type = SynFileType.SYN_FILE_TYPE_SPORT.value,
        start_utc = startUtc,
        sport_type = sportType,
        random_flag = 0,
        device_type = 1,
        device_id = deviceId,
    )

    /**
     * `rea-output/coros/spec/qa/sport_index_ack.log` (Q1): a non-tag-88 cmd 186 entry whose own
     * `SynRecordInfo.block_header.file_type == SPORT` is a *second* shape sport data can arrive in —
     * the vendor app syncs both `m0.g()` (file params) and `m0.h()` (record params) lists.
     */
    @Test
    fun `a full sync lists one sport file as tag 88 and another as a sport-type record entry (tag 3), decoding both`() = runTest {
        val tag88Bytes = sportFileBytes()
        val recordBytes = sportFileBytes()
        val watch = FakeCorosWatch().apply {
            blockSize = 256 // both files fit in a single block each.
            addSportFile(fileId = 9, bytes = tag88Bytes)
            addSportRecordEntry(tag = 3, header = sportRecordHeader(startUtc = 1_700_000_500), bytes = recordBytes)
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()

        val delivered = session.sync(SyncRequest(since = null), sink) { _, _ -> }

        assertEquals(2, sink.records.filterIsInstance<HealthRecord.RawPayload>().count { it.kind == "coros.sport" })
        assertEquals(2, sink.records.filterIsInstance<HealthRecord.Workout>().size)
        assertTrue(delivered >= 2)
        // The record entry's requests must carry data_index 3 (its own tag) — never 0, never 88.
        assertTrue(watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).any { ByteReader(it).u8() == 3 })
        session.close()
    }

    @Test
    fun `a tag-89 sport-type record entry is synced the same way as any other record tag`() = runTest {
        val bytes = sportFileBytes()
        val watch = FakeCorosWatch().apply {
            blockSize = 256
            addSportRecordEntry(tag = 89, header = sportRecordHeader(startUtc = 1_700_000_600), bytes = bytes)
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()

        val delivered = session.sync(SyncRequest(since = null), sink) { _, _ -> }

        assertTrue(sink.records.filterIsInstance<HealthRecord.Workout>().isNotEmpty())
        assertTrue(delivered >= 1)
        assertTrue(watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).any { ByteReader(it).u8() == 89 })
        session.close()
    }

    @Test
    fun `a non-sport record entry (file_type SYSINFO) is skipped, never sending a cmd 124 for its tag`() = runTest {
        val watch = FakeCorosWatch().apply {
            addNonSportRecordEntry(tag = 3, fileType = SynFileType.SYN_FILE_TYPE_SYSINFO_RECORD.value)
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()

        val delivered = session.sync(SyncRequest(since = null), sink) { _, _ -> }

        assertEquals(0, delivered)
        assertFalse(sink.records.any { it is HealthRecord.RawPayload && it.kind == "coros.sport" })
        assertTrue(
            "a non-sport record entry must never trigger a cmd 124 for its tag",
            watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).none { ByteReader(it).u8() == 3 },
        )
        session.close()
    }

    /**
     * `rea-output/coros/spec/qa/sport_index_ack.log` (Q1)'s own worked example: a cmd 186 reply with one tag-88
     * `SynFileInfo` entry whose `file_id_arr = [3, 4]` becomes two separate transfers, both with
     * `data_index = 0x58` (88) — told apart only by the `DeviceFileInfo` (`file_id`) trailer, never by
     * `data_index` itself.
     */
    @Test
    fun `a two-file tag-88 sync (file_id_arr = 3,4) sends both requests with data_index 0x58, told apart only by file_id`() = runTest {
        val fileBytes3 = ByteArray(8) { it.toByte() }
        val fileBytes4 = ByteArray(8) { (it + 100).toByte() }
        val watch = FakeCorosWatch().apply {
            blockSize = 64 // each file fits in a single block.
            addSportFile(3, fileBytes3)
            addSportFile(4, fileBytes4)
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()

        session.sync(SyncRequest(since = null), sink) { _, _ -> }

        val fileRequests = watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).filter { ByteReader(it).u8() == FakeCorosWatch.DATA_INDEX_SPORT_FILE }
        assertEquals(2, fileRequests.size)
        val requestedFileIds = fileRequests.map { payload ->
            val reader = ByteReader(payload)
            reader.u8() // data_index, already asserted to be 0x58 by the filter above.
            reader.s32le() // offset
            reader.skip(7) // sync_mode + now_device_seconds + tz + version
            reader.s32le() // file_type
            reader.s32le() // file_id
        }
        assertEquals(listOf(3, 4), requestedFileIds)

        val sportPayloads = sink.records.filterIsInstance<HealthRecord.RawPayload>().filter { it.kind == "coros.sport" }
        assertEquals(2, sportPayloads.size)
        assertTrue(sportPayloads.any { it.bytes.contentEquals(fileBytes3) })
        assertTrue(sportPayloads.any { it.bytes.contentEquals(fileBytes4) })
        session.close()
    }

    @Test
    fun `a session reconnecting after a disconnect mid file resumes from the saved partial instead of restarting`() = runTest {
        val fileId = 11
        val blockSizeBytes = 8
        val fileBytes = ByteArray(24) { it.toByte() } // 3 blocks of 8 bytes.
        val watch = FakeCorosWatch().apply {
            blockSize = blockSizeBytes
            addSportFile(fileId, fileBytes)
        }

        // Stands in for "a previous connection attempt got this far before the link dropped": the
        // first block's bytes plus the SynBlockHeader the watch would have handed back for it,
        // seeded directly into a CorosPartialFileCache the way CorosDriver keeps one alive across
        // reconnects (its own KDoc) — this exercises the actual resume code path in CorosBlockTransfer
        // without needing to interrupt a live call mid-flight.
        val firstBlock = fileBytes.copyOfRange(0, blockSizeBytes)
        val seedHeader = SynBlockHeader(
            index = 0,
            file_index = fileId,
            block_crc32 = CorosJamCrc32.compute(firstBlock).toInt(),
            block_size = blockSizeBytes,
        ).encode()
        val sharedCache = CorosPartialFileCache().apply {
            put("sport:0:$fileId", CorosPartialFileCache.Partial(firstBlock, seedHeader))
        }

        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config(partialFileCache = sharedCache))
        val sink = RecordingSink()

        session.sync(SyncRequest(since = null), sink) { _, _ -> }

        val delivered = sink.records.filterIsInstance<HealthRecord.RawPayload>().single { it.kind == "coros.sport" }
        assertArrayEquals("the resumed download must reassemble the whole file, not just its tail", fileBytes, delivered.bytes)

        // The resumed session's first cmd 124 request must start at the end of the seeded partial
        // (one block in), not back at offset 0.
        val firstRequestOffset = ByteReader(watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).first()).let {
            it.u8() // data_index
            it.s32le() // offset
        }
        assertEquals(blockSizeBytes, firstRequestOffset)
        session.close()
    }

    @Test
    fun `one bad CRC on a block is retried and the block still succeeds`() = runTest {
        val daily = dailyBlobBytes()
        val watch = FakeCorosWatch().apply {
            blockSize = 128 // the whole blob fits in one block.
            dailyBytes = daily
            forceCrcFailures = 1
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()

        session.sync(SyncRequest(since = null), sink) { _, _ -> }

        val delivered = sink.records.filterIsInstance<HealthRecord.RawPayload>().single { it.kind == "coros.daily" }
        assertArrayEquals(daily, delivered.bytes)
        val ackStatuses = watch.sent(FakeCorosWatch.CMD_BLOCK_ACK).map(::ackStatusOf)
        assertTrue("expected a RETRY ack before the final ACCEPT, got $ackStatuses", ackStatuses.contains(CorosBlockAckCodec.ACK_STATUS_RETRY))
        assertEquals(CorosBlockAckCodec.ACK_STATUS_ACCEPT, ackStatuses.last())
        session.close()
    }

    @Test
    fun `three consecutive bad CRCs exhaust retries and that file is skipped, not crashed`() = runTest {
        val watch = FakeCorosWatch().apply {
            blockSize = 128
            dailyBytes = dailyBlobBytes()
            forceCrcFailures = 3
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()
        val reported = mutableListOf<Float>()

        val delivered = session.sync(SyncRequest(since = null), sink) { fraction, _ -> reported += fraction }

        assertEquals(0, delivered)
        assertFalse(sink.records.any { it is HealthRecord.RawPayload && it.kind == "coros.daily" })
        assertEquals(1f, reported.last()) // sync() still completes normally, the bad file is just skipped.
        session.close()
    }

    @Test
    fun `a sport file's resume header from one sync is persisted and sent back on the next header query`() = runTest {
        val fileId = 42
        val watch = FakeCorosWatch().apply {
            blockSize = 16
            addSportFile(fileId, ByteArray(16) { it.toByte() }) // exactly one block.
            // Serves that one block via block_exsit so the completed download still leaves a
            // non-null resume header behind (a fully received-and-ACKed file's last ack always
            // carries none, by this fake's own design — see CorosBlockTransfer's KDoc on why an
            // exsit-skipped final block is the one realistic way to end up with a non-null one).
            forceBlockExsitOnce = true
        }
        val store = FakeCredentialStore()

        val firstSession = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config(store))
        firstSession.sync(SyncRequest(since = null), RecordingSink()) { _, _ -> }
        firstSession.close()

        val secondSession = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config(store))
        secondSession.sync(SyncRequest(since = null), RecordingSink()) { _, _ -> }
        secondSession.close()

        assertEquals(2, watch.headerQueriesSeen.size)
        assertTrue("no stored header to send on the first (cold) sync", watch.headerQueriesSeen[0].isEmpty())
        val resentHeader = watch.headerQueriesSeen[1][fileId]
        assertNotNull("the fileId's resume header must be re-sent on the next 186 query", resentHeader)
        assertEquals(fileId, SynBlockHeader.ADAPTER.decode(resentHeader!!).file_index)
    }

    @Test
    fun `with the hold-back flag off, sync keeps the honest short message and never queries for sport files`() = runTest {
        val watch = FakeCorosWatch().apply {
            addSportFile(1, ByteArray(8))
            dailyBytes = dailyBlobBytes()
        }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config(historySyncEnabled = false))
        val sink = RecordingSink()
        val messages = mutableListOf<String>()

        val delivered = session.sync(SyncRequest(since = null), sink) { fraction, message -> messages += message.orEmpty() }

        assertEquals(0, delivered)
        assertTrue(sink.records.isEmpty())
        assertFalse(DeviceCapability.HISTORY_SYNC in session.capabilities)
        assertTrue(messages.any { it.contains("chưa hỗ trợ") })
        assertTrue("flag off must not even ask the watch for its file list", watch.sent(FakeCorosWatch.CMD_HEADER_QUERY).isEmpty())
        assertTrue("flag off must not touch cmd 124 either", watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST).isEmpty())
        session.close()
    }
}
