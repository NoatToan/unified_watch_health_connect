package com.unified.health.driver.coros

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.driver.coros.codec.sync.CorosBlockRequestCodec
import com.unified.health.driver.coros.codec.sync.CorosSyncMode
import com.unified.health.driver.coros.testing.FakeCorosWatch
import com.unified.health.driver.coros.transport.CorosCommandChannel
import com.unified.health.driver.coros.transport.CorosDataChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Direct, lower-level tests of [CorosBlockTransfer] (bypassing [CorosSession]/[CorosFileSync]) for the
 * two outcomes that are easiest to observe precisely at this level: the typed exception a block's
 * exhausted retries throw, and the block_exsit skip's placeholder-fill behaviour. Full
 * session-level sync scenarios (a complete sport+daily sync, resume, incremental headers, the
 * hold-back flag) are [CorosFileSyncTest]'s job.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CorosBlockTransferTest {

    private suspend fun TestScope.openTransfer(watch: FakeCorosWatch): CorosBlockTransfer {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val channel = CorosCommandChannel(watch.gatt, watch.commandWrite, watch.commandNotify, scope)
        channel.start()
        val dataChannel = CorosDataChannel(watch.gatt, watch.dataWrite, watch.gatt.subscribe(watch.dataNotify))
        return CorosBlockTransfer(
            channel = channel,
            dataChannel = dataChannel,
            partials = CorosPartialFileCache(),
            // CorosTimePayloads.toDeviceEpochSeconds rejects anything before the device epoch (2014-01-01).
            clock = Clock.fixed(Instant.ofEpochSecond(1_764_316_800L), ZoneOffset.UTC),
            timezoneQuarterHours = { 0 },
        )
    }

    @Test
    fun `three consecutive bad CRCs on a block throw a typed CorosBlockTransferException`() = runTest {
        val watch = FakeCorosWatch().apply {
            blockSize = 128 // the whole blob fits in one block, so every forced failure lands on it.
            dailyBytes = ByteArray(32) { it.toByte() }
            forceCrcFailures = 3
        }
        val transfer = openTransfer(watch)

        val failure = runCatching {
            transfer.download(
                fileKey = "daily",
                dataIndex = FakeCorosWatch.DATA_INDEX_DAILY,
                syncMode = CorosSyncMode.AUTO_BACKGROUND,
                initialVariant = CorosBlockRequestCodec.RequestVariant.None,
            )
        }.exceptionOrNull()

        assertTrue("expected CorosBlockTransferException, was $failure", failure is CorosBlockTransferException)
        assertTrue(failure!!.message!!.contains("3 attempts"))
    }

    @Test
    fun `block_exsit (has_original) zero-fills the skipped span and never touches the data channel`() = runTest {
        val watch = FakeCorosWatch().apply {
            blockSize = 8
            dailyBytes = ByteArray(8) { (it + 1).toByte() } // exactly one block.
            forceBlockExsitOnce = true
        }
        val transfer = openTransfer(watch)

        val outcome = transfer.download(
            fileKey = "daily",
            dataIndex = FakeCorosWatch.DATA_INDEX_DAILY,
            syncMode = CorosSyncMode.AUTO_BACKGROUND,
            initialVariant = CorosBlockRequestCodec.RequestVariant.None,
        )

        // Documented placeholder behaviour (CorosBlockTransfer's own KDoc, brief item 2c): a skipped
        // block has no independent byte source, so it is zero-filled rather than left desynchronised.
        assertArrayEquals(ByteArray(8), outcome.bytes)
        // No data-channel ack was ever sent, proving receiveBlock (and therefore a real over-the-air
        // read) was never reached for the skipped block.
        assertTrue(watch.dataChannelAcks.isEmpty())
    }

    /**
     * `rea-output/coros/spec/qa/sport_index_ack.log` (Q1/Q2): a non-tag-88 cmd 186 entry (a "record", here tag 3)
     * has no `DeviceFileInfo` at all — `data_index` itself is its whole identity, and once a
     * `SynBlockHeader` exists it is what every later request/ack carries instead, never an 8-byte
     * file_type/file_id trailer.
     */
    @Test
    fun `a record-entry transfer (tag 3) is identified purely by its header, never a DeviceFileInfo`() = runTest {
        val bytes = ByteArray(24) { it.toByte() } // 3 blocks of 8 bytes.
        val watch = FakeCorosWatch().apply {
            blockSize = 8
            addRecordEntry(dataIndex = 3, bytes = bytes)
        }
        val transfer = openTransfer(watch)

        val outcome = transfer.download(
            fileKey = "record:3",
            dataIndex = 3,
            syncMode = CorosSyncMode.AUTO_BACKGROUND,
            initialVariant = CorosBlockRequestCodec.RequestVariant.None,
        )

        assertArrayEquals(bytes, outcome.bytes)

        val requests = watch.sent(FakeCorosWatch.CMD_BLOCK_REQUEST)
        assertEquals(3, requests.size) // one per 8-byte block; the last ack's missing header early-stops the loop.
        assertTrue("the first request has no identity yet (no header earned)", trailingBytesAfterFixedPrefix(requests[0]).isEmpty())
        assertTrue(
            "a later request must carry a (short) header, not an 8-byte DeviceFileInfo",
            trailingBytesAfterFixedPrefix(requests[1]).let { it.isNotEmpty() && it.size != 8 },
        )

        val acks = watch.sent(FakeCorosWatch.CMD_BLOCK_ACK)
        assertEquals(6, acks[0].size) // dataIndex=3 has no DeviceFileInfo, so the first ack (no header yet) carries no extra.
        assertTrue("a later ack must carry a header once one is known", acks[1].size > 6)
    }

    /** Bytes after the fixed 12-byte `data_index/offset/sync_mode/now/tz/version` prefix of a cmd 124 request. */
    private fun trailingBytesAfterFixedPrefix(payload: ByteArray): ByteArray {
        val reader = ByteReader(payload)
        reader.skip(12)
        return reader.rest()
    }
}
