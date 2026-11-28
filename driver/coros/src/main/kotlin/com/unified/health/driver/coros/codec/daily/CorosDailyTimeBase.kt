package com.unified.health.driver.coros.codec.daily

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Time and timezone conversions for the COROS daily blob
 * (`rea-output/coros/spec/C_daily_native.md` §3 [V]).
 *
 * - Device epoch: every record field is an offset from 2014-01-01T00:00:00Z ([DEVICE_EPOCH_SECONDS]);
 *   `unix = raw + DEVICE_EPOCH_SECONDS` (native `timestamp_from_device_utc`). The native function also
 *   adds a process-global `config_global_time_offset`, "normally 0" per spec C §3 — there is nothing
 *   in the blob itself that could carry a non-zero value for it, so it is treated as always 0 here
 *   ([I], matching the spec's own "uncalibrated" default).
 * - `fitness_hrm` (tag 1) and `fitness_exercise` (tag 2) carry **minutes** since the device epoch; every
 *   other tag carries **seconds**.
 * - Timezone fields are signed bytes in 15-minute units (`seconds = quarterHours * 900`); confirmed from
 *   the write side too (`rea-output/coros/spec/A2_helpers.md` §2, `d1.d()`).
 */
internal object CorosDailyTimeBase {
    const val DEVICE_EPOCH_SECONDS = 1_388_534_400L
    private const val SECONDS_PER_QUARTER_HOUR = 900L

    /** `ZoneOffset`'s own hard limit is +-18:00; a corrupt timezone byte is clamped to it instead of throwing. */
    private const val MAX_QUARTER_HOURS = 72
    private const val MIN_QUARTER_HOURS = -72

    fun instantFromDeviceSeconds(deviceSeconds: Long): Instant = Instant.ofEpochSecond(deviceSeconds + DEVICE_EPOCH_SECONDS)

    fun instantFromDeviceMinutes(deviceMinutes: Long): Instant = instantFromDeviceSeconds(deviceMinutes * 60)

    fun offsetSeconds(timezoneQuarterHours: Int): Long = timezoneQuarterHours * SECONDS_PER_QUARTER_HOUR

    /**
     * The local calendar day of [instant] in [timezoneQuarterHours] (`happen_day`, spec C §3
     * `weloop_day_from_timestamp`, [V]). [timezoneQuarterHours] is clamped to +-18:00
     * ([MIN_QUARTER_HOURS]..[MAX_QUARTER_HOURS]) first so an out-of-range byte degrades the bucketing
     * instead of throwing from [ZoneOffset.ofTotalSeconds]; callers that care about implausible-but-
     * in-range values (e.g. +-14:00 is the widest real timezone) add their own warning — this function
     * only prevents a crash.
     */
    fun localDate(instant: Instant, timezoneQuarterHours: Int): LocalDate {
        val clamped = timezoneQuarterHours.coerceIn(MIN_QUARTER_HOURS, MAX_QUARTER_HOURS)
        return instant.atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds(clamped).toInt())).toLocalDate()
    }
}
