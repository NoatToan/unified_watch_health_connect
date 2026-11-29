package com.unified.health.secret.impl

import com.unified.health.core.model.WearableVendor
import com.unified.health.secret.api.SecretAuthCapability
import com.unified.health.secret.api.select
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StubSecretAuthTest {

    private val stub = StubSecretAuth()

    @Test
    fun `stub advertises no capabilities`() {
        assertTrue(stub.capabilities.isEmpty())
    }

    @Test
    fun `stub priority stays below real implementations`() {
        assertEquals(0, stub.priority)
    }

    @Test
    fun `stub covers huawei and xiaomi vendors`() {
        assertTrue(WearableVendor.HUAWEI in stub.vendors)
        assertTrue(WearableVendor.XIAOMI in stub.vendors)
    }

    @Test
    fun `stub is never selected for a capability`() {
        assertNull(setOf(stub).select(WearableVendor.XIAOMI, SecretAuthCapability.XIAOMI_PSK_BIND))
        assertNull(setOf(stub).select(WearableVendor.HUAWEI, SecretAuthCapability.HUAWEI_HICHAIN))
    }
}
