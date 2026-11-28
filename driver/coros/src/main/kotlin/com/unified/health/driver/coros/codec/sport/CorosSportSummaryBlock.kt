package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.MalformedPayloadException
import java.time.Instant

/**
 * Block 128 `COROS_SUMMARY_INFO` (`D_sport_blocks.md` §2 [V] `ItemActivityPackage.unpack`). Only the
 * fields [com.unified.health.core.model.HealthRecord.Workout] needs are read, at their *absolute*
 * offsets from the record start (header `version|headLength|baseLength|diffLength` is not otherwise
 * consulted: every field read here is well inside the record's *mandatory* base region, present
 * regardless of the optional tail — "Mandatory base ends at 314", §2). The kind-specific trailer
 * (run/bike/... cadence etc.) is [CorosSportLapBlock]'s concern for laps, not the summary's.
 */
internal object CorosSportSummaryBlock {

    data class Summary(
        val start: Instant,
        val end: Instant,
        val sportType: Int,
        val distanceMeters: Double,
        val activeKcal: Int,
        val avgHeartRate: Int?,
        val maxHeartRate: Int?,
    )

    private const val OFFSET_START_TIMESTAMP = 39
    private const val OFFSET_END_TIMESTAMP = 48
    private const val OFFSET_DISTANCE_CM = 66
    private const val OFFSET_DURATION_CENTISECONDS = 70
    private const val OFFSET_CALORIES_SMALL_CAL = 74
    private const val OFFSET_AVG_HR = 78
    private const val OFFSET_MAX_HR = 79
    private const val OFFSET_SPORT_TYPE = 130
    private const val MIN_BLOCK_SIZE = OFFSET_SPORT_TYPE + 2

    private val PLAUSIBLE_BPM = 1..250

    fun parse(block: ByteArray): Summary {
        if (block.size < MIN_BLOCK_SIZE) {
            throw MalformedPayloadException("Block 128 is ${block.size} bytes, need at least $MIN_BLOCK_SIZE")
        }
        val startCentiseconds = u64At(block, OFFSET_START_TIMESTAMP)
        var endCentiseconds = u64At(block, OFFSET_END_TIMESTAMP)
        val durationCentiseconds = u32At(block, OFFSET_DURATION_CENTISECONDS)
        if (endCentiseconds == startCentiseconds && durationCentiseconds > 0) {
            // §2 fallback: "if endTimestamp == startTimestamp and sportDuration > 0, end = start + duration".
            endCentiseconds = startCentiseconds + durationCentiseconds
        }
        val distanceCm = i32At(block, OFFSET_DISTANCE_CM)
        val caloriesSmallCal = i32At(block, OFFSET_CALORIES_SMALL_CAL)
        val avgHr = block[OFFSET_AVG_HR].toInt() and 0xFF
        val maxHr = block[OFFSET_MAX_HR].toInt() and 0xFF
        val sportType = ByteReader(block, OFFSET_SPORT_TYPE, OFFSET_SPORT_TYPE + 2).u16le()

        return Summary(
            start = Instant.ofEpochMilli(startCentiseconds * 10),
            end = Instant.ofEpochMilli(endCentiseconds * 10),
            sportType = sportType,
            distanceMeters = distanceCm / 100.0,
            activeKcal = (caloriesSmallCal / 1000.0).toInt(),
            avgHeartRate = avgHr.takeIf { it in PLAUSIBLE_BPM },
            maxHeartRate = maxHr.takeIf { it in PLAUSIBLE_BPM },
        )
    }

    /** Every multi-byte field read here is little-endian and, per the vendor's own data, always non-negative. */
    private fun u64At(block: ByteArray, offset: Int): Long = ByteReader(block, offset, offset + 8).u64le()

    private fun u32At(block: ByteArray, offset: Int): Long = ByteReader(block, offset, offset + 4).u32le()

    private fun i32At(block: ByteArray, offset: Int): Int = ByteReader(block, offset, offset + 4).s32le()
}
