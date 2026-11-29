package com.unified.health.secret.api

import com.unified.health.core.model.WearableVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretAuthSelectionTest {

    private val huawei = FakeSecretAuth(
        implementationId = "huawei",
        vendors = setOf(WearableVendor.HUAWEI),
        capabilities = setOf(SecretAuthCapability.HUAWEI_HICHAIN),
        priority = 100,
    )
    private val xiaomi = FakeSecretAuth(
        implementationId = "xiaomi",
        vendors = setOf(WearableVendor.XIAOMI),
        capabilities = setOf(SecretAuthCapability.XIAOMI_PSK_BIND),
        priority = 100,
    )
    private val auths = setOf(huawei, xiaomi)

    @Test
    fun `select requires both the vendor and the capability to match`() {
        assertEquals(xiaomi, auths.select(WearableVendor.XIAOMI, SecretAuthCapability.XIAOMI_PSK_BIND))
        assertEquals(huawei, auths.select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN))
        assertNull(auths.select(WearableVendor.HUAWEI, SecretAuthCapability.XIAOMI_PSK_BIND))
        assertNull(auths.select(WearableVendor.XIAOMI, SecretAuthCapability.HUAWEI_HICHAIN))
        assertNull(auths.select(WearableVendor.GARMIN, SecretAuthCapability.XIAOMI_PSK_BIND))
    }

    @Test
    fun `select returns the highest priority match`() {
        val low = FakeSecretAuth(
            implementationId = "low",
            vendors = setOf(WearableVendor.HUAWEI),
            capabilities = setOf(SecretAuthCapability.HUAWEI_HICHAIN),
            priority = 10,
        )
        val high = FakeSecretAuth(
            implementationId = "high",
            vendors = setOf(WearableVendor.HUAWEI),
            capabilities = setOf(SecretAuthCapability.HUAWEI_HICHAIN),
            priority = 500,
        )

        assertEquals(high, setOf(low, high).select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN))
        assertEquals(low, setOf(low).select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN))
    }

    @Test
    fun `a stub with no capabilities is never selected`() {
        val stub = FakeSecretAuth(
            implementationId = "stub",
            vendors = WearableVendor.entries.toSet(),
            capabilities = emptySet(),
            priority = 0,
        )

        assertNull(setOf(stub).select(WearableVendor.XIAOMI, SecretAuthCapability.XIAOMI_PSK_BIND))
        assertNull(setOf(stub).select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN3))
    }

    @Test
    fun `HuaweiAuthResult toString redacts the work key`() {
        val key = ByteArray(32) { it.toByte() }

        val text = HuaweiAuthResult(key, SecretCipherMode.AES_GCM).toString()

        assertEquals("HuaweiAuthResult(<redacted 32 bytes>, cipherMode=AES_GCM)", text)
        assertFalse(text.contains(key.joinToString(", ") { it.toString() }))
    }

    @Test
    fun `HuaweiAuthResult copies the work key`() {
        val key = ByteArray(16) { 1 }
        val result = HuaweiAuthResult(key)

        key[0] = 9

        assertEquals(1.toByte(), result.workKey[0])
        assertEquals(16, result.workKey.size)
    }

    @Test
    fun `XiaomiBindResult toString redacts the token`() {
        val token = ByteArray(24) { it.toByte() }

        val text = XiaomiBindResult(token).toString()

        assertEquals("XiaomiBindResult(bound=true, <redacted>)", text)
        assertFalse(text.contains(token.joinToString(", ") { it.toString() }))
        assertTrue(text.contains("<redacted>"))
    }

    @Test
    fun `XiaomiBindResult copies the token`() {
        val token = byteArrayOf(1, 2, 3)
        val result = XiaomiBindResult(token)

        token[0] = 9

        assertEquals(1.toByte(), result.token?.get(0))
    }
}

private class FakeSecretAuth(
    override val implementationId: String,
    override val vendors: Set<WearableVendor>,
    override val capabilities: Set<SecretAuthCapability>,
    override val priority: Int,
) : SecretAuth
