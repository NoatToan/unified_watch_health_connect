package com.unified.health.feature.devices

import com.unified.health.core.model.PairingCodeRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PairingCodeDialog confirm button is enabled from [isCompleteCode]; this module has no Compose
 * test rule, so the rule itself is tested here instead of through the dialog's semantics tree.
 */
class PairingCodeDialogTest {

    private fun request(minLength: Int, maxLength: Int = 6) = PairingCodeRequest(
        deviceName = "HUAWEI Band 8",
        address = "AA:BB:CC:DD:EE:FF",
        maxLength = maxLength,
        minLength = minLength,
    )

    @Test
    fun `4 digit PIN is accepted by a 4 to 6 digit request`() {
        assertTrue(request(minLength = 4).isCompleteCode("1234"))
    }

    @Test
    fun `3 digit PIN is rejected by a 4 to 6 digit request`() {
        assertFalse(request(minLength = 4).isCompleteCode("123"))
    }

    @Test
    fun `6 digit PIN is accepted by a 4 to 6 digit request`() {
        assertTrue(request(minLength = 4).isCompleteCode("123456"))
    }

    @Test
    fun `Garmin exact 6 digit request is unchanged and rejects 5 digits`() {
        val garmin = request(minLength = 6)

        assertFalse(garmin.isCompleteCode("12345"))
        assertTrue(garmin.isCompleteCode("123456"))
    }

    @Test
    fun `non-digit input cannot be submitted`() {
        assertFalse(request(minLength = 4).isCompleteCode("12a4"))
    }
}
