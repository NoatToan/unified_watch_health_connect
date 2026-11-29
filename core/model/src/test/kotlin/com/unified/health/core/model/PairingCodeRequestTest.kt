package com.unified.health.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PairingCodeRequestTest {

    @Test
    fun `minLength defaults to maxLength so existing exact-length callers are unchanged`() {
        val garmin = PairingCodeRequest(deviceName = "Forerunner 265", address = "AA:BB:CC:DD:EE:FF", maxLength = 6)

        assertEquals(6, garmin.minLength)
    }

    @Test
    fun `an explicit 4 to 6 digit range is kept`() {
        val huawei = PairingCodeRequest(
            deviceName = "HUAWEI Band 8",
            address = "11:22:33:44:55:66",
            maxLength = 6,
            minLength = 4,
        )

        assertEquals(4, huawei.minLength)
        assertEquals(6, huawei.maxLength)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `minLength above maxLength is rejected`() {
        PairingCodeRequest(deviceName = "Watch", address = "AA:BB:CC:DD:EE:FF", maxLength = 6, minLength = 7)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `minLength of zero is rejected`() {
        PairingCodeRequest(deviceName = "Watch", address = "AA:BB:CC:DD:EE:FF", maxLength = 6, minLength = 0)
    }
}
