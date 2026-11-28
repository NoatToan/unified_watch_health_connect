package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.proto.FieldType
import com.unified.health.driver.coros.proto.FieldValue
import com.unified.health.driver.coros.proto.SportLapPb
import com.unified.health.driver.coros.proto.SportSummaryPb
import java.time.Instant

/**
 * Maps block-191 `SportSummaryPb`/`SportLapPb` (Wire, `:driver:coros-proto`) onto the same
 * intermediate shapes blocks 128/129 produce ([CorosSportSummaryBlock.Summary]/[CorosSportLapBlock.Lap]),
 * using the `FieldType` keys the 4.11.8 summary/lap converters themselves read
 * (`D_sport_blocks.md` §8 "Keys read by the 4.11.8 summary converter"/"Lap records").
 *
 * `start`/`end` timestamps are the keys' own documented unit (ms, u64) directly — no `×10`
 * conversion, unlike blocks 128/129's legacy centisecond fields.
 */
internal object CorosSportPbMapper {

    fun summary(pb: SportSummaryPb): CorosSportSummaryBlock.Summary? {
        val fields = pb.summary?.fields ?: return null
        val startMs = long(fields, FieldType.FIELD_TYPE_START_TIMESTAMP.value) ?: return null
        val endMs = long(fields, FieldType.FIELD_TYPE_END_TIMESTAMP.value) ?: startMs
        return CorosSportSummaryBlock.Summary(
            start = Instant.ofEpochMilli(startMs),
            end = Instant.ofEpochMilli(endMs),
            sportType = int(fields, FieldType.FIELD_TYPE_SPORT_TYPE.value) ?: 0,
            distanceMeters = double(fields, FieldType.FIELD_TYPE_DISTANCE.value) ?: 0.0,
            activeKcal = int(fields, FieldType.FIELD_TYPE_CALORIES.value) ?: 0,
            avgHeartRate = int(fields, FieldType.FIELD_TYPE_AVG_HEARTRATE.value),
            maxHeartRate = int(fields, FieldType.FIELD_TYPE_MAX_HEARTRATE.value),
        )
    }

    /** Laps with no usable `utc_ms` (field 110) are dropped: there is no other timestamp to anchor them to. */
    fun laps(pb: SportLapPb): List<CorosSportLapBlock.Lap> = pb.lap.mapNotNull { item -> lap(item.fields) }

    private fun lap(fields: Map<Int, FieldValue>): CorosSportLapBlock.Lap? {
        val endMs = long(fields, FieldType.FIELD_TYPE_UTC_MS.value) ?: return null
        val durationMs = long(fields, FieldType.FIELD_TYPE_DURATION_MS.value) ?: 0L
        val pauseMs = long(fields, FieldType.FIELD_TYPE_PAUSE_DURATION_MS.value) ?: 0L
        val end = Instant.ofEpochMilli(endMs)
        return CorosSportLapBlock.Lap(
            start = end.minusMillis(durationMs + pauseMs),
            end = end,
            distanceMeters = double(fields, FieldType.FIELD_TYPE_DISTANCE.value) ?: 0.0,
            calories = int(fields, FieldType.FIELD_TYPE_CALORIES.value) ?: 0,
            avgHeartRate = int(fields, FieldType.FIELD_TYPE_AVG_HEARTRATE.value),
            maxHeartRate = int(fields, FieldType.FIELD_TYPE_MAX_HEARTRATE.value),
            avgCadence = int(fields, FieldType.FIELD_TYPE_AVG_CADENCE.value),
            maxCadence = int(fields, FieldType.FIELD_TYPE_MAX_CADENCE.value),
            ascentMeters = double(fields, FieldType.FIELD_TYPE_ELEV_GAIN.value),
            descentMeters = double(fields, FieldType.FIELD_TYPE_ELEV_LOSS.value),
        )
    }

    private fun raw(fields: Map<Int, FieldValue>, key: Int): Double? = fields[key]?.let { CorosSportFieldValues.numeric(it) }
    private fun long(fields: Map<Int, FieldValue>, key: Int): Long? = raw(fields, key)?.toLong()
    private fun int(fields: Map<Int, FieldValue>, key: Int): Int? = raw(fields, key)?.toInt()
    private fun double(fields: Map<Int, FieldValue>, key: Int): Double? = raw(fields, key)
}
