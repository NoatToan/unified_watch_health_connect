package com.unified.health.driver.xiaomi.auth

import com.unified.health.driver.xiaomi.FakeMiWearWatch
import com.unified.health.driver.xiaomi.proto.P90
import com.unified.health.driver.xiaomi.proto.S7r
import com.unified.health.driver.xiaomi.transport.XiaomiLink
import com.unified.health.driver.xiaomi.transport.XiaomiOpCode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tests the plaintext adapter between the driver and the sealed `SecretAuth.xiaomiBind`. */
class XiaomiSecretBridgeTest {

    private fun TestScope.buildLink(watch: FakeMiWearWatch): XiaomiLink =
        XiaomiLink(watch.gatt, watch.write, watch.notify, backgroundScope, clock = { 0L })

    @Test
    fun `toSecretProbe maps every field and copies the device random`() {
        val deviceRandom = ByteArray(16) { it.toByte() }
        val probe = XiaomiBindProbe(
            verifyMode = 1,
            oobMode = 3,
            serialNumber = "SN1",
            mac = "74:FB:17:05:30:DC",
            model = "M2457B1",
            did = "DID1",
            deviceRandom = deviceRandom,
        )

        val data = probe.toSecretProbe()

        assertEquals(1, data.verifyMode)
        assertEquals(3, data.oobMode)
        assertEquals("SN1", data.serialNumber)
        assertEquals("74:FB:17:05:30:DC", data.mac)
        assertEquals("M2457B1", data.model)
        assertEquals("DID1", data.did)
        assertArrayEquals(deviceRandom, data.deviceRandom)

        // XiaomiProbeData keeps a defensive copy: mutating the probe's array must not leak into it.
        deviceRandom[0] = 0x7F
        assertEquals(0, data.deviceRandom!![0].toInt())
    }

    @Test
    fun `toSecretProbe keeps a missing device random null`() {
        val data = XiaomiBindProbe(2, null, null, null, null, null).toSecretProbe()
        assertEquals(2, data.verifyMode)
        assertNull(data.deviceRandom)
    }

    @Test
    fun `LinkXiaomiChannel exchanges over the plaintext bind channel`() = runTest {
        val watch = FakeMiWearWatch()
        watch.onRequest(S7r.CLASS_BIND, 17) {
            S7r(e = S7r.CLASS_BIND, f = 17, p90 = P90().encode()).encode()
        }
        val link = buildLink(watch)
        link.start()

        val reply = LinkXiaomiChannel(link).exchange(S7r.request(S7r.CLASS_BIND, 17).encode(), timeoutMs = 1_000L)

        assertEquals(S7r.CLASS_BIND, S7r.decode(reply).e)
        assertEquals(listOf(XiaomiOpCode.WRITE), watch.receivedOpCodes)
    }
}
