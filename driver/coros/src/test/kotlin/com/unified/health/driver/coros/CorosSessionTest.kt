package com.unified.health.driver.coros

import com.unified.health.core.ble.driver.AuthenticationException
import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.SyncRequest
import com.unified.health.core.ble.driver.UnsupportedDeviceException
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.toHex
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.RecordingSink
import com.unified.health.driver.coros.codec.CorosBondId
import com.unified.health.driver.coros.testing.FakeCorosWatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class CorosSessionTest {

    /** Matches `A2_helpers.md` §5's worked CONNECT_BOND example exactly (userId 1, UTC+7, English, 24h, metric). */
    private val now = Instant.ofEpochSecond(1_764_316_800L)
    private val userId1Bytes = ByteWriter(8).u64le(1L).toByteArray()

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

    private fun TestScope.config(store: FakeCredentialStore = FakeCredentialStore(mapOf(CorosSession.BOND_USER_ID_KEY to userId1Bytes))) =
        CorosSessionConfig(
            dispatcher = StandardTestDispatcher(testScheduler),
            clock = Clock.fixed(now, ZoneOffset.ofHours(7)),
            locale = Locale.UK, // 24h, metric (see CorosLocalePreferencesTest).
            credentials = store,
            credentialWriter = store,
        )

    @Test
    fun `full session open binds, syncs time, reads the device profile, then readDeviceInfo and live HR work`() = runTest {
        val watch = FakeCorosWatch()
        val stateMachine = CorosConnectionStateMachine()
        val session = CorosSession.open(watch.gatt, stateMachine, config = config())
        assertTrue(stateMachine.state.value is CorosConnectionState.Ready)

        // CONNECT_BOND matches the A2 §5 worked example exactly.
        val bindRequest = watch.sent(FakeCorosWatch.CMD_CONNECT_BOND).single()
        assertEquals("0193 67a5 3200 fc65 161c 0120 0700 0000 80".replace(" ", ""), bindRequest.toHex())
        assertEquals(CorosBondId.bondId(userId1Bytes).toHex(), bindRequest.copyOfRange(1, 5).toHex())

        // SYNC_TIME, same instant/offset.
        val syncTime = watch.sent(FakeCorosWatch.CMD_SYNC_TIME).single()
        assertEquals("00fc65160e1c000000", syncTime.toHex())

        // DEVICE_PROFILE requests exactly {0,1,2,4} and the parsed result is kept for TS.
        assertEquals(listOf(0, 1, 2, 4), watch.sent(FakeCorosWatch.CMD_DEVICE_PROFILE).single().map { it.toInt() })
        assertEquals(listOf(1, 2), session.deviceProfile?.sportTypes)
        assertEquals("COROS", session.deviceProfile?.featureString)
        assertEquals(2, session.deviceProfile?.protocolVersion)

        assertEquals(
            setOf(DeviceCapability.BATTERY_LEVEL, DeviceCapability.LIVE_HEART_RATE, DeviceCapability.HISTORY_SYNC),
            session.capabilities,
        )

        val info = session.readDeviceInfo()
        assertEquals("PACE 2", info.model)
        assertEquals("SN12345", info.serialNumber)
        assertEquals("3.2.1", info.firmwareVersion)
        assertEquals(88, info.batteryPercent)

        val collected = mutableListOf<HealthRecord.HeartRate>()
        val collector = launch { session.liveHeartRate.collect { collected += it } }
        testScheduler.runCurrent()
        assertEquals(1, watch.lastHrmOnoff)

        watch.sendHrSample(heartRate = 72, timestampSeconds = 1000, sportStartUtc = 0)
        testScheduler.runCurrent()
        assertEquals(listOf(72), collected.map { it.bpm })

        collector.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals(0, watch.lastHrmOnoff)

        session.close()
    }

    @Test
    fun `cmd 8 is answered passively and its battery byte reaches batteryUpdates`() = runTest {
        val watch = FakeCorosWatch(includeSigServices = false)
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())

        val updates = mutableListOf<Int>()
        val collector = launch { session.batteryUpdates.toList(updates) }
        testScheduler.runCurrent()

        watch.sendCmd8(reserved = 0, batteryPercent = 61)
        testScheduler.runCurrent()

        assertEquals(listOf(61), updates)
        val reply = watch.cmd8Replies().single()
        assertEquals(7, reply.size) // utc(4) + f + d + 12h
        assertEquals(61, session.readDeviceInfo().batteryPercent) // SIG 0x2A19 absent: falls back to cmd 8.

        collector.cancel()
        session.close()
    }

    @Test
    fun `BOND_BY_OTHER fails with the documented short Vietnamese message`() = runTest {
        val watch = FakeCorosWatch().apply { bondState = 2 } // BOND_BY_OTHER
        val failure = runCatching { CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config()) }.exceptionOrNull()

        assertTrue("expected AuthenticationException, was $failure", failure is AuthenticationException)
        assertEquals(
            "Đồng hồ COROS đang liên kết với ứng dụng COROS. Hãy huỷ liên kết trong ứng dụng COROS hoặc đặt lại đồng hồ, rồi kết nối lại.",
            failure!!.message,
        )
    }

    @Test
    fun `a too-short CONNECT_BOND reply fails with a WearableProtocolException, not a raw codec exception`() = runTest {
        val watch = FakeCorosWatch().apply { bindReplyOverride = ByteArray(5) }
        val failure = runCatching { CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config()) }.exceptionOrNull()

        assertTrue("expected WearableProtocolException, was $failure", failure is WearableProtocolException)
        assertFalse("must not be AuthenticationException (that implies a parsed bond_state)", failure is AuthenticationException)
    }

    @Test
    fun `a bind that never answers times out`() = runTest {
        val watch = FakeCorosWatch()
        watch.gatt.onWrite = { _, _ -> } // Swallow every write: the watch never replies to anything.
        val failure = runCatching { CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config()) }.exceptionOrNull()

        assertTrue("expected WearableProtocolException, was $failure", failure is WearableProtocolException)
        assertTrue(failure!!.message!!.contains("165"))
    }

    @Test
    fun `a watch missing the data channel is unsupported, with no vendor write attempted`() = runTest {
        val watch = FakeCorosWatch()
        val gattWithoutDataChannel = FakeGattClient(listOf(watch.commandWrite, watch.commandNotify))
        val failure = runCatching {
            CorosSession.open(gattWithoutDataChannel, CorosConnectionStateMachine(), config = config())
        }.exceptionOrNull()

        assertTrue("expected UnsupportedDeviceException, was $failure", failure is UnsupportedDeviceException)
        assertEquals("Chưa kết nối được đồng hồ COROS này trong phiên bản hiện tại.", failure!!.message)
        assertTrue(gattWithoutDataChannel.writes.isEmpty())
    }

    @Test
    fun `a refused live-HR broadcast (protocol_ret not 1) is a graceful no-op, not a crash`() = runTest {
        val watch = FakeCorosWatch().apply { hrBroadcastAckRet = 0 }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())

        val collected = mutableListOf<HealthRecord.HeartRate>()
        val collector = launch { session.liveHeartRate.collect { collected += it } }
        testScheduler.runCurrent()

        assertEquals(1, watch.lastHrmOnoff) // the request was still made…
        watch.sendHrSample(heartRate = 72) // …but a push after a refusal is still decoded (independent paths).
        testScheduler.runCurrent()
        assertEquals(listOf(72), collected.map { it.bpm })

        collector.cancel()
        session.close()
    }

    @Test
    fun `checksums off after bind means no trailing checksum byte on later writes`() = runTest {
        val watch = FakeCorosWatch().apply { bondIsCheckCmd = false }
        CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())

        // SYNC_TIME payload is 9 bytes; with checksums off the whole write is exactly 2 + 9 bytes.
        val syncTimeWrite = watch.gatt.writes.first { ByteReader(it.value).u8() == FakeCorosWatch.CMD_SYNC_TIME }
        assertEquals(11, syncTimeWrite.value.size)
    }

    @Test
    fun `checksums on (the default) append a trailing checksum byte on later writes`() = runTest {
        val watch = FakeCorosWatch().apply { bondIsCheckCmd = true }
        CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())

        val syncTimeWrite = watch.gatt.writes.first { ByteReader(it.value).u8() == FakeCorosWatch.CMD_SYNC_TIME }
        assertEquals(12, syncTimeWrite.value.size)
    }

    @Test
    fun `a failed DEVICE_PROFILE does not fail the session`() = runTest {
        val watch = FakeCorosWatch().apply { deviceProfileReply = null }
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())

        assertNull(session.deviceProfile)
        assertEquals(
            setOf(DeviceCapability.BATTERY_LEVEL, DeviceCapability.LIVE_HEART_RATE, DeviceCapability.HISTORY_SYNC),
            session.capabilities,
        )
        session.close()
    }

    /**
     * D-112: [DeviceCapability.HISTORY_SYNC] and the real sync engine ([CorosFileSync]) are on in
     * this (debug/test) build via [CorosHoldBackFlag]; [CorosDriverTest] / the flag-off scenario is
     * covered separately where [CorosHoldBackFlag.HISTORY_SYNC_ENABLED] is stubbed `false`.
     */
    @Test
    fun `sync with no sport files and an empty daily blob still completes and declares HISTORY_SYNC`() = runTest {
        val watch = FakeCorosWatch() // Default: no sport files, empty daily blob.
        val session = CorosSession.open(watch.gatt, CorosConnectionStateMachine(), config = config())
        val sink = RecordingSink()
        val reported = mutableListOf<Float>()

        val delivered = session.sync(SyncRequest(since = null), sink) { fraction, _ -> reported += fraction }

        assertEquals(0, delivered) // Empty daily blob decodes to 0 typed records (CorosDailyDecoder).
        assertTrue(sink.records.any { it is HealthRecord.RawPayload && it.kind == "coros.daily" })
        assertEquals(1f, reported.last())
        assertTrue(DeviceCapability.HISTORY_SYNC in session.capabilities)
        session.close()
    }

    @Test
    fun `link loss tears down the session and invalidates the gatt generation`() = runTest {
        val watch = FakeCorosWatch()
        val stateMachine = CorosConnectionStateMachine()
        val session = CorosSession.open(watch.gatt, stateMachine, config = config())
        val readyState = stateMachine.state.value
        assertTrue(readyState is CorosConnectionState.Ready)

        watch.gatt.disconnect()
        testScheduler.advanceUntilIdle()

        assertTrue(stateMachine.state.value is CorosConnectionState.PrepareServiceRediscovery)
        assertFalse(stateMachine.isCurrent((readyState as CorosConnectionState.Ready).gattRef))
    }

    @Test
    fun `a watch missing only the command notify characteristic is unsupported`() = runTest {
        val watch = FakeCorosWatch()
        val missingCommandNotify = FakeGattClient(listOf(watch.commandWrite, watch.dataWrite, watch.dataNotify))
        val failure = runCatching {
            CorosSession.open(missingCommandNotify, CorosConnectionStateMachine(), config = config())
        }.exceptionOrNull()
        assertTrue(failure is UnsupportedDeviceException)
    }
}
