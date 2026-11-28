package com.unified.health.driver.coros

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
}
