package com.unified.health.driver.coros

import android.util.Log
import com.unified.health.core.ble.HealthRecordSink
import com.unified.health.core.ble.driver.AuthenticationException
import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.SyncProgress
import com.unified.health.core.ble.driver.SyncRequest
import com.unified.health.core.ble.driver.UnsupportedDeviceException
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.driver.WearableSession
import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.gatt.GattDisconnectedException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.gatt.StandardGattReader
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.model.DeviceInfo
import com.unified.health.core.model.HealthRecord
import com.unified.health.driver.coros.codec.CorosBindFrames
import com.unified.health.driver.coros.codec.CorosBindResponse
import com.unified.health.driver.coros.codec.CorosBindState
import com.unified.health.driver.coros.codec.CorosBondId
import com.unified.health.driver.coros.codec.CorosDeviceProfile
import com.unified.health.driver.coros.codec.CorosDeviceProfileCodec
import com.unified.health.driver.coros.codec.CorosLocalePreferences
import com.unified.health.driver.coros.codec.CorosTimeZone
import com.unified.health.driver.coros.codec.userMessage
import com.unified.health.driver.coros.transport.CorosCommandChannel
import com.unified.health.driver.coros.transport.CorosDataChannel
import com.unified.health.driver.coros.transport.CorosTimeKeeper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.time.Clock
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Per-session dependencies; tests inject a test dispatcher, a fixed clock and a fixed locale. */
internal data class CorosSessionConfig(
    val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val clock: Clock = Clock.systemDefaultZone(),
    val locale: Locale = Locale.getDefault(),
    val credentials: CredentialReader = CredentialReader { null },
    val credentialWriter: CredentialWriter = CredentialWriter.None,
    /** Driver-held, process-lifetime cache so a sync interrupted mid-file can resume (see its own KDoc). */
    val partialFileCache: CorosPartialFileCache = CorosPartialFileCache(),
    /**
     * D-112 hold-back (see [CorosHoldBackFlag]'s own KDoc), defaulted from [BuildConfig.DEBUG] like
     * production always runs, but overridable here since [BuildConfig.DEBUG] itself is a
     * compile-time constant (always `true` under `testDebugUnitTest`) and so cannot be flipped at
     * runtime from a test — this is the only way to exercise the flag-off path deterministically.
     */
    val historySyncEnabled: Boolean = CorosHoldBackFlag.HISTORY_SYNC_ENABLED,
)

/**
 * A COROS V2 session: GATT setup -> CONNECT_BOND -> SYNC_TIME -> DEVICE_PROFILE -> ready for
 * `readDeviceInfo`/live heart rate/history sync (A doc / A2, task TT; sync engine, task TS). This
 * driver never attempts the keyed-auth path (cmd 0xC4, D-004): any non-`SUCCESS` CONNECT_BOND state
 * fails the session with a short Vietnamese message. History sync ([sync]) is implemented
 * ([CorosFileSync]) but only exposed behind [CorosHoldBackFlag] (D-112) until verified against a real
 * watch or HCI capture.
 *
 * Follows the explicit [CorosConnectionStateMachine] lifecycle (`OpenFreshGatt -> Connecting ->
 * DiscoverServices -> InitializeProtocol -> Ready`) kept from the honesty-fix task (T0), and logs a
 * [CorosCaptureSnapshot] once per open (log only — it no longer gates any behaviour).
 */
internal class CorosSession private constructor(
    private val gatt: GattClient,
    private val channel: CorosCommandChannel,
    dataWrite: GattCharacteristic,
    dataNotifications: ReceiveChannel<ByteArray>,
    private val scope: CoroutineScope,
    private val config: CorosSessionConfig,
    private val stateMachine: CorosConnectionStateMachine,
) : WearableSession {

    private val timeKeeper = CorosTimeKeeper(
        channel = channel,
        clock = config.clock,
        offsetSeconds = ::currentOffsetSeconds,
        is24Hour = { CorosLocalePreferences.is24Hour(config.locale) },
    )
    private val liveHr = CorosLiveHeartRate(channel, config.clock)
    private val closed = AtomicBoolean(false)

    /**
     * cmd 124/125/186 sync engine (brief item 2), gated by [CorosHoldBackFlag]. Built unconditionally
     * (constructing it does no I/O) so the flag can be flipped without touching this wiring.
     */
    private val fileSync = CorosFileSync(
        channel = channel,
        blockTransfer = CorosBlockTransfer(
            channel = channel,
            dataChannel = CorosDataChannel(gatt, dataWrite, dataNotifications),
            partials = config.partialFileCache,
            clock = config.clock,
            timezoneQuarterHours = { CorosTimeZone.quarterHourByte(currentOffsetSeconds()) },
        ),
        credentials = config.credentials,
        credentialWriter = config.credentialWriter,
        clock = config.clock,
    )

    /** cmd 176 result, kept for TS (sport types / feature bits / protocol version); best-effort, may stay null. */
    @Volatile
    var deviceProfile: CorosDeviceProfile? = null
        private set

    override val liveHeartRate: Flow<HealthRecord.HeartRate> = liveHr.flow
    override val batteryUpdates: Flow<Int> = timeKeeper.batteryUpdates

    /**
     * [DeviceCapability.HISTORY_SYNC] is declared only when [CorosSessionConfig.historySyncEnabled]
     * is on (D-112 hold-back, [CorosHoldBackFlag] in production): the sync engine (cmd 124/125/186)
     * is implemented but unverified against a real watch or HCI capture, so it ships debug-only until
     * that verification happens.
     */
    override val capabilities: Set<DeviceCapability> = buildSet {
        add(DeviceCapability.BATTERY_LEVEL)
        add(DeviceCapability.LIVE_HEART_RATE)
        if (config.historySyncEnabled) add(DeviceCapability.HISTORY_SYNC)
    }

    private fun currentOffsetSeconds(): Int {
        val now = config.clock.instant()
        return config.clock.zone.rules.getOffset(now).totalSeconds
    }

    private suspend fun start(token: ProtocolAttemptToken) {
        timeKeeper.installCmd8Handler()
        channel.start()
        val bondResponse = bind()
        channel.updateChecksumEnabled(bondResponse.isCheckCmd)
        if (bondResponse.version >= MIN_VERSION_FOR_MTU_PACKET_SIZE && bondResponse.bleMtu > 0) {
            channel.updatePacketSize(bondResponse.bleMtu * PACKET_SIZE_UNIT)
        }
        timeKeeper.syncTime()
        readDeviceProfileBestEffort()
        stateMachine.ready(token)
        watchLink()
    }

    private suspend fun bind(): CorosBindResponse {
        val userId = loadOrCreateUserId()
        val bondId = CorosBondId.bondId(userId)
        val now = config.clock.instant()
        val offsetSeconds = currentOffsetSeconds()
        val request = CorosBindFrames.buildRequest(
            bondId = bondId,
            now = now,
            offsetSeconds = offsetSeconds,
            is24Hour = CorosLocalePreferences.is24Hour(config.locale),
            metric = CorosLocalePreferences.isMetric(config.locale),
            language = CorosLocalePreferences.languageCode(config.locale),
        )
        val replyPayload = channel.request(CorosBindFrames.CMD, request, timeoutMs = BIND_TIMEOUT_MS)
        val response = try {
            CorosBindFrames.parseResponse(replyPayload)
        } catch (e: MalformedPayloadException) {
            // Never let a raw MalformedPayloadException escape the WearableDriver contract: this
            // module's own exceptions must all be WearableProtocolException (or a subclass).
            throw WearableProtocolException("COROS watch sent an unusable CONNECT_BOND reply (${replyPayload.size} bytes): ${e.message}", e)
        }
        if (response.bondState != CorosBindState.Success) {
            throw AuthenticationException(response.bondState.userMessage())
        }
        return response
    }

    /**
     * Persists a random per-device u64 (as its 8 raw bytes, see [CorosBondId]) the first time this
     * watch is bound, keyed per device address through [CorosSessionConfig.credentials] /
     * [CorosSessionConfig.credentialWriter] (the same plumbing other drivers use for a bind-time
     * secret) — this driver has no COROS cloud account to source a real user id from.
     *
     * The task brief asked for a *per-install* id (one identity shared across every COROS watch this
     * phone binds, closer to the vendor's own per-account id); `SessionContext`'s credential store is
     * address-scoped, not install-scoped, and extending it would be a `core:ble` change, which this
     * module must not make. Per-device is used instead: nothing in this watch's own protocol needs
     * the same id to be shared across a phone's other COROS devices (each bind is independent), so
     * the only loss is fidelity to the vendor's "one identity" semantics, not correctness. See the
     * final report's decision log for the proposed smallest `core:ble` addition if that fidelity
     * turns out to matter on a real watch.
     */
    private suspend fun loadOrCreateUserId(): ByteArray {
        config.credentials.get(BOND_USER_ID_KEY)?.takeIf { it.size == USER_ID_SIZE }?.let { return it }
        val fresh = ByteArray(USER_ID_SIZE).also { SecureRandom().nextBytes(it) }
        config.credentialWriter.put(BOND_USER_ID_KEY, fresh)
        return fresh
    }

    /** Best-effort: DEVICE_PROFILE failing must not fail the whole session (A2 §4: "parse it after bind if cheap"). */
    private suspend fun readDeviceProfileBestEffort() {
        try {
            val reply = channel.request(CMD_DEVICE_PROFILE, CorosDeviceProfileCodec.REQUEST_TYPES, timeoutMs = DEVICE_PROFILE_TIMEOUT_MS)
            deviceProfile = CorosDeviceProfileCodec.parse(reply)
        } catch (e: CancellationException) {
            throw e
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "DEVICE_PROFILE (cmd 176) failed: ${e.message}")
        } catch (e: GattException) {
            Log.w(TAG, "DEVICE_PROFILE (cmd 176) failed: ${e.message}")
        } catch (e: MalformedPayloadException) {
            Log.w(TAG, "DEVICE_PROFILE (cmd 176) reply unusable: ${e.message}")
        }
    }

    private fun watchLink() {
        scope.launch {
            gatt.connected.first { !it }
            Log.i(TAG, "COROS link lost; tearing down the session")
            teardown("link lost")
        }
    }

    override suspend fun readDeviceInfo(): DeviceInfo = DeviceInfo(
        model = StandardGattReader.readString(gatt, StandardUuids.MODEL_NUMBER),
        // COROS stores its firmware string at the SIG "Hardware Revision String" characteristic
        // (0x2A27, confirmed against the app by A doc §6 / A2 §4) and a vendor/version/build string
        // at "Software Revision String" (0x2A28) — not read here, [DeviceInfo] has no field for it.
        firmwareVersion = StandardGattReader.readString(gatt, StandardUuids.HARDWARE_REVISION),
        serialNumber = StandardGattReader.readString(gatt, StandardUuids.SERIAL_NUMBER),
        batteryPercent = StandardGattReader.readBatteryPercent(gatt) ?: timeKeeper.lastBatteryPercent,
    )

    /**
     * Delegates to [CorosFileSync] when [CorosHoldBackFlag.HISTORY_SYNC_ENABLED] is on; otherwise
     * keeps the pre-TS honest behaviour (hold-back flag, `docs/DECISIONS.md` D-112) — a short
     * Vietnamese message and no records, since `sync()` may be invoked regardless of whether
     * [capabilities] declared [DeviceCapability.HISTORY_SYNC].
     */
    override suspend fun sync(request: SyncRequest, sink: HealthRecordSink, progress: SyncProgress): Int {
        if (!config.historySyncEnabled) {
            progress.report(0f, "Đồng hồ COROS chưa hỗ trợ đồng bộ lịch sử trong phiên bản này.")
            progress.report(1f, "Hoàn tất")
            return 0
        }
        return fileSync.sync(request, sink, progress)
    }

    override suspend fun close() = teardown("session closed")

    private suspend fun teardown(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        stateMachine.prepareServiceRediscovery(reason)
        withContext(NonCancellable) {
            runCatching { liveHr.close() }.onFailure { Log.d(TAG, "liveHr.close() during teardown failed: ${it.message}") }
            scope.cancel()
        }
    }

    internal companion object {
        private const val TAG = "CorosSession"
        private const val USER_ID_SIZE = 8
        const val BOND_USER_ID_KEY = "coros.bond_user_id"

        private const val CMD_DEVICE_PROFILE = 176
        private const val BIND_TIMEOUT_MS = 5_000L
        private const val DEVICE_PROFILE_TIMEOUT_MS = 5_000L

        /** `N = ble_mtu * 20` once the bind response reports `version >= 3` (A doc §2; unit unexplained, open question). */
        private const val MIN_VERSION_FOR_MTU_PACKET_SIZE = 3
        private const val PACKET_SIZE_UNIT = 20

        /** Reused verbatim from the honesty-fix task (T0): short, Vietnamese, no developer diagnostics. */
        const val UNSUPPORTED_MESSAGE = "Chưa kết nối được đồng hồ COROS này trong phiên bản hiện tại."

        suspend fun open(
            gatt: GattClient,
            stateMachine: CorosConnectionStateMachine,
            seen: SeenAdvertisement? = null,
            config: CorosSessionConfig = CorosSessionConfig(),
        ): CorosSession {
            val gattRef = stateMachine.openFreshGatt()
            val scope = CoroutineScope(SupervisorJob() + config.dispatcher)
            try {
                stateMachine.connecting(gattRef)
                if (!gatt.connected.value) {
                    throw GattDisconnectedException("COROS link dropped before the protocol attempt")
                }
                stateMachine.discoverServices(gattRef)
                val required = requireCharacteristics(gatt)
                logCaptureDiagnostics(CorosCaptureProbe.snapshot(gatt, seen))

                val token = stateMachine.beginAttempt()
                val channel = CorosCommandChannel(gatt, required.commandWrite, required.commandNotify, scope)
                val dataNotifications = subscribeDataChannel(gatt, required.dataNotify)

                val session = CorosSession(gatt, channel, required.dataWrite, dataNotifications, scope, config, stateMachine)
                session.start(token)
                return session
            } catch (t: Throwable) {
                scope.cancel()
                throw t
            }
        }

        /**
         * Both GATT families a V2 watch must expose (A §2 "Required-layout rule", task scope item 3).
         * V1/V3/V0 devices are out of scope for v1 and fail with the same honest message the
         * connectivity-only driver already used.
         */
        private fun requireCharacteristics(gatt: GattClient): RequiredCharacteristics {
            val commandWrite = gatt.findCharacteristic(CorosUuids.COMMAND_WRITE, CorosUuids.COMMAND_SERVICE)
            val commandNotify = gatt.findCharacteristic(CorosUuids.COMMAND_NOTIFY, CorosUuids.COMMAND_SERVICE)
            val dataWrite = gatt.findCharacteristic(CorosUuids.DATA_WRITE, CorosUuids.DATA_SERVICE)
            val dataNotify = gatt.findCharacteristic(CorosUuids.DATA_NOTIFY, CorosUuids.DATA_SERVICE)
            if (commandWrite == null || commandNotify == null || dataWrite == null || dataNotify == null) {
                throw UnsupportedDeviceException(UNSUPPORTED_MESSAGE)
            }
            return RequiredCharacteristics(commandWrite, commandNotify, dataWrite, dataNotify)
        }

        /**
         * Enables the data channel's CCCD up front, like every other notify characteristic (A doc
         * §2), and returns the notification channel for [CorosFileSync]'s block transfers
         * ([CorosDataChannel]) to consume.
         */
        private suspend fun subscribeDataChannel(gatt: GattClient, dataNotify: GattCharacteristic): ReceiveChannel<ByteArray> =
            withTimeoutOrNull(CorosCommandChannel.CCCD_TIMEOUT_MS) { gatt.subscribe(dataNotify) }
                ?: throw WearableProtocolException("Enabling notifications on ${dataNotify.uuid} timed out after ${CorosCommandChannel.CCCD_TIMEOUT_MS}ms")

        private class RequiredCharacteristics(
            val commandWrite: GattCharacteristic,
            val commandNotify: GattCharacteristic,
            val dataWrite: GattCharacteristic,
            val dataNotify: GattCharacteristic,
        )
    }
}
