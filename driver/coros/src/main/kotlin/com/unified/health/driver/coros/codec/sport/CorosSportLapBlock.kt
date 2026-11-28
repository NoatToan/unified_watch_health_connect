package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.MalformedPayloadException
import java.time.Instant

/**
 * Block 129 `COROS_LAP_INFO` (`D_sport_blocks.md` §3 [V] `ItemNewLapInfoPackage.unpack`). Base fields
 * are read at their absolute offsets (7-byte header, base starts at record+7, `baseLength` = 85 so
 * the kind trailer starts at record+92); the run-kind trailer's cadence is read only when [kind] is
 * [CorosSportType.KIND_RUN] and the block is long enough — every other kind's trailer layout is out
 * of scope for v1 (TODO(coros-protocol): add bike/swim/ski/... trailers once needed). Ascent/descent
 * are **not** read from the run trailer: `D_sport_blocks.md` §3's own "remaining base fields" list
 * already has a kind-independent `elevGain(m)`/`descent(m)` pair in the base section itself.
 *
 * Run-trailer offsets below are `+1` from `D_sport_blocks.md` §3's own prose from `avgStepLen`
 * onward: DeepSeek re-read `ItemNewLapInfoPackage.unpackRun` directly (2026-11-29,
 * `rea-output/coros/spec/qa/ts_block129_trailer.log`) and found the prose mis-sized `avgStepLen` as 1 byte where
 * the real code always consumes a full `u16` (`ByteBuffer.getShort() & 255`) even though only the
 * low byte is meaningful — shifting every following field by one byte. That same re-read found the
 * spec's own §9.2 test vector was generated with **block 128's** run-trailer layout by mistake (its
 * first 4 trailer bytes `55 5c 00 e8 03 00 00 6e` decode as 128's cadence/maxCadence/stepCount/
 * avgStepLen = 85/92/1000/110, matching that vector's "Expected" line only by that coincidence) —
 * so this driver's own cadence test uses a hand-built trailer vector instead of §9.2's, documented in
 * [com.unified.health.driver.coros.codec.sport.CorosSportLapBlockTest].
 */
internal object CorosSportLapBlock {

    data class Lap(
        val start: Instant,
        val end: Instant,
        val distanceMeters: Double,
        val calories: Int,
        val avgHeartRate: Int?,
        val maxHeartRate: Int?,
        val avgCadence: Int?,
        val maxCadence: Int?,
        val ascentMeters: Double?,
        val descentMeters: Double?,
    )

    private const val OFFSET_DURATION_CENTISECONDS = 14
    private const val OFFSET_PAUSE_DURATION_CENTISECONDS = 18
    private const val OFFSET_DISTANCE_CM = 22
    private const val OFFSET_CALORIES_CAL = 26
    private const val OFFSET_AVG_HR = 30
    private const val OFFSET_MAX_HR = 31
    private const val OFFSET_RECORD_UTC_CENTISECONDS = 37
    private const val OFFSET_ELEVATION_GAIN_M = 58
    private const val OFFSET_ELEVATION_LOSS_M = 62
    private const val MIN_BLOCK_SIZE = OFFSET_ELEVATION_LOSS_M + 4

    private const val TRAILER_START = 92
    private const val TRAILER_OFFSET_AVG_CADENCE = 6
    private const val TRAILER_OFFSET_MAX_CADENCE = 7

    private val PLAUSIBLE_BPM = 1..250

    /**
     * @param kind [CorosSportType.kindOf] of the activity this lap belongs to (a property of the
     *  whole file, not of one lap block) — selects whether the run trailer is read at all.
     *
     * TODO(coros-protocol): `recordUtc` is treated as this lap's *end* instant (the moment it was
     *  closed out), with `start = end - (duration + pauseDuration)` — the spec's own test vector
     *  (§9.2) only asserts the raw `recordUtc`/`duration`/`pauseDuration` values, not which end of
     *  the lap `recordUtc` anchors; confirm against a real watch or capture.
     */
    fun parse(block: ByteArray, kind: Int): Lap {
        if (block.size < MIN_BLOCK_SIZE) {
            throw MalformedPayloadException("Block 129 is ${block.size} bytes, need at least $MIN_BLOCK_SIZE")
        }
        val recordUtcCentiseconds = ByteReader(block, OFFSET_RECORD_UTC_CENTISECONDS, OFFSET_RECORD_UTC_CENTISECONDS + 8).u64le()
        val end = Instant.ofEpochMilli(recordUtcCentiseconds * 10)
        val durationMs = i32At(block, OFFSET_DURATION_CENTISECONDS) * 10L
        val pauseDurationMs = i32At(block, OFFSET_PAUSE_DURATION_CENTISECONDS) * 10L
        val start = end.minusMillis(durationMs + pauseDurationMs)

        val distanceCm = i32At(block, OFFSET_DISTANCE_CM)
        val calories = i32At(block, OFFSET_CALORIES_CAL)
        val avgHr = (block[OFFSET_AVG_HR].toInt() and 0xFF).takeIf { it in PLAUSIBLE_BPM }
        val maxHr = (block[OFFSET_MAX_HR].toInt() and 0xFF).takeIf { it in PLAUSIBLE_BPM }
        val ascentMeters = i32At(block, OFFSET_ELEVATION_GAIN_M).toDouble()
        val descentMeters = i32At(block, OFFSET_ELEVATION_LOSS_M).toDouble()

        var avgCadence: Int? = null
        var maxCadence: Int? = null
        if (kind == CorosSportType.KIND_RUN) {
            byteAt(block, TRAILER_START + TRAILER_OFFSET_AVG_CADENCE)?.let { avgCadence = it }
            byteAt(block, TRAILER_START + TRAILER_OFFSET_MAX_CADENCE)?.let { maxCadence = it }
        }

        return Lap(
            start = start,
            end = end,
            distanceMeters = distanceCm / 100.0,
            calories = calories,
            avgHeartRate = avgHr,
            maxHeartRate = maxHr,
            avgCadence = avgCadence,
            maxCadence = maxCadence,
            ascentMeters = ascentMeters,
            descentMeters = descentMeters,
        )
    }

    private fun i32At(block: ByteArray, offset: Int): Int = ByteReader(block, offset, offset + 4).s32le()

    private fun byteAt(block: ByteArray, offset: Int): Int? =
        if (offset < block.size) block[offset].toInt() and 0xFF else null
}
