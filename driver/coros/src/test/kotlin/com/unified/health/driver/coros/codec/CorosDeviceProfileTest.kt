package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.MalformedPayloadException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDeviceProfileTest {

    @Test
    fun `REQUEST_TYPES is the literal {0,1,2,4} byte list (A doc section 6)`() {
        assertArrayEquals(byteArrayOf(0, 1, 2, 4), CorosDeviceProfileCodec.REQUEST_TYPES)
    }

    @Test
    fun `parses sport types, feature string, feature bits and protocol version`() {
        val featureString = "COROS".toByteArray(Charsets.UTF_8)
        val payload = byteArrayOf(1) +
            byteArrayOf(0, 3, 1, 2, 3) +
            byteArrayOf(1, featureString.size.toByte()) + featureString +
            byteArrayOf(2, 4, 0x80.toByte(), 0, 0, 0) +
            byteArrayOf(4, 2, 0x02, 0x01) +
            byteArrayOf(9, 1, 0xAA.toByte()) // unrecognised type, kept in rawEntries

        val profile = CorosDeviceProfileCodec.parse(payload)

        assertEquals(1, profile.ret)
        assertEquals(listOf(1, 2, 3), profile.sportTypes)
        assertEquals("COROS", profile.featureString)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0, 0, 0), profile.featureBits)
        assertEquals(258, profile.protocolVersion)
        assertArrayEquals(byteArrayOf(0xAA.toByte()), profile.rawEntries[9])
    }

    @Test
    fun `hasFeature maps word0 bit7 to DYNAMIC_HEART_RATE (index 8)`() {
        val payload = byteArrayOf(1) + byteArrayOf(2, 4, 0x80.toByte(), 0, 0, 0)
        val profile = CorosDeviceProfileCodec.parse(payload)
        assertTrue(profile.hasFeature(CorosDeviceProfile.DYNAMIC_HEART_RATE_FEATURE_INDEX))
        assertFalse(profile.hasFeature(1))
    }

    @Test
    fun `hasFeature is false without a feature-bits entry`() {
        val profile = CorosDeviceProfileCodec.parse(byteArrayOf(1))
        assertFalse(profile.hasFeature(CorosDeviceProfile.DYNAMIC_HEART_RATE_FEATURE_INDEX))
    }

    @Test
    fun `hasFeature never throws on an out-of-range index`() {
        val profile = CorosDeviceProfileCodec.parse(byteArrayOf(1) + byteArrayOf(2, 1, 0))
        assertFalse(profile.hasFeature(0))
        assertFalse(profile.hasFeature(10_000))
    }

    @Test
    fun `a short protocol-version value is ignored rather than guessed`() {
        val payload = byteArrayOf(1) + byteArrayOf(4, 1, 0x02)
        assertNull(CorosDeviceProfileCodec.parse(payload).protocolVersion)
    }

    @Test(expected = MalformedPayloadException::class)
    fun `an empty reply is malformed`() {
        CorosDeviceProfileCodec.parse(ByteArray(0))
    }

    @Test
    fun `a truncated (type,len) entry is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosDeviceProfileCodec.parse(byteArrayOf(1, 0)) }
    }

    @Test
    fun `a length exceeding the remaining bytes is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosDeviceProfileCodec.parse(byteArrayOf(1, 0, 5, 1, 2)) }
    }
}
