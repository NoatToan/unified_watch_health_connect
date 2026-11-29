package com.unified.health.core.data.repository

import com.unified.health.core.ble.DeviceConnection
import com.unified.health.core.ble.DeviceScanner
import com.unified.health.core.ble.HealthDataSync
import com.unified.health.core.ble.credentials.DeviceCredentialStore
import com.unified.health.core.ble.driver.DriverRegistry
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.data.database.PairedDeviceDao
import com.unified.health.core.data.database.PairedDeviceEntity
import com.unified.health.core.data.database.toModel
import com.unified.health.core.data.sync.HealthRecordSinkFactory
import com.unified.health.core.data.sync.RawPayloadStore
import com.unified.health.core.data.sync.WorkoutDetailBackfillFilter
import com.unified.health.core.data.sync.WorkoutDetailBackfillState
import com.unified.health.core.domain.repository.WearableDeviceRepository
import com.unified.health.core.model.ConnectionState
import com.unified.health.core.model.CredentialFormat
import com.unified.health.core.model.CredentialRequirement
import com.unified.health.core.model.DiscoveredDevice
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.MacAddressFormat
import com.unified.health.core.model.SyncState
import com.unified.health.core.model.WearableDevice
import com.unified.health.core.model.WearableVendor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Byte count used to generate a [CredentialFormat.TEXT] credential, which has no fixed [CredentialFormat.byteLength]. */
private const val GENERATED_TEXT_BYTE_LENGTH = 16

/** Failure message when `unpair`/`disconnect` cancels a connect attempt that is still in progress. */
internal const val CONNECT_CANCELLED_MESSAGE = "Connection cancelled"

/**
 * Orchestrates scan / pair / connect / sync on top of `:core:ble` and persists paired devices
 * in Room. Brand-agnostic: vendor specifics come from the driver registered for each device.
 */
@Singleton
class DefaultWearableDeviceRepository @Inject constructor(
    private val scanner: DeviceScanner,
    private val connection: DeviceConnection,
    private val healthDataSync: HealthDataSync,
    private val dao: PairedDeviceDao,
    private val registry: DriverRegistry,
    private val credentials: DeviceCredentialStore,
    private val sinkFactory: HealthRecordSinkFactory,
    private val rawPayloads: RawPayloadStore,
    private val backfillFilter: WorkoutDetailBackfillFilter,
    private val backfillState: WorkoutDetailBackfillState,
) : WearableDeviceRepository {

    /** Bumped on every credential change so [pairedDevices] re-reads stored keys. */
    private val credentialsVersion = MutableStateFlow(0)

    /** Guards [inFlightConnects]; separate from the link lock inside `:core:ble`. */
    private val connectLock = Any()

    /**
     * [connect] attempts still running, keyed by uppercase MAC. [unpair] / [disconnect] cancel
     * them: when the user removes a device while it is Connecting, the handshake must stop instead
     * of holding the link lock until it times out (or worse, completing for a device that is no
     * longer paired). Each attempt is a child of its caller, so cancelling the caller still cancels
     * it too.
     */
    private val inFlightConnects = mutableMapOf<String, MutableSet<Deferred<Result<Unit>>>>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // Every battery reading a session gets outside of the one-time connect() read must reach
        // Room too (D-1001), so a watch whose connect-time SIG 0x180F read failed/returned null is
        // no longer stuck showing a stale/null battery until the next disconnect/reconnect.
        scope.launch {
            connection.batteryUpdates.collect { percent ->
                connection.activeAddress.value?.let { deviceId -> dao.updateBattery(deviceId, percent) }
            }
        }
    }

    override val pairedDevices: Flow<List<WearableDevice>> =
        combine(dao.observeAll(), connection.state, connection.activeAddress, connection.capabilities, credentialsVersion) { entities, state, active, capabilities, _ ->
            entities.map { e ->
                val isActive = e.macAddress == active
                e.toModel(
                    connectionState = if (isActive) state else ConnectionState.Disconnected,
                    credentialRequirements = requirementsFor(e.wearableVendor),
                    storedCredentialKeys = credentials.keys(e.macAddress),
                    capabilities = if (isActive && state == ConnectionState.Connected) capabilities else emptySet(),
                )
            }
        }

    override val connectionState: Flow<ConnectionState> = connection.state

    override val syncState: Flow<SyncState> = healthDataSync.state

    override fun scan(): Flow<List<DiscoveredDevice>> = scanner.scan()

    override suspend fun pair(device: DiscoveredDevice): Result<WearableDevice> {
        val entity = PairedDeviceEntity(
            id = device.macAddress,
            name = device.name,
            macAddress = device.macAddress,
            model = null,
            firmwareVersion = null,
            batteryPercent = null,
            lastSyncedAtEpochMs = null,
            pairedAtEpochMs = System.currentTimeMillis(),
            vendor = device.vendor.name,
        )
        dao.upsert(entity)
        val model = entity.toModel(
            ConnectionState.Disconnected,
            requirementsFor(device.vendor),
            credentials.keys(entity.macAddress),
        )
        // A device that needs a user-supplied key is saved now and connected once the key is entered.
        if (model.missingCredentials.isNotEmpty()) return Result.success(model)
        return connect(entity.id).map { (dao.getById(entity.id) ?: entity).toModel(ConnectionState.Connected) }
    }

    override suspend fun connect(deviceId: String): Result<Unit> {
        val entity = findPaired(deviceId) ?: return Result.failure(NoSuchElementException("Unknown device $deviceId"))
        val missing = requirementsFor(entity.wearableVendor).filterNot { it.key in credentials.keys(entity.macAddress) }
        if (missing.isNotEmpty()) {
            return Result.failure(IllegalStateException("Enter ${missing.joinToString { it.label }} before connecting"))
        }
        // A lazily started child of the caller: cancelling the caller cancels it, while
        // disconnect()/unpair() can cancel just this attempt and leave the caller (e.g. the link
        // keeper, which must back off and carry on) alive.
        val attempt = CoroutineScope(currentCoroutineContext()).async(start = CoroutineStart.LAZY) {
            connectLink(entity)
        }
        registerConnect(entity.macAddress, attempt)
        try {
            // unpair() may delete the row between the lookup above and registering this attempt;
            // never open a link for a device that is no longer paired.
            if (dao.getById(entity.id) == null) {
                attempt.cancel()
                return Result.failure(NoSuchElementException("Unknown device $deviceId"))
            }
            attempt.start()
            return try {
                attempt.await()
            } catch (e: CancellationException) {
                // Cancelled by disconnect()/unpair() while this caller is still alive: report an
                // ordinary failure so the UI shows a message and the link keeper backs off.
                if (!currentCoroutineContext().isActive) throw e
                Result.failure(IllegalStateException(CONNECT_CANCELLED_MESSAGE))
            }
        } finally {
            attempt.cancel()
            unregisterConnect(entity.macAddress, attempt)
        }
    }

    /** One link attempt; returns instead of throwing so a driver failure cannot cancel the caller. */
    private suspend fun connectLink(entity: PairedDeviceEntity): Result<Unit> = try {
        connection.connect(entity.macAddress, entity.wearableVendor).onSuccess {
            connection.readDeviceInfo().onSuccess { info ->
                dao.updateInfo(entity.id, info.batteryPercent, info.firmwareVersion, info.model)
            }
            // D-1176: a workout downloaded before D-1093 existed never got its lap/sample rows
            // created (dedup skips re-downloading an ACTIVITY file it already has, D-422), so the
            // workout-detail screen stays flat for it forever unless something re-parses the FIT
            // bytes already on disk. Runs once per device, on the connection the user/auto-reconnect
            // was already going to make — no re-pairing or manual step required — and never again
            // after that (see [WorkoutDetailBackfillState]); `reprocessRawPayloads` itself already
            // skips workouts that already have data, so calling it here is cheap even if this ever
            // reruns for a device that was already fully backfilled.
            scope.launch { backfillWorkoutDetailOnce(entity.id) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun backfillWorkoutDetailOnce(deviceId: String) {
        if (backfillState.isDone(deviceId)) return
        reprocessRawPayloads(deviceId)
        backfillState.markDone(deviceId)
    }

    override suspend fun disconnect(deviceId: String) {
        val macAddress = macFor(deviceId, findPaired(deviceId)) ?: return
        val wasActive = connection.activeAddress.value.equals(macAddress, ignoreCase = true)
        // The link lock is held for the whole handshake, so a bare connection.disconnect() during
        // Connecting would only queue behind it. Cancel the attempt first, then tear the link down.
        cancelConnects(macAddress)
        if (wasActive) connection.disconnect()
    }

    override suspend fun unpair(deviceId: String) {
        val entity = findPaired(deviceId)
        val macAddress = macFor(deviceId, entity)
        val wasActive = macAddress != null && connection.activeAddress.value.equals(macAddress, ignoreCase = true)
        // Remove the row first: the card disappears (and the link keeper stops picking the device)
        // even while a connect attempt is still winding down. findPaired already resolved entity.id
        // (by id or, falling back, by MAC), so deleting by it covers both a direct hit and a stale
        // caller id in one call instead of trying deviceId and entity.id in turn.
        dao.delete(entity?.id ?: deviceId)
        if (macAddress != null) cancelConnects(macAddress)
        // Also run for a device that is no longer in the table (stale id / second unpair) so an
        // orphaned link or stored key never outlives the card. Never silently return on a null row.
        if (wasActive) connection.disconnect()
        if (macAddress != null) credentials.clear(macAddress)
        credentialsVersion.value++
    }

    /**
     * The paired row for [deviceId]. The UI normally passes [WearableDevice.id], but a caller may
     * hold the MAC instead (or a row may predate the current id scheme); resolve that case by MAC
     * rather than silently finding nothing.
     */
    private suspend fun findPaired(deviceId: String): PairedDeviceEntity? =
        dao.getById(deviceId) ?: MacAddressFormat.normalizeOrNull(deviceId)?.let { dao.getByMacAddress(it) }

    /** MAC address used to clear credentials and match the active link: the row's, else the caller's if it is one. */
    private fun macFor(deviceId: String, entity: PairedDeviceEntity?): String? =
        entity?.macAddress ?: MacAddressFormat.normalizeOrNull(deviceId)

    private fun registerConnect(macAddress: String, attempt: Deferred<Result<Unit>>) {
        synchronized(connectLock) {
            inFlightConnects.getOrPut(macAddress.uppercase()) { mutableSetOf() } += attempt
        }
    }

    private fun unregisterConnect(macAddress: String, attempt: Deferred<Result<Unit>>) {
        synchronized(connectLock) {
            val key = macAddress.uppercase()
            val attempts = inFlightConnects[key] ?: return
            attempts -= attempt
            if (attempts.isEmpty()) inFlightConnects.remove(key)
        }
    }

    /** Cancels [connect] attempts still running for [macAddress]; each resolves as a failure. */
    private fun cancelConnects(macAddress: String) {
        val attempts = synchronized(connectLock) { inFlightConnects[macAddress.uppercase()]?.toList().orEmpty() }
        attempts.forEach { it.cancel() }
    }

    override suspend fun syncNow(deviceId: String): Result<Unit> {
        val entity = dao.getById(deviceId) ?: return Result.failure(NoSuchElementException("Unknown device $deviceId"))
        if (connection.state.value != ConnectionState.Connected || connection.activeAddress.value != entity.macAddress) {
            return Result.failure(IllegalStateException("Device is not connected"))
        }
        val knownRawPayloadTimestamps = rawPayloads.list(entity.id).mapNotNull { it.createdAt }.toSet()
        return healthDataSync
            .sync(
                entity.macAddress,
                entity.lastSyncedAtEpochMs?.let(Instant::ofEpochMilli),
                sinkFactory.create(entity.id),
                knownRawPayloadTimestamps,
            )
            .map { result -> dao.updateLastSynced(deviceId, result.syncedAt.toEpochMilli()) }
    }

    override suspend fun reprocessRawPayloads(deviceId: String): Result<Int> = runCatching {
        val entity = dao.getById(deviceId) ?: throw NoSuchElementException("Unknown device $deviceId")
        val driver = registry[entity.wearableVendor]
            ?: throw IllegalStateException("No driver registered for ${entity.wearableVendor}")
        val sink = sinkFactory.create(entity.id)
        var recovered = 0
        for (stored in rawPayloads.list(entity.id)) {
            val payload = HealthRecord.RawPayload(stored.vendor, stored.kind, stored.createdAt, stored.bytes)
            val records = backfillFilter.dropAlreadyBackfilled(entity.id, driver.reprocess(payload))
            if (records.isNotEmpty()) {
                sink.onRecords(records)
                recovered += records.size
            }
        }
        recovered
    }

    override suspend fun setCredential(deviceId: String, key: String, value: String): Result<Unit> {
        val entity = dao.getById(deviceId) ?: return Result.failure(NoSuchElementException("Unknown device $deviceId"))
        val requirement = requirementsFor(entity.wearableVendor).firstOrNull { it.key == key }
            ?: return Result.failure(IllegalArgumentException("${entity.wearableVendor.displayName} does not use $key"))
        val bytes = parse(requirement, value).getOrElse { return Result.failure(it) }
        credentials.put(entity.macAddress, key, bytes)
        credentials.remove(entity.macAddress, requirement.unboundMarkerKey)
        credentialsVersion.value++
        return Result.success(Unit)
    }

    override suspend fun generateCredential(deviceId: String, key: String): Result<String> {
        val entity = dao.getById(deviceId) ?: return Result.failure(NoSuchElementException("Unknown device $deviceId"))
        val requirement = requirementsFor(entity.wearableVendor).firstOrNull { it.key == key && it.generatable }
            ?: return Result.failure(IllegalArgumentException("${entity.wearableVendor.displayName} cannot generate $key"))
        // CredentialFormat.TEXT has no fixed byteLength (it is normally user-typed), but a
        // *generatable* TEXT credential (e.g. driver/xiaomi's USER_ID / APP_DEVICE_ID) is not a
        // vendor secret the user copies in — it only needs to be a stable, unique local id, so any
        // random string is fine. Fall back to the same random-hex shape used for HEX_16_BYTES, then
        // go through the same parse() every stored credential goes through.
        val value = randomHex(requirement.format.byteLength ?: GENERATED_TEXT_BYTE_LENGTH)
        val bytes = parse(requirement, value).getOrElse { return Result.failure(it) }
        credentials.put(entity.macAddress, key, bytes)
        credentials.put(entity.macAddress, requirement.unboundMarkerKey, byteArrayOf(1))
        credentialsVersion.value++
        return Result.success(value)
    }

    private fun randomHex(byteCount: Int): String =
        ByteArray(byteCount).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

    private fun requirementsFor(vendor: WearableVendor): List<CredentialRequirement> =
        registry[vendor]?.credentialRequirements.orEmpty()

    private fun parse(requirement: CredentialRequirement, value: String): Result<ByteArray> = runCatching {
        when (requirement.format) {
            CredentialFormat.TEXT -> value.trim().toByteArray(Charsets.UTF_8).also { require(it.isNotEmpty()) { "Value is empty" } }
            CredentialFormat.HEX_16_BYTES -> value.hexToBytes().also {
                require(it.size == requirement.format.byteLength) { "${requirement.label} must be ${requirement.format.byteLength} bytes (32 hex digits)" }
            }
        }
    }
}
