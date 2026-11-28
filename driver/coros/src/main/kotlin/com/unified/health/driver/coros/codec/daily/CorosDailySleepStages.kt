package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.SleepStage

/**
 * Turns the raw tag-4 `fitness_sleep_state` point timeline (`C_daily_native.md` §2.4) into
 * [HealthRecord.Sleep] stage segments.
 *
 * **This is our own documented rule for folding the watch's richer state set into core:model's
 * four-value [SleepStage], not the vendor's phone-side sleep algorithm.** The phone additionally
 * computes session boundaries, per-stage minutes, main/nap flags, cross-day merging and sleep scores
 * from this same timeline (§4: "watch stores ... state timeline"; "phone computes ... session ranges,
 * stage minutes, main/nap flags") — none of that is reproduced here, only the raw stage-change points.
 *
 * Mapping (state codes from §2.4's own name strings):
 * - `light`(3) -> [SleepStage.LIGHT], `deep`(4) -> [SleepStage.DEEP], `eye`(5) -> [SleepStage.REM] (the
 *   device's own name for REM sleep).
 * - `wakeup`(0)/`awake`(1)/`quiet`(2) all fold to [SleepStage.AWAKE] (brief arousals during a tracked
 *   sleep window — the state timeline is only emitted while the watch is actively tracking sleep, per
 *   the record/start-stop codes below, so this is not an attempt to model the whole waking day).
 * - `take_off`(0xF9, the watch being removed) has no equivalent in our 4-value enum; the closest honest
 *   bucket is [SleepStage.AWAKE] — a removed watch is certainly not recording sleep. [I], not stated by
 *   the spec.
 * - The version marker (`0xE0`) and the five recording start/stop/terminator codes (`0xFA`-`0xFF`) are
 *   structural, not stages: they contribute only their timestamp (closing the previous real stage's
 *   segment) and never start a segment of their own.
 *
 * Algorithm: sort samples by timestamp (the spec says "the phone sorts samples", §2.4 — arrival order
 * is not guaranteed), turn each `(time, mappedStage)` point into `[time, next sample's time)` (the
 * final, unbounded point is dropped: a point sample cannot honestly close its own interval), drop
 * zero/negative-duration segments (out-of-order or duplicate timestamps), then merge immediately
 * adjacent segments of the same stage ("merge contiguous equal states", this task's brief).
 */
internal object CorosDailySleepStages {

    private const val TAKE_OFF = 0xF9

    fun toSegments(samples: List<CorosSleepStateSample>): List<HealthRecord.Sleep> {
        if (samples.size < 2) return emptyList()
        val sorted = samples.sortedBy { it.deviceSeconds }
        val raw = mutableListOf<HealthRecord.Sleep>()
        for (i in 0 until sorted.size - 1) {
            val stage = mapStage(sorted[i].stateCode) ?: continue
            val start = CorosDailyTimeBase.instantFromDeviceSeconds(sorted[i].deviceSeconds)
            val end = CorosDailyTimeBase.instantFromDeviceSeconds(sorted[i + 1].deviceSeconds)
            if (!end.isAfter(start)) continue
            raw += HealthRecord.Sleep(start, end, stage)
        }
        return merge(raw)
    }

    private fun mapStage(code: Int): SleepStage? = when (code) {
        0, 1, 2 -> SleepStage.AWAKE // wakeup, awake, quiet
        3 -> SleepStage.LIGHT
        4 -> SleepStage.DEEP
        5 -> SleepStage.REM // "eye"
        TAKE_OFF -> SleepStage.AWAKE
        else -> null // version marker / record start-stop-terminator / anything unrecognized: structural only
    }

    private fun merge(segments: List<HealthRecord.Sleep>): List<HealthRecord.Sleep> {
        val merged = mutableListOf<HealthRecord.Sleep>()
        for (segment in segments) {
            val last = merged.lastOrNull()
            if (last != null && last.stage == segment.stage && last.end == segment.start) {
                merged[merged.lastIndex] = last.copy(end = segment.end)
            } else {
                merged.add(segment)
            }
        }
        return merged
    }
}
