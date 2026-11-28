package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.model.HealthRecord
import java.time.Instant
import java.time.LocalDate

/**
 * Combines the scanner's raw `(tag, payload)` records (in blob order) into [HealthRecord]s, per the
 * mapping this task's brief asks for plus `B_sync_dataformats.md` §5's own "mapping to our record
 * types" table:
 *
 * - tag 1 (`fitness_hrm`) -> [HealthRecord.HeartRate]. Tag 5/9 sleep-HR bursts and `rhm.hr` are decoded
 *   (see [CorosDailyTagPayloads]) but intentionally **not** emitted as `HeartRate`: only tag 1 is named
 *   for that record type by this task's brief. Open question for the real-watch check: spec B §5
 *   groups `rhm.hr` and the sleep-HR curve under the same generic "HR sample" row as `fitness_hrm`, so
 *   a later task may want to add them.
 * - tag 2 (`fitness_exercise`) -> one [HealthRecord.Steps] per segment, plus a per-local-day
 *   [HealthRecord.DailyActivity]: `steps` is a plain sum ([V]); `activeKcal` sums segment calories and
 *   `exerciseMinutes` sums each segment's ceil-to-minute duration, mirroring the device's own
 *   `DailySummaryInfo.total_calories`/`total_time` accumulation (§2.3) — both fields are tagged `[I]`
 *   by spec B §3.2 (active-vs-total kcal is not distinguished; the exact meaning of "total_time" is
 *   not nailed down either). `distanceMeters` is always `null`: the format has no distance field at all
 *   (§2.3, §4 "distance | none | not produced by the daily parser").
 * - tag 10 (`reset_hrm`) and tag 8/3 (`rhm.hr_rest`) -> [HealthRecord.RestingHeartRate], one per local
 *   day: the latest observation of either kind wins. `[I]`, not stated by the spec; TODO(coros-protocol)
 *   confirm against the COROS app's own daily resting-HR value on a real watch.
 * - tag 8/1 (`ppg_hrv.rmssd`), 8/5 (`ppg_hrv_brief.rmssd`), 8/0 (`fitness_hrv.hrv`) ->
 *   [HealthRecord.HeartRateVariability], one record per occurrence (not deduplicated against each
 *   other — firmware is assumed to emit only one of the three kinds per instant). `rhm.hrv_value` is
 *   decoded but intentionally excluded: this task's brief names only these three tags for HRV.
 * - tag 8/3 (`rhm.spo2`) -> [HealthRecord.SpO2].
 * - tag 8/3 (`rhm.stress`) and tag 8/4 (`DailyStress.stress`) -> [HealthRecord.Stress] (spec B §5 groups
 *   both sources under one "stress sample" row; range 0..100 is `[I]`, undeclared by the spec).
 * - tag 8/3 (`rhm.br`), 8/1 (`ppg_hrv.br_30s`), 8/5 (`ppg_hrv_brief.br_30s`) ->
 *   [CorosRespiratoryRateSample] (no `HealthRecord` type exists for this metric).
 * - tag 4 (`fitness_sleep_state`) -> [HealthRecord.Sleep] via [CorosDailySleepStages].
 * - tags 3, 6, 7 (undefined by the spec's own tag table), 5, 9 (sleep-HR, see above), 11 (`common_debug`,
 *   diagnostics only), 12 (`netease_log`), 13 (`recovery_hr`) are recognized but intentionally produce
 *   no record. Any other tag is genuinely unknown and is reported as a warning.
 *
 * Local-day bucketing for tag 2 and tag 10 (which carry no timezone of their own) uses the timezone
 * from the most recently scanned tag 0 (`fitness_time`): tag 0 is the only record the spec describes as
 * updating "the parser's current timestamp and timezone" (§2.1). Before the first tag 0, UTC is assumed
 * and a (once-only) warning is recorded, so a wrong local-day bucket is visible rather than silently
 * wrong. Tag 8/3 (`rhm`) carries its own timezone byte and uses it directly instead.
 */
internal object CorosDailyMapper {

    class Mapped(val records: List<HealthRecord>, val respiratoryRate: List<CorosRespiratoryRateSample>)

    fun map(rawRecords: List<CorosDailyRecordScanner.RawRecord>, warnings: MutableList<String>): Mapped {
        val records = mutableListOf<HealthRecord>()
        val respiratoryRate = mutableListOf<CorosRespiratoryRateSample>()
        val sleepSamples = mutableListOf<CorosSleepStateSample>()
        val dayBuckets = LinkedHashMap<LocalDate, DayBucket>()
        val restingCandidates = mutableListOf<RestingCandidate>()
        val state = TimezoneState(warnings)

        for (raw in rawRecords) {
            when (raw.tag) {
                TAG_FITNESS_TIME -> state.currentTimezone = CorosFitnessTime.parse(raw.payload).timezoneQuarterHours
                    .also { warnIfImplausible(it, warnings) }

                TAG_FITNESS_HRM -> {
                    val hrm = CorosFitnessHrm.parse(raw.payload)
                    if (hrm.bpm in PLAUSIBLE_BPM) {
                        records += HealthRecord.HeartRate(CorosDailyTimeBase.instantFromDeviceMinutes(hrm.deviceMinutes), hrm.bpm)
                    }
                }

                TAG_FITNESS_EXERCISE -> mapExercise(CorosFitnessExercise.parse(raw.payload), records, dayBuckets, state)

                TAG_SLEEP_STATE -> sleepSamples += CorosSleepStateSample.parse(raw.payload)

                TAG_RESET_HRM -> {
                    val reset = CorosResetHrm.parse(raw.payload)
                    if (reset.restingBpm in PLAUSIBLE_BPM) {
                        val time = CorosDailyTimeBase.instantFromDeviceSeconds(reset.deviceSeconds)
                        restingCandidates += RestingCandidate(state.localDateFor(time), time, reset.restingBpm)
                    }
                }

                TAG_CONTAINER -> mapContainer(raw.payload, records, respiratoryRate, restingCandidates, warnings)

                // Recognized by spec C §2 but outside this task's HealthRecord scope (see class doc).
                3, 6, 7, TAG_SLEEP_HR, TAG_SLEEP_NON_FIXED_HEART, TAG_COMMON_DEBUG, TAG_NETEASE_LOG, TAG_RECOVERY_HR -> Unit

                else -> warnings += "No mapping for daily record tag ${raw.tag} (${raw.payload.size} byte payload); skipped"
            }
        }

        records += CorosDailySleepStages.toSegments(sleepSamples)
        records += dayBuckets.map { (date, bucket) ->
            HealthRecord.DailyActivity(date, bucket.steps, bucket.activeKcal, distanceMeters = null, exerciseMinutes = bucket.exerciseMinutes)
        }
        records += latestPerDay(restingCandidates).map { HealthRecord.RestingHeartRate(it.date, it.bpm) }
        return Mapped(records, respiratoryRate)
    }

    private fun mapExercise(
        segment: CorosFitnessExercise,
        records: MutableList<HealthRecord>,
        dayBuckets: LinkedHashMap<LocalDate, DayBucket>,
        state: TimezoneState,
    ) {
        val start = CorosDailyTimeBase.instantFromDeviceMinutes(segment.startDeviceMinutes)
        val end = CorosDailyTimeBase.instantFromDeviceMinutes(segment.endDeviceMinutes)
        if (!end.isAfter(start)) return
        records += HealthRecord.Steps(start, end, segment.steps)
        val bucket = dayBuckets.getOrPut(state.localDateFor(start)) { DayBucket() }
        bucket.steps += segment.steps
        bucket.activeKcal += segment.calories
        bucket.exerciseMinutes += (segment.durationSeconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE
    }

    private fun mapContainer(
        payload: ByteArray,
        records: MutableList<HealthRecord>,
        respiratoryRate: MutableList<CorosRespiratoryRateSample>,
        restingCandidates: MutableList<RestingCandidate>,
        warnings: MutableList<String>,
    ) {
        if (payload.isEmpty()) {
            warnings += "Empty tag-8 container payload; skipped"
            return
        }
        val subtype = payload[0].toInt() and 0xFF
        val body = payload.copyOfRange(1, payload.size)
        when (subtype) {
            SUBTYPE_FITNESS_HRV -> {
                val hrv = CorosFitnessHrv.parse(body)
                if (hrv.hrvMilliseconds > 0) {
                    records += HealthRecord.HeartRateVariability(CorosDailyTimeBase.instantFromDeviceSeconds(hrv.deviceSeconds), hrv.hrvMilliseconds)
                }
            }

            SUBTYPE_PPG_HRV -> {
                val ppg = CorosPpgHrv.parse(body)
                val time = CorosDailyTimeBase.instantFromDeviceSeconds(ppg.deviceSeconds)
                if (ppg.rmssdMilliseconds > 0) records += HealthRecord.HeartRateVariability(time, ppg.rmssdMilliseconds)
                if (ppg.respirationPerMinute30s > 0) respiratoryRate += CorosRespiratoryRateSample(time, ppg.respirationPerMinute30s)
            }

            // Timestamp-only baseline marker; candidate selection is phone-side (§2.8, §4) and out of scope.
            SUBTYPE_HRV_BASE -> Unit

            SUBTYPE_RHM -> {
                val rhm = CorosRhm.parse(body)
                val time = CorosDailyTimeBase.instantFromDeviceSeconds(rhm.deviceSeconds)
                if (rhm.spo2Percent in PLAUSIBLE_PERCENT) records += HealthRecord.SpO2(time, rhm.spo2Percent)
                if (rhm.stress in PLAUSIBLE_PERCENT) records += HealthRecord.Stress(time, rhm.stress)
                if (rhm.respirationPerMinute > 0) respiratoryRate += CorosRespiratoryRateSample(time, rhm.respirationPerMinute)
                if (rhm.restingHr in PLAUSIBLE_BPM) {
                    val date = CorosDailyTimeBase.localDate(time, rhm.timezoneQuarterHours)
                    restingCandidates += RestingCandidate(date, time, rhm.restingHr)
                }
            }

            SUBTYPE_STRESS -> {
                val stress = CorosDailyStress.parse(body)
                if (stress.stress in PLAUSIBLE_PERCENT) {
                    records += HealthRecord.Stress(CorosDailyTimeBase.instantFromDeviceSeconds(stress.deviceSeconds), stress.stress)
                }
            }

            SUBTYPE_PPG_HRV_BRIEF -> {
                val brief = CorosPpgHrvBrief.parse(body)
                val time = CorosDailyTimeBase.instantFromDeviceSeconds(brief.deviceSeconds)
                if (brief.rmssdMilliseconds > 0) records += HealthRecord.HeartRateVariability(time, brief.rmssdMilliseconds)
                if (brief.respirationPerMinute30s > 0) respiratoryRate += CorosRespiratoryRateSample(time, brief.respirationPerMinute30s)
            }

            else -> warnings += "No mapping for daily tag-8 subtype $subtype (${body.size} byte payload); skipped"
        }
    }

    private fun warnIfImplausible(quarterHours: Int, warnings: MutableList<String>) {
        if (quarterHours !in PLAUSIBLE_TIMEZONE_QUARTER_HOURS) {
            warnings += "Implausible timezone byte $quarterHours quarter-hour(s) (outside -12:00..+15:00) from fitness_time"
        }
    }

    private fun latestPerDay(candidates: List<RestingCandidate>): List<RestingCandidate> =
        candidates.groupBy { it.date }.values.map { group -> group.reduce { a, b -> if (b.time.isAfter(a.time)) b else a } }

    /** Tracks the timezone most recently set by a tag-0 `fitness_time` record, per the class doc. */
    private class TimezoneState(private val warnings: MutableList<String>) {
        var currentTimezone: Int? = null
        private var warnedMissingAnchor = false

        fun localDateFor(instant: Instant): LocalDate {
            val tz = currentTimezone
            if (tz == null && !warnedMissingAnchor) {
                warnedMissingAnchor = true
                warnings += "Local-day record seen before any fitness_time (tag 0) anchor; defaulting to UTC"
            }
            return CorosDailyTimeBase.localDate(instant, tz ?: 0)
        }
    }

    private class DayBucket {
        var steps = 0
        var activeKcal = 0
        var exerciseMinutes = 0
    }

    private data class RestingCandidate(val date: LocalDate, val time: Instant, val bpm: Int)

    private const val SECONDS_PER_MINUTE = 60
    private val PLAUSIBLE_BPM = 1..250
    private val PLAUSIBLE_PERCENT = 0..100
    private val PLAUSIBLE_TIMEZONE_QUARTER_HOURS = -48..60 // -12:00 .. +15:00

    private const val TAG_FITNESS_TIME = 0
    private const val TAG_FITNESS_HRM = 1
    private const val TAG_FITNESS_EXERCISE = 2
    private const val TAG_SLEEP_STATE = 4
    private const val TAG_SLEEP_HR = 5
    private const val TAG_CONTAINER = 8
    private const val TAG_SLEEP_NON_FIXED_HEART = 9
    private const val TAG_RESET_HRM = 10
    private const val TAG_COMMON_DEBUG = 11
    private const val TAG_NETEASE_LOG = 12
    private const val TAG_RECOVERY_HR = 13

    private const val SUBTYPE_FITNESS_HRV = 0
    private const val SUBTYPE_PPG_HRV = 1
    private const val SUBTYPE_HRV_BASE = 2
    private const val SUBTYPE_RHM = 3
    private const val SUBTYPE_STRESS = 4
    private const val SUBTYPE_PPG_HRV_BRIEF = 5
}
