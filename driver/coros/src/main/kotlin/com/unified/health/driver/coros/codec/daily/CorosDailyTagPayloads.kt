package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.ble.protocol.ByteReader

/**
 * Fixed-shape payload decoders for every daily record tag defined in
 * `rea-output/coros/spec/C_daily_native.md` §2 [V]. Each `parse` pads a short payload with zeros and
 * truncates a long one to the documented struct size before reading fields — the native code's own
 * `fetch_copy_size`/"zeroed struct" convention (§2's intro) — so a record whose declared length does
 * not exactly match its struct never throws; it just loses (zero-filled) or ignores (truncated) the
 * bytes the native parser would have too. All multi-byte integers are little-endian; timezone bytes
 * are signed, 15-minute units (see [CorosDailyTimeBase]).
 *
 * Every struct here is purely a byte-layout decode: converting device offsets to [java.time.Instant]
 * and deciding which fields become which `HealthRecord` is [CorosDailyMapper]'s job, not this file's.
 */

/** tag 0 `fitness_time` (7 bytes, §2.1 [V]): device-clock + timezone anchor. */
internal data class CorosFitnessTime(val deviceSeconds: Long, val timezoneQuarterHours: Int) {
    companion object {
        const val SIZE = 7

        fun parse(payload: ByteArray): CorosFitnessTime {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val timezone = r.s8()
            return CorosFitnessTime(seconds, timezone)
        }
    }
}

/** tag 1 `fitness_hrm` (5 bytes, §2.2 [V]): one minute heart-rate sample. */
internal data class CorosFitnessHrm(val deviceMinutes: Long, val bpm: Int, val autoDetect: Int) {
    companion object {
        const val SIZE = 5

        fun parse(payload: ByteArray): CorosFitnessHrm {
            val r = ByteReader(payload.copyOf(SIZE))
            val b0 = r.u8()
            val b1 = r.u8()
            val b2 = r.u8()
            val minutes = b0.toLong() or (b1.toLong() shl 8) or (b2.toLong() shl 16)
            val bpm = r.u8()
            val autoDetect = r.u8()
            return CorosFitnessHrm(minutes, bpm, autoDetect)
        }
    }
}

/**
 * tag 2 `fitness_exercise` (11 bytes, bit-packed LSB-first from byte 0, §2.3 [V]): one steps/calories/
 * duration segment. `durationSeconds` is the device's own ceil-to-minutes input (`(v+59)/60`, computed
 * by [CorosDailyMapper]); this struct keeps the raw seconds. No distance field exists here or anywhere
 * else in the daily format (§2.3, §4): COROS daily distance has no known source.
 */
internal data class CorosFitnessExercise(
    val startDeviceMinutes: Long,
    val endDeviceMinutes: Long,
    val durationSeconds: Int,
    val calories: Int,
    val steps: Int,
) {
    companion object {
        const val SIZE = 11

        fun parse(payload: ByteArray): CorosFitnessExercise {
            val p = payload.copyOf(SIZE)
            return CorosFitnessExercise(
                startDeviceMinutes = p.bitsLE(0, 24),
                endDeviceMinutes = p.bitsLE(24, 24),
                durationSeconds = p.bitsLE(48, 10).toInt(),
                calories = p.bitsLE(58, 18).toInt(),
                steps = p.bitsLE(76, 12).toInt(),
            )
        }
    }
}

/** tag 4 `fitness_sleep_state` (5 bytes, §2.4 [V]): one point of the sleep-state timeline. See
 * [CorosDailySleepStages] for the state-code -> [com.unified.health.core.model.SleepStage] mapping. */
internal data class CorosSleepStateSample(val deviceSeconds: Long, val stateCode: Int) {
    companion object {
        const val SIZE = 5

        fun parse(payload: ByteArray): CorosSleepStateSample {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val state = r.u8()
            return CorosSleepStateSample(seconds, state)
        }
    }
}

/**
 * tag 5 `fitness_sleep_hr` (29 bytes, §2.5 [V]): a burst of sleep heart-rate points, one per
 * [intervalMultiplier] step (`0xFF` in the sample stream terminates the burst early).
 *
 * Not currently mapped to any `HealthRecord` (see [CorosDailyMapper]'s class doc for the exact scope
 * this task covers): the "effective step" depends on a 60s-vs-1s mode toggled elsewhere in the tag-4
 * timeline (§2.4), which this decoder does not track since nothing consumes the result yet.
 * TODO(coros-protocol): thread that mode through the scan (like [CorosDailyTimeBase]'s timezone) if
 * sleep-HR bursts are ever wired into a `HealthRecord`.
 */
internal data class CorosSleepHrBurst(val startDeviceSeconds: Long, val intervalMultiplier: Int, val bpmSamples: List<Int>) {
    companion object {
        const val SIZE = 29
        private const val SAMPLE_COUNT = 24
        private const val TERMINATOR = 0xFF

        fun parse(payload: ByteArray): CorosSleepHrBurst {
            val r = ByteReader(payload.copyOf(SIZE))
            val start = r.u32le()
            val multiplier = r.u8()
            val samples = mutableListOf<Int>()
            for (i in 0 until SAMPLE_COUNT) {
                val bpm = r.u8()
                if (bpm == TERMINATOR) break
                samples += bpm
            }
            return CorosSleepHrBurst(start, multiplier, samples)
        }
    }
}

/**
 * tag 8 subtype 0 `fitness_hrv` (`HrvItem`, 1+13 bytes after the subtype byte, §2.6 [V]). Field order
 * is taken from the native stores, not the vendor's own (mislabelled) debug log, per the spec's own
 * warning. [hrvMilliseconds] (`HrvItem.hrv`) is the only field this task maps to a `HealthRecord`; the
 * rest are vendor-internal scores with no `HealthRecord` counterpart.
 */
internal data class CorosFitnessHrv(
    val deviceSeconds: Long,
    val timezoneQuarterHours: Int,
    val hrvScore: Int,
    val hrvBase: Int,
    val hr: Int,
    val hrvMilliseconds: Int,
    val hrvZone: Int,
    val hrvMorningScore: Int,
    val hrvMorningZone: Int,
    val sportFilter: Int,
) {
    companion object {
        const val SIZE = 13

        fun parse(payload: ByteArray): CorosFitnessHrv {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val timezone = r.s8()
            val score = r.u8()
            val base = r.u8()
            val hr = r.u8()
            val hrv = r.u8()
            val zone = r.u8()
            val morningScore = r.u8()
            val morningZone = r.u8()
            val sportFilter = r.u8()
            return CorosFitnessHrv(seconds, timezone, score, base, hr, hrv, zone, morningScore, morningZone, sportFilter)
        }
    }
}

/**
 * tag 8 subtype 1 `ppg_hrv` (`PPGHrvInfo`, 1+35 bytes after the subtype byte, §2.7 [V]): a rich HRV
 * reading. Bytes 0-3 are the device-epoch seconds and byte 4 is the timezone; every other field is a
 * contiguous little-endian bitfield starting at byte 5 (see [bitsLE] / [CorosDailyBitField]).
 */
internal data class CorosPpgHrv(
    val deviceSeconds: Long,
    val timezoneQuarterHours: Int,
    val status: Int,
    val rmssdMilliseconds: Int,
    val lf: Int,
    val hf: Int,
    val hrBpm30s: Int,
    val respirationPerMinute30s: Int,
    val sdnnMilliseconds: Int,
    val sd1Milliseconds: Int,
    val sd2Milliseconds: Int,
    val confidence: Int,
) {
    companion object {
        const val SIZE = 35
        private const val BITSTREAM_START = 5

        fun parse(payload: ByteArray): CorosPpgHrv {
            val p = payload.copyOf(SIZE)
            val header = ByteReader(p, end = BITSTREAM_START)
            val seconds = header.u32le()
            val timezone = header.s8()
            val bits = p.copyOfRange(BITSTREAM_START, p.size)
            return CorosPpgHrv(
                deviceSeconds = seconds,
                timezoneQuarterHours = timezone,
                status = bits.bitsLE(0, 3).toInt(),
                rmssdMilliseconds = bits.bitsLE(3, 32).toInt(),
                lf = bits.bitsLE(35, 10).toInt(),
                hf = bits.bitsLE(45, 10).toInt(),
                hrBpm30s = bits.bitsLE(55, 18).toInt(),
                respirationPerMinute30s = bits.bitsLE(73, 17).toInt(),
                sdnnMilliseconds = bits.bitsLE(90, 32).toInt(),
                sd1Milliseconds = bits.bitsLE(122, 32).toInt(),
                sd2Milliseconds = bits.bitsLE(154, 32).toInt(),
                confidence = bits.bitsLE(186, 17).toInt(),
            )
        }
    }
}

/**
 * tag 8 subtype 2 `hrv_base` (1+16 bytes after the subtype byte, §2.8 [V]): a baseline-candidate
 * marker. Only the timestamp is stored by the phone (a sorted baseline-timestamp array); bytes 5-7 are
 * logged as ave/base/days but the mapping is [I] beyond the log labels and nothing reads them back, so
 * they are not decoded here. The candidate-selection itself is phone-side (§4) and out of scope.
 */
internal data class CorosHrvBaseMarker(val deviceSeconds: Long) {
    companion object {
        const val SIZE = 16

        fun parse(payload: ByteArray): CorosHrvBaseMarker {
            val r = ByteReader(payload.copyOf(SIZE))
            return CorosHrvBaseMarker(r.u32le())
        }
    }
}

/**
 * tag 8 subtype 3 `rhm` (`DailyRhm`, 1+26 bytes after the subtype byte, §2.9 [V]): one combined
 * heart-rate/HRV/resting-HR/SpO2/respiratory-rate/stress reading. [stress] range is undeclared by the
 * spec (0..100 is [I]); bytes 12-25 are reserved/unused and not decoded.
 */
internal data class CorosRhm(
    val deviceSeconds: Long,
    val timezoneQuarterHours: Int,
    val hr: Int,
    val hrvMilliseconds: Int,
    val restingHr: Int,
    val respirationPerMinute: Int,
    val spo2Percent: Int,
    val stress: Int,
    val stressLevel: Int,
) {
    companion object {
        const val SIZE = 26
        private const val RESPIRATION_MASK = 0x3F
        private const val SPO2_SHIFT = 6
        private const val SPO2_MASK = 0x7F
        private const val STRESS_LEVEL_MASK = 0x07

        fun parse(payload: ByteArray): CorosRhm {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val timezone = r.s8()
            val hr = r.u8()
            val hrv = r.u8()
            val restingHr = r.u8()
            val packed = r.u16le()
            val respiration = packed and RESPIRATION_MASK
            val spo2 = (packed ushr SPO2_SHIFT) and SPO2_MASK
            val stress = r.u8()
            val stressLevelByte = r.u8()
            return CorosRhm(seconds, timezone, hr, hrv, restingHr, respiration, spo2, stress, stressLevelByte and STRESS_LEVEL_MASK)
        }
    }
}

/** tag 8 subtype 4 `stress` (`DailyStress`, 1+20 bytes after the subtype byte, §2.10 [V]). The packed
 * score bits at offset 8 (score/score_hrv/score_hr) have no `HealthRecord` use and are not decoded. */
internal data class CorosDailyStress(
    val deviceSeconds: Long,
    val timezoneQuarterHours: Int,
    val stress: Int,
    val stressHrv: Int,
    val stressHr: Int,
) {
    companion object {
        const val SIZE = 20

        fun parse(payload: ByteArray): CorosDailyStress {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val timezone = r.s8()
            val stress = r.u8()
            val stressHrv = r.u8()
            val stressHr = r.u8()
            return CorosDailyStress(seconds, timezone, stress, stressHrv, stressHr)
        }
    }
}

/** tag 8 subtype 5 `ppg_hrv_brief` (`PPGHrvInfo`, compact form, 1+14 bytes after the subtype byte,
 * §2.11 [V]): the same metric family as [CorosPpgHrv] with fewer fields, all plain byte offsets. */
internal data class CorosPpgHrvBrief(
    val deviceSeconds: Long,
    val timezoneQuarterHours: Int,
    val rmssdMilliseconds: Int,
    val hrBpm30s: Int,
    val respirationPerMinute30s: Int,
    val confidence: Int,
) {
    companion object {
        const val SIZE = 14

        fun parse(payload: ByteArray): CorosPpgHrvBrief {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val timezone = r.s8()
            val rmssd = r.u8()
            val hr30s = r.u8()
            val br30s = r.u8()
            val confidence = r.u8()
            return CorosPpgHrvBrief(seconds, timezone, rmssd, hr30s, br30s, confidence)
        }
    }
}

/**
 * tag 9 `sleep_non_fixed_heart` (5 + 2n bytes, §2.12 [V] as corrected): delta-coded sleep heart-rate
 * samples feeding the same (timestamp, bpm) curve as tag 5. Spec C's own table literally calls the
 * high byte of each sample "sleep state", which is self-contradictory (the destination array it names,
 * §2.5's, has no state field) — DeepSeek re-checked `parse_device_sleep_non_fixed_heart` on 2026-11-28
 * and confirmed the high byte is the heart rate (bpm); [CorosSleepNonFixedHeartSample.bpm] uses the
 * corrected meaning. Like tag 5, not currently mapped to a `HealthRecord` (see [CorosDailyMapper]).
 */
internal data class CorosSleepNonFixedHeartSample(val deltaTensOfSeconds: Int, val bpm: Int)

internal data class CorosSleepNonFixedHeart(val startDeviceSeconds: Long, val samples: List<CorosSleepNonFixedHeartSample>) {
    companion object {
        private const val HEADER_SIZE = 5

        fun parse(payload: ByteArray): CorosSleepNonFixedHeart {
            if (payload.size < HEADER_SIZE) return CorosSleepNonFixedHeart(0L, emptyList())
            val r = ByteReader(payload)
            val start = r.u32le()
            val declaredCount = r.u8()
            val available = r.remaining / 2
            val count = minOf(declaredCount, available)
            val samples = List(count) { CorosSleepNonFixedHeartSample(r.u8(), r.u8()) }
            return CorosSleepNonFixedHeart(start, samples)
        }
    }
}

/** tag 10 `reset_hrm` (9 bytes, §2.13 [V]): resting heart-rate sample. Bytes 5-8 are reserved/unused. */
internal data class CorosResetHrm(val deviceSeconds: Long, val restingBpm: Int) {
    companion object {
        const val SIZE = 9

        fun parse(payload: ByteArray): CorosResetHrm {
            val r = ByteReader(payload.copyOf(SIZE))
            val seconds = r.u32le()
            val bpm = r.u8()
            return CorosResetHrm(seconds, bpm)
        }
    }
}
