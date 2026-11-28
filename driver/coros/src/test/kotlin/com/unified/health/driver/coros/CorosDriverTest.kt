package com.unified.health.driver.coros

import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.driver.RecognitionScore
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.UnsupportedDeviceException
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.driver.coros.codec.CorosBondId
import com.unified.health.driver.coros.testing.FakeCorosWatch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDriverTest {

    private val noCredentials = SessionContext("AA:BB:CC:DD:EE:FF", credentials = { null })

    /**
     * A driver whose sessions run on this test's own virtual-time dispatcher. `CorosDriver()`'s
     * production default (`Dispatchers.Default`, a real dispatcher) must never be awaited directly
     * inside `runTest`: `runTest` only advances virtual time for its *own* test dispatcher, so a
     * background coroutine on a real dispatcher races the test's timeout fast-forwarding and can
     * fail with a spurious timeout under load.
     */
    private fun TestScope.driver() = CorosDriver(CorosCaptureRecorder(), CorosConnectionStateMachine(), StandardTestDispatcher(testScheduler))

    @Test
    fun `recognises a COROS table name and the COROS prefix fallback`() {
        val driver = CorosDriver()
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "COROS PACE 2", -50)))
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "COROS VERTIX 2", -60)))
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "PACE 2", -50))) // bare table entry
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "COROS Something New", -50))) // prefix fallback
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("A", "Fenix 8", -60))) // another vendor's model name
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("B", "Some Other Watch", -50)))
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("C", null, -50)))
    }

    @Test
    fun `a name match plus the required V2 services scores higher than a name match alone`() {
        val driver = CorosDriver()
        val nameOnly = Advertisement("A", "COROS PACE 2", -50)
        val nameAndServices = Advertisement(
            "A",
            "COROS PACE 2",
            -50,
            serviceUuids = CorosUuids.REQUIRED_V2_SERVICES,
        )
        assertEquals(RecognitionScore.NAME, driver.recognize(nameOnly))
        assertEquals(RecognitionScore.VENDOR_SERVICE, driver.recognize(nameAndServices))
        assertTrue(RecognitionScore.VENDOR_SERVICE > RecognitionScore.NAME)
    }

    @Test
    fun `a vendor service alone, without a name match, is not recognised (A doc section 1 bonus-signal rule)`() {
        val driver = CorosDriver()
        val serviceOnly = Advertisement("A", "unnamed", -50, serviceUuids = CorosUuids.REQUIRED_V2_SERVICES)
        assertEquals(RecognitionScore.NONE, driver.recognize(serviceOnly))
    }

    @Test
    fun `never requests an OS bond or an MTU (D-113)`() {
        val driver = CorosDriver()
        assertFalse(driver.linkRequirements.bond)
        assertNull(driver.linkRequirements.mtu)
    }

    @Test
    fun `openSession wires SessionContext credentials through to the bind user id`() = runTest {
        val watch = FakeCorosWatch()
        val stored = mutableMapOf<String, ByteArray>()
        val context = SessionContext(
            address = watch.gatt.address,
            credentials = CredentialReader { stored[it] },
            credentialWriter = object : CredentialWriter {
                override suspend fun put(key: String, value: ByteArray) {
                    stored[key] = value
                }
                override suspend fun remove(key: String) {
                    stored.remove(key)
                }
            },
        )

        val session = driver().openSession(watch.gatt, context)

        assertEquals(setOf(DeviceCapability.BATTERY_LEVEL, DeviceCapability.LIVE_HEART_RATE), session.capabilities)
        assertTrue("bond_user_id must be persisted for next time", stored.containsKey(CorosSession.BOND_USER_ID_KEY))
        session.close()
    }

    @Test
    fun `openSession reuses a previously stored bond user id`() = runTest {
        val watch = FakeCorosWatch()
        val seeded = ByteArray(8) { (it + 1).toByte() }
        val context = SessionContext(watch.gatt.address, credentials = CredentialReader { if (it == CorosSession.BOND_USER_ID_KEY) seeded else null })

        val session = driver().openSession(watch.gatt, context)

        val bindRequest = watch.sent(FakeCorosWatch.CMD_CONNECT_BOND).single()
        assertEquals(
            CorosBondId.bondId(seeded).toList(),
            bindRequest.copyOfRange(1, 5).toList(),
        )
        session.close()
    }

    @Test(expected = UnsupportedDeviceException::class)
    fun `a watch without the required V2 services is unsupported`() = runTest {
        val watch = FakeCorosWatch()
        val commandOnly = FakeGattClient(listOf(watch.commandWrite, watch.commandNotify))
        driver().openSession(commandOnly, noCredentials)
    }
}
