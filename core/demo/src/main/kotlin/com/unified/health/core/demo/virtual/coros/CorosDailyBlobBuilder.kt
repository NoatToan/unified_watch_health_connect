package com.unified.health.core.demo.virtual.coros

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Builds a synthetic but protocol-correct daily blob (sync data index 5, no cmd 186 header query,
 * `rea-output/coros/spec/C_daily_native.md` §1.9): one v2 block header (`A5 5A` marker, `unit_count`
 * `B = 1` so every record's own `a` unit count doubles as its exact byte length, valid CRC16) followed
 * by time + HR + exercise/steps + sleep-state + RHM (HR/HRV/resting-HR/respiration/SpO2/stress)
 * records — covering every category `driver/coros`'s `CorosDailyDecoder`/`CorosDailyMapper` maps to a
 * `HealthRecord` (§2, §5), per the task brief.
 *
 * Record framing is the "compact v1" (3-bit tag, 1-byte header) or "main v1" (5-bit tag, 2-byte
 * header) form from `CorosDailyRecordScanner`'s own KDoc: `payload_len = a*B - headerLen`, so with
 * `B = 1` fixed, `a = payload.size + headerLen` gives byte-exact control with no block-header churn.
 * [mainWord] is the precise bitwise inverse of that scanner's `tag`/`a` extraction formulas (verified
 * by symbolic substitution against `decodeAt`, not just the one block-header worked example).
 */
internal object CorosDailyBlobBuilder {

    private const val DEVICE_EPOCH_SECONDS = 1_388_534_400L

    /** `B`: every record below is built with `headerLen + payload.size` as its own `a`, so this never scales anything. */
    private const val UNIT_COUNT = 1
    private const val BLOCK_SUBHEADER_LENGTH = 14

    private const val TAG_FITNESS_TIME = 0
    private const val TAG_FITNESS_HRM = 1
    private const val TAG_FITNESS_EXERCISE = 2
    private const val TAG_SLEEP_STATE = 4
    private const val TAG_CONTAINER = 8
    private const val TAG_RESET_HRM = 10
    private const val TAG_BLOCK_HEADER = 0x1F

    private const val SUBTYPE_FITNESS_HRV = 0
    private const val SUBTYPE_RHM = 3

    private val HR_STEP = listOf(-3, -2, -1, 0, 1, 2, 3)

    /** `(offsetSeconds after the night's start, stateCode)`; the final point only closes the previous segment (no stage of its own). */
    private val SLEEP_POINTS = listOf(
        0L to 1, // settling in ("awake")
        300L to 3, // light @5 min
        3_600L to 4, // deep @1h
        7_200L to 3, // light @2h
        10_800L to 5, // REM ("eye") @3h
        12_600L to 3, // light @3.5h
        16_200L to 4, // deep @4.5h
        21_600L to 3, // light @6h
        25_200L to 0, // wakeup @7h
    )

    /** `(secondsAgo at start, secondsAgo at end, steps)`, chronological, non-overlapping, all within the last 9h. */
    private val STEP_WINDOWS = listOf(
        Triple(32_400L, 31_500L, 320),
        Triple(28_800L, 27_720L, 260),
        Triple(23_400L, 21_600L, 540),
        Triple(18_000L, 16_200L, 180),
        Triple(14_400L, 11_880L, 760),
        Triple(10_800L, 9_900L, 300),
        Triple(7_200L, 5_400L, 480),
        Triple(2_700L, 1_800L, 140),
    )

    fun build(now: Instant): ByteArray {
        val zone = ZoneId.systemDefault()
        val offsetSeconds = zone.rules.getOffset(now).totalSeconds
        val tzQuarterHours = (offsetSeconds / 60) / 15 // CorosTimeZone.quarterHourByte's own formula.

        fun deviceSeconds(instant: Instant) = instant.epochSecond - DEVICE_EPOCH_SECONDS

        val out = ByteArrayOutputStream()
        writeBlockHeader(out)

        // tag 0 first: anchors the timezone CorosDailyMapper buckets every tag2/tag10 record by.
        writeCompactRecord(out, TAG_FITNESS_TIME, fitnessTimePayload(deviceSeconds(now), tzQuarterHours))

        var bpm = 64
        var t = now.minusSeconds(9 * 3600L)
        while (t.isBefore(now)) {
            bpm = (bpm + HR_STEP.random()).coerceIn(58, 96)
            writeCompactRecord(out, TAG_FITNESS_HRM, fitnessHrmPayload(deviceSeconds(t) / 60, bpm, autoDetect = 1))
            t = t.plusSeconds(12 * 60L)
        }

        for ((startAgo, endAgo, steps) in STEP_WINDOWS) {
            val start = now.minusSeconds(startAgo)
            val end = now.minusSeconds(endAgo)
            writeCompactRecord(
                out,
                TAG_FITNESS_EXERCISE,
                fitnessExercisePayload(
                    startMinutes = deviceSeconds(start) / 60,
                    endMinutes = deviceSeconds(end) / 60,
                    durationSeconds = (startAgo - endAgo).toInt(),
                    calories = (steps * 0.04).toInt().coerceAtLeast(1),
                    steps = steps,
                ),
            )
        }

        val sleepStart = sleepWindowStart(now, zone)
        SLEEP_POINTS.forEach { (offsetSec, stateCode) ->
            writeCompactRecord(out, TAG_SLEEP_STATE, sleepStatePayload(deviceSeconds(sleepStart.plusSeconds(offsetSec)), stateCode))
        }

        writeMainRecord(out, TAG_RESET_HRM, resetHrmPayload(deviceSeconds(now.minusSeconds(5 * 3600L)), restingBpm = 52))

        // tag 8 subtype 0 `fitness_hrv`: the *only* daily-blob record `CorosDailyMapper` maps to
        // HealthRecord.HeartRateVariability — RHM's own `hrv_value` (subtype 3) is parsed but
        // deliberately excluded from that mapping (see its class doc), so this is required on its
        // own, not redundant with the RHM records below.
        writeMainRecord(out, TAG_CONTAINER, fitnessHrvPayload(deviceSeconds(now.minusSeconds(6 * 3600L)), tzQuarterHours, hr = 66, hrvMs = 48))
        writeMainRecord(out, TAG_CONTAINER, fitnessHrvPayload(deviceSeconds(now.minusSeconds(2 * 3600L)), tzQuarterHours, hr = 71, hrvMs = 55))

        writeMainRecord(
            out,
            TAG_CONTAINER,
            rhmPayload(
                deviceSeconds(now.minusSeconds(4 * 3600L)), tzQuarterHours,
                hr = 68, hrvMs = 46, restingHr = 52, respiration = 14, spo2 = 97, stress = 28, stressLevel = 1,
            ),
        )
        writeMainRecord(
            out,
            TAG_CONTAINER,
            rhmPayload(
                deviceSeconds(now.minusSeconds(1 * 3600L)), tzQuarterHours,
                hr = 74, hrvMs = 52, restingHr = 52, respiration = 15, spo2 = 98, stress = 41, stressLevel = 2,
            ),
        )

        return out.toByteArray()
    }

    /** "The night that ends on today's morning" window (`core/data`'s `LocalHealthDataRepository`'s own convention; same anchor `GarminSimulatedFiles` uses, so Sleep shows up regardless of what time of day the test runs). */
    private fun sleepWindowStart(now: Instant, zone: ZoneId): Instant {
        val nowZoned = now.atZone(zone)
        return if (nowZoned.toLocalTime().isBefore(LocalTime.NOON)) {
            now.minusSeconds(8 * 3600L)
        } else {
            nowZoned.toLocalDate().minusDays(1).atTime(23, 0).atZone(zone).toInstant()
        }
    }

    /** tag 0 `fitness_time`, 7 bytes: `deviceSeconds u32 LE | timezone s8` (2 bytes padding, unread). */
    private fun fitnessTimePayload(deviceSeconds: Long, tzQuarterHours: Int): ByteArray {
        val payload = ByteArray(7)
        payload.putU32LE(0, deviceSeconds)
        payload[4] = tzQuarterHours.toByte()
        return payload
    }

    /** tag 1 `fitness_hrm`, 5 bytes: `deviceMinutes u24 LE | bpm u8 | autoDetect u8`. */
    private fun fitnessHrmPayload(deviceMinutes: Long, bpm: Int, autoDetect: Int): ByteArray {
        val payload = ByteArray(5)
        payload[0] = deviceMinutes.toByte()
        payload[1] = (deviceMinutes ushr 8).toByte()
        payload[2] = (deviceMinutes ushr 16).toByte()
        payload[3] = bpm.toByte()
        payload[4] = autoDetect.toByte()
        return payload
    }

    /** tag 2 `fitness_exercise`, 11 bytes, bit-packed LSB-first from byte 0 (startMin[0,24) | endMin[24,24) | durationSec[48,10) | calories[58,18) | steps[76,12)). */
    private fun fitnessExercisePayload(startMinutes: Long, endMinutes: Long, durationSeconds: Int, calories: Int, steps: Int): ByteArray {
        val payload = ByteArray(11)
        payload.putBitsLE(0, 24, startMinutes)
        payload.putBitsLE(24, 24, endMinutes)
        payload.putBitsLE(48, 10, durationSeconds.toLong())
        payload.putBitsLE(58, 18, calories.toLong())
        payload.putBitsLE(76, 12, steps.toLong())
        return payload
    }

    /** tag 4 `fitness_sleep_state`, 5 bytes: `deviceSeconds u32 LE | stateCode u8`. */
    private fun sleepStatePayload(deviceSeconds: Long, stateCode: Int): ByteArray {
        val payload = ByteArray(5)
        payload.putU32LE(0, deviceSeconds)
        payload[4] = stateCode.toByte()
        return payload
    }

    /** tag 10 `reset_hrm`, 9 bytes: `deviceSeconds u32 LE | restingBpm u8` (4 bytes reserved, unread). */
    private fun resetHrmPayload(deviceSeconds: Long, restingBpm: Int): ByteArray {
        val payload = ByteArray(9)
        payload.putU32LE(0, deviceSeconds)
        payload[4] = restingBpm.toByte()
        return payload
    }

    /** tag 8 subtype 0 `fitness_hrv` (`HrvItem`): 1 subtype byte + 13-byte struct. Field order (`CorosFitnessHrv.parse`): seconds(0-3) | timezone(4) | score(5) | base(6) | hr(7) | hrv(8) | zone(9) | morningScore(10) | morningZone(11) | sportFilter(12) — only `hr`/`hrv` carry real values here, the rest are vendor-internal scores with no `HealthRecord` counterpart. */
    private fun fitnessHrvPayload(deviceSeconds: Long, tzQuarterHours: Int, hr: Int, hrvMs: Int): ByteArray {
        val struct = ByteArray(13)
        struct.putU32LE(0, deviceSeconds)
        struct[4] = tzQuarterHours.toByte()
        struct[7] = hr.toByte()
        struct[8] = hrvMs.toByte()
        return byteArrayOf(SUBTYPE_FITNESS_HRV.toByte()) + struct
    }

    /** tag 8 subtype 3 `rhm` (`DailyRhm`): 1 subtype byte + 26-byte struct (14 bytes reserved, unread). */
    private fun rhmPayload(
        deviceSeconds: Long,
        tzQuarterHours: Int,
        hr: Int,
        hrvMs: Int,
        restingHr: Int,
        respiration: Int,
        spo2: Int,
        stress: Int,
        stressLevel: Int,
    ): ByteArray {
        val struct = ByteArray(26)
        struct.putU32LE(0, deviceSeconds)
        struct[4] = tzQuarterHours.toByte()
        struct[5] = hr.toByte()
        struct[6] = hrvMs.toByte()
        struct[7] = restingHr.toByte()
        val packed = (respiration and 0x3F) or ((spo2 and 0x7F) shl 6)
        struct.putU16LE(8, packed)
        struct[10] = stress.toByte()
        struct[11] = (stressLevel and 0x07).toByte()
        return byteArrayOf(SUBTYPE_RHM.toByte()) + struct
    }

    /** `(a<<4)|(tag<<1)`, bit0 left clear (compact-form marker); the exact inverse of `decodeAt`'s `tag=(byte0>>1)&7, a=(byte0>>4)&0xF`. */
    private fun compactHeaderByte(tag: Int, a: Int): Int {
        require(tag in 0..7) { "compact tag $tag does not fit in 3 bits" }
        require(a in 0..15) { "compact record needs a=$a, does not fit in 4 bits" }
        return ((a and 0x0F) shl 4) or ((tag and 0x07) shl 1)
    }

    /**
     * The 2-byte "main v1"/block-header discriminator word, bit0 set (non-compact marker): tag's low
     * 3 bits -> word bits 1-3, tag's high 2 bits -> word bits 8-9, a's low 4 bits -> word bits 4-7,
     * a's high 6 bits -> word bits 10-15. The exact bitwise inverse of `decodeAt`'s
     * `tag=((word>>5)&0x18)|((word>>1)&7)`, `a=((word>>6)&0x3F0)|((word>>4)&0xF)` (every placed range
     * is disjoint, so OR-assembly round-trips through those two shift-and-mask formulas exactly).
     */
    private fun mainWord(tag: Int, a: Int): Int {
        require(tag in 0..31) { "tag $tag does not fit in 5 bits" }
        require(a in 0..1023) { "a=$a does not fit in 10 bits" }
        var word = 1
        word = word or ((tag and 0x07) shl 1)
        word = word or (((tag ushr 3) and 0x03) shl 8)
        word = word or ((a and 0x0F) shl 4)
        word = word or (((a ushr 4) and 0x3F) shl 10)
        return word and 0xFFFF
    }

    private fun writeCompactRecord(out: ByteArrayOutputStream, tag: Int, payload: ByteArray) {
        out.write(compactHeaderByte(tag, a = payload.size + 1))
        out.write(payload)
    }

    private fun writeMainRecord(out: ByteArrayOutputStream, tag: Int, payload: ByteArray) {
        val word = mainWord(tag, a = payload.size + 2)
        out.write(word and 0xFF)
        out.write((word ushr 8) and 0xFF)
        out.write(payload)
    }

    /** v2 block header (§1.2.3): 2-byte word (tag `0x1F`, declared sub-header length 14) + the 14-byte `A5 5A`-marked sub-header itself, CRC over its first 12 bytes. */
    private fun writeBlockHeader(out: ByteArrayOutputStream) {
        val word = mainWord(TAG_BLOCK_HEADER, a = BLOCK_SUBHEADER_LENGTH)
        out.write(word and 0xFF)
        out.write((word ushr 8) and 0xFF)
        val sub = ByteArray(BLOCK_SUBHEADER_LENGTH)
        sub[0] = 0xA5.toByte()
        sub[1] = 0x5A.toByte()
        // bytes 2-3 (block_id) and 5-11 (reserved) stay zero: not consumed by the scanner.
        sub[4] = UNIT_COUNT.toByte()
        val crc = CorosWireCrc.crc16(sub, offset = 0, length = 12)
        sub.putU16LE(12, crc)
        out.write(sub)
    }
}
