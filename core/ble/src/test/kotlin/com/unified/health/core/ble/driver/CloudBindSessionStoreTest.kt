package com.unified.health.core.ble.driver

import com.unified.health.core.model.CloudBindSession
import com.unified.health.core.model.WearableVendor
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CloudBindSessionStoreTest {

    private fun session(userId: String) = CloudBindSession(
        userId = userId,
        cUserId = "c-$userId",
        serviceToken = "token-$userId",
        security = "security-$userId",
        region = "vn",
        phoneId = "phone-$userId",
        obtainedAt = Instant.parse("2026-11-29T00:00:00Z"),
    )

    @Test
    fun `put defaults to xiaomi and get returns the session`() {
        val store = CloudBindSessionStore()
        val session = session("xiaomi")

        store.put(session)

        assertEquals(session, store.get(WearableVendor.XIAOMI))
    }

    @Test
    fun `sessions are stored per vendor`() {
        val store = CloudBindSessionStore()
        val xiaomi = session("xiaomi")
        val other = session("other")

        store.put(xiaomi)
        store.put(other, WearableVendor.HUAWEI)

        assertEquals(xiaomi, store.get(WearableVendor.XIAOMI))
        assertEquals(other, store.get(WearableVendor.HUAWEI))
        assertNull(store.get(WearableVendor.ZEPP))
    }

    @Test
    fun `clear removes only the given vendor`() {
        val store = CloudBindSessionStore()
        store.put(session("xiaomi"))
        store.put(session("huawei"), WearableVendor.HUAWEI)

        store.clear(WearableVendor.XIAOMI)

        assertNull(store.get(WearableVendor.XIAOMI))
        assertNotNull(store.get(WearableVendor.HUAWEI))
    }

    @Test
    fun `clearAll removes every vendor`() {
        val store = CloudBindSessionStore()
        store.put(session("xiaomi"))
        store.put(session("huawei"), WearableVendor.HUAWEI)

        store.clearAll()

        assertNull(store.get(WearableVendor.XIAOMI))
        assertNull(store.get(WearableVendor.HUAWEI))
    }
}
