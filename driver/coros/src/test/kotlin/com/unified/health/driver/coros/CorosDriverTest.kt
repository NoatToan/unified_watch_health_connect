package com.unified.health.driver.coros

import com.unified.health.core.ble.driver.RecognitionScore
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.SyncRequest
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_NOTIFY
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_READ
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.model.DeviceCapability
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.RecordingSink
import com.unified.health.core.testing.characteristic
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDriverTest {

    private val noCredentials = SessionContext("AA:BB:CC:DD:EE:FF", credentials = { null })

    @Test
    fun `recognises a COROS name prefix`() {
        val driver = CorosDriver()
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "COROS PACE 2", -50)))
        assertEquals(RecognitionScore.NAME, driver.recognize(Advertisement("A", "COROS VERTIX 2", -60)))
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("A", "VERTIX 2", -60)))
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("B", "Some Other Watch", -50)))
        assertEquals(RecognitionScore.NONE, driver.recognize(Advertisement("C", null, -50)))
    }

    @Test
    fun `recognises the custom weloop uart service over a bare name match`() {
        val driver = CorosDriver()
        val withService = Advertisement(
            "A",
            "unnamed",
            -50,
            serviceUuids = setOf(CorosUuids.WELOOP_UART_SERVICE),
        )
        assertEquals(RecognitionScore.VENDOR_SERVICE, driver.recognize(withService))
        assertTrue(RecognitionScore.VENDOR_SERVICE > RecognitionScore.NAME)
    }

    @Test
    fun `bonds and requests an mtu before the handshake`() {
        val driver = CorosDriver()
        assertTrue(driver.linkRequirements.bond)
        assertEquals(CorosDriver.REQUESTED_MTU, driver.linkRequirements.mtu)
    }

    @Test
    fun `session only exposes standard capabilities it can actually back`() = runTest {
        val battery = characteristic(StandardUuids.BATTERY_SERVICE, StandardUuids.BATTERY_LEVEL, PROPERTY_READ)
        val gatt = FakeGattClient(listOf(battery))
        val session = CorosDriver().openSession(gatt, noCredentials)

        assertEquals(setOf(DeviceCapability.BATTERY_LEVEL), session.capabilities)
        assertEquals(0, session.sync(SyncRequest(since = null), RecordingSink()) { _, _ -> })
        session.close()
    }

    @Test
    fun `session opportunistically forwards standard heart rate notifications and sync drains them (SIG-only device)`() = runTest {
        val hrMeasurement = characteristic(StandardUuids.HEART_RATE_SERVICE, StandardUuids.HEART_RATE_MEASUREMENT, PROPERTY_NOTIFY)
        val gatt = FakeGattClient(listOf(hrMeasurement))
        val session = CorosSession(gatt, dispatcher = StandardTestDispatcher(testScheduler))
        session.start()

        // No vendor transport on this device: HISTORY_SYNC must never be declared (D-103), even
        // though the SIG Heart Rate service backs LIVE_HEART_RATE.
        assertEquals(setOf(DeviceCapability.LIVE_HEART_RATE), session.capabilities)
        gatt.notify(hrMeasurement, byteArrayOf(0x00, 64))
        testScheduler.advanceUntilIdle()

        val sink = RecordingSink()
        val count = session.sync(SyncRequest(since = null), sink) { _, _ -> }
        assertEquals(1, count)
        assertEquals(listOf(64), sink.ofType<HealthRecord.HeartRate>().map { it.bpm })
        session.close()
    }

    @Test
    fun `sync fails with a short user-facing message and no developer diagnostics when the vendor transport is present`() = runTest {
        val battery = characteristic(StandardUuids.BATTERY_SERVICE, StandardUuids.BATTERY_LEVEL, PROPERTY_READ)
        val vendor = characteristic(CorosUuids.WELOOP_UART_SERVICE, CorosUuids.WELOOP_UART_WRITE, PROPERTY_WRITE)
        val gatt = FakeGattClient(listOf(battery, vendor))
        val session = CorosDriver().openSession(gatt, noCredentials)

        val failure = runCatching {
            session.sync(SyncRequest(since = null), RecordingSink()) { _, _ -> }
        }.exceptionOrNull()

        assertTrue("expected CorosCaptureNeededException, was $failure", failure is CorosCaptureNeededException)
        val message = failure!!.message!!
        assertTrue("message should not be blank", message.isNotBlank())
        // Bug 2: the HCI-snoop-log capture recipe must stay in the log, never in what the UI shows.
        listOf("HCI", "UUID", "adb", "snoop").forEach { term ->
            assertFalse(
                "message leaked developer text '$term': $message",
                message.contains(term, ignoreCase = true),
            )
        }
        assertTrue((failure as CorosCaptureNeededException).diagnostics.vendorProtocolPresent)
        session.close()
    }
}
