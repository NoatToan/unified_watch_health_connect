package com.unified.health.driver.coros.codec

/**
 * Time-zone bytes sent to the watch (A2 §2, `d1.d()`/`d1.f()`). Both are the *current* UTC offset
 * (DST already applied by the caller resolving it, e.g. `ZoneOffset.getTotalSeconds()` at `now`) —
 * there is no separate DST flag on the wire.
 *
 * Pure functions over an already-resolved offset so callers (tests, the session) control the clock;
 * nothing here reads `TimeZone.getDefault()`.
 */
internal object CorosTimeZone {

    /**
     * Quarter-hour offset byte (`d1.d()`): used by CONNECT_BOND `time_zone` and cmd 124 sync-data
     * requests (A2 §2 "Use sites").
     */
    fun quarterHourByte(offsetSeconds: Int): Int = wrapToByte((offsetSeconds / 60) / 15)

    /**
     * Half-hour offset byte (`d1.f()`): used first (before [quarterHourByte]) in the SYNC_TIME (cmd
     * 140) and device-cmd-8-reply payloads (A2 §2 "Use sites").
     */
    fun halfHourByte(offsetSeconds: Int): Int = wrapToByte((offsetSeconds / 60) / 30)

    /** Division truncates toward zero exactly like the Java `int`/`int` division it mirrors. */
    private fun wrapToByte(value: Int): Int = value.toByte().toInt() and 0xFF
}
