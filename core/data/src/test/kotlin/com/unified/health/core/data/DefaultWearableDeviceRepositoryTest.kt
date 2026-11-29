package com.unified.health.core.data

import android.content.Context
import android.content.ContextWrapper
import com.unified.health.core.ble.DeviceConnection
import com.unified.health.core.ble.DeviceScanner
import com.unified.health.core.ble.HealthDataSync
import com.unified.health.core.ble.HealthRecordSink
import com.unified.health.core.ble.credentials.DeviceCredentialStore
import com.unified.health.core.ble.driver.DriverRegistry
import com.unified.health.core.ble.driver.RecognitionScore
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.WearableDriver
import com.unified.health.core.ble.driver.WearableSession
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.data.database.HealthRecordDao
import com.unified.health.core.data.database.HealthSampleEntity
import com.unified.health.core.data.database.PairedDeviceDao
import com.unified.health.core.data.database.PairedDeviceEntity
import com.unified.health.core.data.database.WorkoutEntity
import com.unified.health.core.data.database.WorkoutLapEntity
import com.unified.health.core.data.database.WorkoutSampleEntity
import com.unified.health.core.data.repository.CONNECT_CANCELLED_MESSAGE
import com.unified.health.core.data.repository.DefaultWearableDeviceRepository
import com.unified.health.core.data.sync.HealthRecordSinkFactory
import com.unified.health.core.data.sync.RawPayloadSaver
import com.unified.health.core.data.sync.RawPayloadStore
import com.unified.health.core.data.sync.WorkoutDetailBackfillFilter
import com.unified.health.core.data.sync.WorkoutDetailBackfillState
import com.unified.health.core.data.sync.WorkoutDetailRowCounter
import com.unified.health.core.model.ConnectionState
import com.unified.health.core.model.CredentialFormat
import com.unified.health.core.model.CredentialRequirement
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.model.DeviceInfo
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.SyncState
import com.unified.health.core.model.WearableVendor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the [DefaultWearableDeviceRepository.generateCredential] bugfix: a `generatable`
 * [CredentialFormat.TEXT] credential (e.g. driver/xiaomi's `USER_ID` / `APP_DEVICE_ID`) used to
 * always fail because [CredentialFormat.TEXT.byteLength] is null. Everything this class needs
 * besides the bits [generateCredential] actually touches (`dao`, `registry`, `credentials`) is a
 * throwaway fake/no-op; the rest of the repository's behaviour is not under test here.
 */
class DefaultWearableDeviceRepositoryTest {

    private val device = PairedDeviceEntity(
        id = "AA:BB:CC:DD:EE:FF",
        name = "Test Watch",
        macAddress = "AA:BB:CC:DD:EE:FF",
        model = null,
        firmwareVersion = null,
        batteryPercent = null,
        lastSyncedAtEpochMs = null,
        pairedAtEpochMs = 0L,
        vendor = WearableVendor.XIAOMI.name,
    )

    private val textRequirement = CredentialRequirement(
        key = "xiaomi.user_id",
        label = "User id",
        description = "Generated locally on first bind",
        format = CredentialFormat.TEXT,
        generatable = true,
    )

    private val hexRequirement = CredentialRequirement(
        key = "xiaomi.auth_token",
        label = "Auth token",
        description = "Generated locally on first bind",
        format = CredentialFormat.HEX_16_BYTES,
        generatable = true,
    )

    private fun repository(
        credentials: InMemoryCredentialStore = InMemoryCredentialStore(),
        dao: PairedDeviceDao = FakePairedDeviceDao(device),
        connection: DeviceConnection = FakeDeviceConnection(),
    ) = DefaultWearableDeviceRepository(
        scanner = object : DeviceScanner {
            override fun scan() = emptyFlow<List<com.unified.health.core.model.DiscoveredDevice>>()
        },
        connection = connection,
        healthDataSync = FakeHealthDataSync(),
        dao = dao,
        registry = DriverRegistry(setOf(FakeDriver(WearableVendor.XIAOMI, listOf(textRequirement, hexRequirement)))),
        credentials = credentials,
        sinkFactory = HealthRecordSinkFactory(NoOpHealthRecordDao(), RawPayloadSaver { _, _ -> }),
        rawPayloads = RawPayloadStore(NoOpContext()),
        backfillFilter = WorkoutDetailBackfillFilter(WorkoutDetailRowCounter { _, _ -> false }),
        backfillState = FakeBackfillState(),
    )

    @Test
    fun `generateCredential succeeds for a TEXT-format credential and the value is stored`() = runTest {
        val credentials = InMemoryCredentialStore()
        val repo = repository(credentials)

        val result = repo.generateCredential(device.id, textRequirement.key)

        assertTrue(result.isSuccess)
        val value = result.getOrThrow()
        assertTrue(value.isNotEmpty())
        val stored = credentials.get(device.macAddress, textRequirement.key)
        assertEquals(value, stored?.toString(Charsets.UTF_8))
        assertTrue(textRequirement.unboundMarkerKey in credentials.keysBlocking(device.macAddress))
    }

    @Test
    fun `generateCredential keeps generating 32 hex characters for HEX_16_BYTES`() = runTest {
        val credentials = InMemoryCredentialStore()
        val repo = repository(credentials)

        val result = repo.generateCredential(device.id, hexRequirement.key)

        assertTrue(result.isSuccess)
        val value = result.getOrThrow()
        assertEquals(32, value.length)
        assertEquals(16, credentials.get(device.macAddress, hexRequirement.key)?.size)
    }

    private class InMemoryCredentialStore : DeviceCredentialStore {
        private val store = mutableMapOf<String, ByteArray>()
        private fun storeKey(address: String, key: String) = "$address|$key"

        override suspend fun get(address: String, key: String): ByteArray? = store[storeKey(address, key)]
        override suspend fun put(address: String, key: String, value: ByteArray) {
            store[storeKey(address, key)] = value
        }
        override suspend fun remove(address: String, key: String) {
            store.remove(storeKey(address, key))
        }
        override suspend fun keys(address: String): Set<String> = keysBlocking(address)
        override suspend fun clear(address: String) {
            store.keys.filter { it.startsWith("$address|") }.forEach(store::remove)
        }

        fun keysBlocking(address: String): Set<String> =
            store.keys.filter { it.startsWith("$address|") }.map { it.removePrefix("$address|") }.toSet()
    }

    /**
     * Seeds both xiaomi credential keys [FakeDriver] requires, so [DefaultWearableDeviceRepository.connect]
     * reaches the fake [DeviceConnection] instead of failing at its own missing-credential check
     * (`"Enter User id, Auth token before connecting"`).
     */
    private suspend fun InMemoryCredentialStore.seedXiaomiCredentials(macAddress: String = device.macAddress) {
        put(macAddress, textRequirement.key, "user-id".toByteArray(Charsets.UTF_8))
        put(macAddress, hexRequirement.key, ByteArray(16))
    }

    private class FakePairedDeviceDao(vararg entities: PairedDeviceEntity) : PairedDeviceDao {
        /**
         * Backed by a [MutableStateFlow], not a one-shot `flowOf`: [DefaultWearableDeviceRepository.pairedDevices]
         * calls [observeAll] exactly once (at construction, inside its `combine(...)`) and then
         * re-collects that same [Flow] instance on every `.first()`/`.collect()` — exactly how a
         * real Room-generated `Flow` is used, which re-queries on every collection and reacts to
         * every later write. A `flowOf(rows.toList())` snapshot would instead freeze at whatever
         * [rows] held the moment [observeAll] first ran, so a card unpaired afterwards would never
         * actually disappear from [DefaultWearableDeviceRepository.pairedDevices].
         */
        private val rowsFlow = MutableStateFlow(entities.toList())
        val rows: List<PairedDeviceEntity> get() = rowsFlow.value

        override fun observeAll(): Flow<List<PairedDeviceEntity>> = rowsFlow
        override suspend fun getById(id: String): PairedDeviceEntity? = rows.firstOrNull { it.id == id }
        override suspend fun getByMacAddress(macAddress: String): PairedDeviceEntity? =
            rows.firstOrNull { it.macAddress.equals(macAddress, ignoreCase = true) }
        override suspend fun upsert(entity: PairedDeviceEntity) {
            rowsFlow.value = rows.filterNot { it.id == entity.id } + entity
        }
        override suspend fun updateInfo(id: String, battery: Int?, firmware: String?, model: String?) = Unit
        override suspend fun updateBattery(id: String, battery: Int) = Unit
        override suspend fun updateLastSynced(id: String, epochMs: Long) = Unit
        override suspend fun delete(id: String) {
            rowsFlow.value = rows.filterNot { it.id == id }
        }
    }

    private class FakeDeviceConnection : DeviceConnection {
        override val state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val activeAddress = MutableStateFlow<String?>(null)
        override val capabilities: StateFlow<Set<DeviceCapability>> = MutableStateFlow(emptySet())
        override val liveHeartRate: Flow<HealthRecord.HeartRate> = emptyFlow()
        var disconnectCalls = 0
        var onConnect: suspend (String) -> Result<Unit> = { Result.success(Unit) }

        override suspend fun connect(macAddress: String, vendor: WearableVendor) = onConnect(macAddress)
        override suspend fun disconnect() {
            disconnectCalls++
            activeAddress.value = null
            state.value = ConnectionState.Disconnected
        }
        override suspend fun readDeviceInfo(): Result<DeviceInfo> = Result.failure(UnsupportedOperationException())
    }

    @Test
    fun `a failed connect returns the driver message and leaves the device removable`() = runTest {
        val connection = FakeDeviceConnection()
        connection.onConnect = {
            connection.activeAddress.value = device.macAddress
            connection.state.value = ConnectionState.Error(HUAWEI_GATE_MESSAGE)
            Result.failure(IllegalStateException(HUAWEI_GATE_MESSAGE))
        }
        val dao = FakePairedDeviceDao(device)
        val credentials = InMemoryCredentialStore().apply { seedXiaomiCredentials() }
        val repo = repository(credentials, dao = dao, connection = connection)

        val result = repo.connect(device.id)

        assertEquals(HUAWEI_GATE_MESSAGE, result.exceptionOrNull()?.message)
        assertEquals(1, repo.pairedDevices.first().size)

        repo.unpair(device.id)

        assertTrue(dao.rows.isEmpty())
        assertTrue(repo.pairedDevices.first().isEmpty())
        assertEquals(1, connection.disconnectCalls)
    }

    @Test
    fun `a connect that throws is returned as a failure instead of escaping`() = runTest {
        val connection = FakeDeviceConnection()
        connection.onConnect = { throw IllegalStateException("Watch rejected the PIN") }
        val credentials = InMemoryCredentialStore().apply { seedXiaomiCredentials() }
        val repo = repository(credentials, connection = connection)

        val result = repo.connect(device.id)

        assertEquals("Watch rejected the PIN", result.exceptionOrNull()?.message)
    }

    @Test
    fun `unpair while connecting cancels the attempt and never starts it again`() = runTest {
        val credentials = InMemoryCredentialStore().apply { seedXiaomiCredentials() }
        val dao = FakePairedDeviceDao(device)
        val started = CompletableDeferred<Unit>()
        var connectionCancelled = false
        val connection = FakeDeviceConnection()
        connection.onConnect = {
            connection.activeAddress.value = device.macAddress
            connection.state.value = ConnectionState.Connecting
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                connectionCancelled = true
                connection.activeAddress.value = null
                connection.state.value = ConnectionState.Disconnected
            }
        }
        val repo = repository(credentials, dao, connection)

        val connect = async { repo.connect(device.id) }
        started.await()
        repo.unpair(device.id)

        val result = connect.await()
        assertEquals(CONNECT_CANCELLED_MESSAGE, result.exceptionOrNull()?.message)
        assertTrue(connectionCancelled)
        assertTrue(dao.rows.isEmpty())
        assertTrue(credentials.keysBlocking(device.macAddress).isEmpty())
        assertEquals(1, connection.disconnectCalls)
        assertTrue(repo.pairedDevices.first().isEmpty())
        // The keeper (or a stale UI tap) retrying the deleted device cannot recreate it.
        assertTrue(repo.connect(device.id).isFailure)
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `unpair falls back to the MAC when the row id passed by the UI is stale`() = runTest {
        val credentials = InMemoryCredentialStore()
        credentials.put(device.macAddress, "xiaomi.auth_token", ByteArray(16))
        val stale = device.copy(id = "row-from-an-older-version")
        val dao = FakePairedDeviceDao(stale)
        val repo = repository(credentials, dao)

        repo.unpair(device.macAddress)

        assertNull(dao.getById(stale.id))
        assertTrue(dao.rows.isEmpty())
        assertTrue(credentials.keysBlocking(device.macAddress).isEmpty())
    }

    @Test
    fun `unpair never silently returns when the row is already gone and clears an orphan link`() = runTest {
        val credentials = InMemoryCredentialStore()
        credentials.put(device.macAddress, "xiaomi.auth_token", ByteArray(16))
        val dao = FakePairedDeviceDao()
        val connection = FakeDeviceConnection().apply { activeAddress.value = device.macAddress }
        val repo = repository(credentials, dao, connection)

        repo.unpair(device.macAddress)
        repo.unpair(device.macAddress) // idempotent

        assertTrue(credentials.keysBlocking(device.macAddress).isEmpty())
        assertEquals(1, connection.disconnectCalls)
    }

    private companion object {
        const val HUAWEI_GATE_MESSAGE =
            "This watch uses Huawei HiChain3. Unified Health will not bundle or call Huawei's hichain library."
    }

    private class FakeHealthDataSync : HealthDataSync {
        override val state: StateFlow<SyncState> = MutableStateFlow(SyncState.Idle)
        override suspend fun sync(
            macAddress: String,
            since: java.time.Instant?,
            sink: HealthRecordSink,
            knownRawPayloadTimestamps: Set<java.time.Instant>,
        ) = Result.failure<com.unified.health.core.model.SyncResult>(UnsupportedOperationException())
    }

    private class FakeBackfillState : WorkoutDetailBackfillState {
        override suspend fun isDone(deviceId: String) = true
        override suspend fun markDone(deviceId: String) = Unit
    }

    /** Never dereferences its (null) base: only passed through to satisfy [RawPayloadStore]'s constructor. */
    private class NoOpContext : ContextWrapper(null as Context?)

    private class FakeDriver(
        override val vendor: WearableVendor,
        override val credentialRequirements: List<CredentialRequirement>,
    ) : WearableDriver {
        override fun recognize(advertisement: Advertisement): Int = RecognitionScore.NONE
        override suspend fun openSession(gatt: GattClient, context: SessionContext): WearableSession =
            throw UnsupportedOperationException("not used by this test")
    }

    /** None of [generateCredential]'s code paths touch the DB; every member here is unreachable. */
    private class NoOpHealthRecordDao : HealthRecordDao {
        override suspend fun upsertSamples(samples: List<HealthSampleEntity>) = TODO()
        override suspend fun upsertWorkouts(workouts: List<WorkoutEntity>) = TODO()
        override suspend fun upsertWorkoutLaps(laps: List<WorkoutLapEntity>) = TODO()
        override suspend fun upsertWorkoutSamples(samples: List<WorkoutSampleEntity>) = TODO()
        override suspend fun samples(type: String, fromEpochMs: Long, toEpochMs: Long): List<HealthSampleEntity> = TODO()
        override fun observeSamples(types: List<String>, fromEpochMs: Long, toEpochMs: Long): Flow<List<HealthSampleEntity>> = TODO()
        override fun observeWorkouts(limit: Int): Flow<List<WorkoutEntity>> = TODO()
        override fun observeWorkout(deviceId: String, startEpochMs: Long): Flow<WorkoutEntity?> = TODO()
        override fun observeWorkoutLaps(deviceId: String, workoutStartEpochMs: Long): Flow<List<WorkoutLapEntity>> = TODO()
        override fun observeWorkoutSamples(deviceId: String, workoutStartEpochMs: Long): Flow<List<WorkoutSampleEntity>> = TODO()
        override suspend fun workoutLapCount(deviceId: String, workoutStartEpochMs: Long): Int = TODO()
        override suspend fun workoutSampleCount(deviceId: String, workoutStartEpochMs: Long): Int = TODO()
        override fun observeDeviceSamples(type: String, deviceId: String, fromEpochMs: Long, toEpochMs: Long): Flow<List<HealthSampleEntity>> = TODO()
        override fun observeLatestSamples(types: List<String>, limit: Int): Flow<List<HealthSampleEntity>> = TODO()
        override suspend fun sampleCount(): Int = TODO()
        override suspend fun deleteAllSamples() = TODO()
        override suspend fun deleteAllWorkouts() = TODO()
        override suspend fun deleteAllWorkoutLaps() = TODO()
        override suspend fun deleteAllWorkoutSamples() = TODO()
        override suspend fun deleteSamplesForDevices(deviceIds: List<String>) = TODO()
        override suspend fun deleteWorkoutsForDevices(deviceIds: List<String>) = TODO()
        override suspend fun deleteWorkoutLapsForDevices(deviceIds: List<String>) = TODO()
        override suspend fun deleteWorkoutSamplesForDevices(deviceIds: List<String>) = TODO()
    }
}
