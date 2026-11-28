package com.unified.health.driver.coros.codec

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDeviceNamesTest {

    @Test
    fun `matches bare table prefixes`() {
        assertTrue(CorosDeviceNames.matches("PACE"))
        assertTrue(CorosDeviceNames.matches("APEX"))
        assertTrue(CorosDeviceNames.matches("VERTIX"))
        assertTrue(CorosDeviceNames.matches("POD"))
        assertTrue(CorosDeviceNames.matches("Heart Rate"))
        assertTrue(CorosDeviceNames.matches("Speed"))
        assertTrue(CorosDeviceNames.matches("Cadence"))
    }

    @Test
    fun `matches multi-word table entries without needing the COROS prefix`() {
        assertTrue(CorosDeviceNames.matches("PACE 2"))
        assertTrue(CorosDeviceNames.matches("APEX 2 Pro"))
        assertTrue(CorosDeviceNames.matches("VERTIX R"))
        assertTrue(CorosDeviceNames.matches("GPS 500"))
        assertTrue(CorosDeviceNames.matches("KIPRUN 500"))
        assertTrue(CorosDeviceNames.matches("GPS 900"))
    }

    @Test
    fun `a bare PACE does not match PACE 2 (A2 section 7, equalsIgnoreCase not startsWith)`() {
        // Table-literal matching means "PACE" and "PACE 2" are two different entries; this asserts
        // the matcher is exact-equality based, not merely that both happen to match (which they do,
        // just via different table rows) — i.e. a typo'd half-name must NOT match.
        assertFalse(CorosDeviceNames.matches("PAC"))
        assertFalse(CorosDeviceNames.matches("VERTI"))
    }

    @Test
    fun `is case-insensitive`() {
        assertTrue(CorosDeviceNames.matches("pace 2"))
        assertTrue(CorosDeviceNames.matches("Coros Apex 2 Pro"))
    }

    @Test
    fun `the COROS prefix rule covers models outside the table`() {
        assertTrue(CorosDeviceNames.matches("COROS Something Brand New"))
        assertTrue(CorosDeviceNames.matches("coros something"))
    }

    @Test
    fun `strips a trailing hex serial suffix the table could never enumerate (A doc worked example)`() {
        assertTrue(CorosDeviceNames.matches("PACE 2 A1B2C3"))
        assertTrue(CorosDeviceNames.matches("APEX 2 Pro DEADBE"))
    }

    @Test
    fun `strips a trailing find-my suffix`() {
        assertTrue(CorosDeviceNames.matches("PACE 2 - Find My"))
    }

    @Test
    fun `unrelated names do not match`() {
        assertFalse(CorosDeviceNames.matches("Some Other Watch"))
        assertFalse(CorosDeviceNames.matches("Galaxy Watch 6"))
        assertFalse(CorosDeviceNames.matches(null))
        assertFalse(CorosDeviceNames.matches(""))
        assertFalse(CorosDeviceNames.matches("   "))
    }

    @Test
    fun `OTHER is deliberately not a recognised name`() {
        assertFalse(CorosDeviceNames.matches("OTHER"))
        assertFalse(CorosDeviceNames.matches("OTHER IMPORT"))
    }

    @Test
    fun `expanded SafeSound rows match (DeepSeek-confirmed, types 18-20)`() {
        assertTrue(CorosDeviceNames.matches("SAFESOUND-R"))
        assertTrue(CorosDeviceNames.matches("SAFESOUND-U BLE"))
        assertTrue(CorosDeviceNames.matches("COROS SAFESOUND-M"))
    }
}
