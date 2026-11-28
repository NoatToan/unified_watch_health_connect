package com.unified.health.driver.coros

import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_READ
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.characteristic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosCaptureDiagnosticsTest {

    @Test
    fun `recorder remembers the last advertisement per address and is bounded`() {
        val recorder = CorosCaptureRecorder()
        repeat(20) { i ->
            recorder.record(Advertisement("ADDR-$i", "COROS PACE 2", -50, isBonded = i % 2 == 0))
        }
        // The first entries were evicted; only the most recent MAX_ENTRIES remain.
        assertEquals(null, recorder.lastSeen("ADDR-0"))
        val last = recorder.lastSeen("ADDR-19")
        assertEquals("COROS PACE 2", last?.name)
        assertFalse(last!!.isBonded)
    }

    @Test
    fun `lookup is case-insensitive on the address`() {
        val recorder = CorosCaptureRecorder()
        recorder.record(Advertisement("aa:bb:cc:dd:ee:ff", "COROS PACE 2", -50))
        assertEquals("COROS PACE 2", recorder.lastSeen("AA:BB:CC:DD:EE:FF")?.name)
    }

    @Test
    fun `snapshot finds the required V2 layout and marks hasRequiredV2Layout`() {
        val gatt = FakeGattClient(
            listOf(
                characteristic(CorosUuids.COMMAND_SERVICE, CorosUuids.COMMAND_WRITE, PROPERTY_WRITE),
                characteristic(CorosUuids.COMMAND_SERVICE, CorosUuids.COMMAND_NOTIFY, PROPERTY_READ),
                characteristic(CorosUuids.DATA_SERVICE, CorosUuids.DATA_WRITE, PROPERTY_WRITE),
                characteristic(CorosUuids.DATA_SERVICE, CorosUuids.DATA_NOTIFY, PROPERTY_READ),
            ),
        )
        val snapshot = CorosCaptureProbe.snapshot(gatt, SeenAdvertisement("COROS PACE 2", isBonded = true))

        assertTrue(snapshot.hasRequiredV2Layout)
        assertEquals("COROS PACE 2", snapshot.advertisedName)
        assertEquals(CorosBondState.BONDED, snapshot.bondState)
        assertTrue(CorosVendorFamily.COMMAND_CHANNEL in snapshot.vendorFamilies)
        assertTrue(CorosVendorFamily.DATA_CHANNEL in snapshot.vendorFamilies)
        assertTrue(snapshot.summary().contains("hasRequiredV2Layout=true"))
    }

    @Test
    fun `snapshot reports a partial (non-V2) layout honestly`() {
        val gatt = FakeGattClient(
            listOf(characteristic(CorosUuids.ADF7_SERVICE, CorosUuids.ADF7_CHAR_1, PROPERTY_WRITE)),
        )
        val snapshot = CorosCaptureProbe.snapshot(gatt, seen = null)

        assertFalse(snapshot.hasRequiredV2Layout)
        assertEquals(CorosBondState.UNKNOWN, snapshot.bondState)
        assertEquals(setOf(CorosVendorFamily.ADF70001), snapshot.vendorFamilies)
    }

    @Test
    fun `snapshot also finds standard SIG services alongside vendor ones`() {
        val gatt = FakeGattClient(
            listOf(characteristic(StandardUuids.BATTERY_SERVICE, StandardUuids.BATTERY_LEVEL, PROPERTY_READ)),
        )
        val snapshot = CorosCaptureProbe.snapshot(gatt, seen = null)
        assertTrue(StandardUuids.BATTERY_SERVICE in snapshot.serviceUuids)
        assertTrue(StandardUuids.BATTERY_LEVEL in snapshot.characteristicUuids)
    }
}
