package com.unified.health.core.ble.driver

import com.unified.health.core.model.CloudBindSession
import com.unified.health.core.model.WearableVendor
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory store for short-lived vendor cloud bind sessions, keyed by vendor.
 *
 * Deliberately not persisted: the material dies with the process and must be cleared after the
 * bind completes or the user signs out. Nothing in here is logged.
 */
@Singleton
class CloudBindSessionStore @Inject constructor() {

    private val sessions = ConcurrentHashMap<WearableVendor, CloudBindSession>()

    /** Stores [session] for [vendor] (Xiaomi unless a driver explicitly says otherwise). */
    fun put(session: CloudBindSession, vendor: WearableVendor = WearableVendor.XIAOMI) {
        sessions[vendor] = session
    }

    fun get(vendor: WearableVendor): CloudBindSession? = sessions[vendor]

    fun clear(vendor: WearableVendor) {
        sessions.remove(vendor)
    }

    fun clearAll() {
        sessions.clear()
    }
}
