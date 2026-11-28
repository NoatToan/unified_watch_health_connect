package com.unified.health.driver.coros

/**
 * Per-device, in-memory cache of an interrupted file download (brief item 2c, "resume after a
 * disconnect mid-file"): the bytes received so far plus the last `SynBlockHeader` the watch handed
 * back, keyed by [com.unified.health.driver.coros.CorosFileSync]'s own file key (`"sport:<type>:<id>"`
 * or `"daily"`). The *next* sync attempt — typically a fresh [CorosSession] after a reconnect —
 * resumes from here instead of re-downloading from byte 0.
 *
 * Deliberately **not** persisted to disk: it only needs to survive a reconnect within the same app
 * process. [CorosDriver] already outlives one session (its own KDoc: state "kept... for the lifetime
 * of the connector, so generations keep increasing across reconnects"), so holding one instance of
 * this cache there is enough; a process restart loses any in-flight partial download and the next
 * sync simply starts that one file over — exactly the same behaviour as before this feature existed,
 * not a regression. Thread-safe: [com.unified.health.driver.coros.CorosFileSync] may run on a
 * background dispatcher.
 */
internal class CorosPartialFileCache {

    data class Partial(val bytes: ByteArray, val header: ByteArray?)

    private val lock = Any()
    private val partials = HashMap<String, Partial>()

    fun get(fileKey: String): Partial? = synchronized(lock) { partials[fileKey] }

    fun put(fileKey: String, partial: Partial) = synchronized(lock) { partials[fileKey] = partial }

    fun clear(fileKey: String) = synchronized(lock) { partials.remove(fileKey) }
}
