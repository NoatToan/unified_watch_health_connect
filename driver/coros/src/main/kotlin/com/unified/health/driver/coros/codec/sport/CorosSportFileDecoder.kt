package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.model.HealthRecord
import com.unified.health.driver.coros.proto.SportLapPb
import com.unified.health.driver.coros.proto.SportSummaryPb
import java.io.IOException
import java.time.Instant

/**
 * Decodes a whole sport file (sync data index 0) into vendor-neutral [HealthRecord]s
 * (`B_sync_dataformats.md` §2.1, `D_sport_blocks.md`, task brief item 2f): [CorosW4BlockStream]
 * splits it into blocks, which are then dispatched by type — 128 summary, 129 laps, GPS 100-106/166,
 * 126 heart-rate frequency, 191 `SPORT_INFO_PB` (TLV-split by [CorosSportInfoPbSplitter] then
 * protobuf-decoded via `:driver:coros-proto` + [CorosSportPbMapper]). Any other block type is simply
 * not mapped to a record (already consumed/skipped-by-length by the scanner); a block's own CRC is
 * checked by the scanner, never by this class.
 *
 * Block 128/129 and block-191 `SportSummaryPb`/`SportLapPb` are two independent sources for the same
 * information (`"128/129 for older files, 191 for newer ones"`): when a legacy 128 summary decodes
 * successfully it wins (it has the richer, hand-verified-vector test coverage); 191's `SummaryPb` is
 * used only as a fallback when no 128 block is present. The same preference applies to laps.
 */
internal object CorosSportFileDecoder {

    data class DecodeResult(val records: List<HealthRecord>, val warnings: List<String>)

    private const val TYPE_SUMMARY = 128
    private const val TYPE_LAP = 129
    private const val TYPE_MULTISPORT_HEAD = 118
    private const val TYPE_HR_FREQUENCY = 126
    private const val TYPE_SPORT_INFO_PB = 191
    private const val SPORT_INFO_RECORD_TYPE_SUMMARY = 0
    private const val SPORT_INFO_RECORD_TYPE_LAP = 1
    private val PLAUSIBLE_BPM = 1..250

    fun decode(bytes: ByteArray): DecodeResult {
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) == TYPE_MULTISPORT_HEAD) {
            // §1.1: the 118 head's own payload only names byte-range lengths; the summary/per-sport
            // segments that follow are raw sub-streams, not further [type][len][crc] blocks our
            // generic scanner understands. Decoding those sub-streams correctly needs slicing by
            // those declared lengths first — out of scope for v1 (TODO(coros-protocol)); fail safe
            // (no records) rather than risk misinterpreting the sub-stream bytes as bogus blocks.
            return DecodeResult(emptyList(), listOf("Multi-sport (118) files are not decoded yet; file skipped"))
        }

        val scan = CorosW4BlockStream.scan(bytes)
        val warnings = scan.warnings.toMutableList()

        var summary128: ByteArray? = null
        val lap129Payloads = mutableListOf<ByteArray>()
        val gpsBlocksByType = mutableMapOf<Int, ByteArray>()
        val hrFrequencyBytes = mutableListOf<ByteArray>()
        val sportInfoRecords = mutableListOf<CorosSportInfoPbSplitter.Record>()

        for (block in scan.blocks) {
            when {
                block.type == TYPE_SUMMARY -> summary128 = summary128 ?: block.payload
                block.type == TYPE_LAP -> lap129Payloads += block.payload
                block.type in CorosSportGpsBlocks.BLOCK_TYPES -> gpsBlocksByType[block.type] = block.payload
                block.type == TYPE_HR_FREQUENCY -> hrFrequencyBytes += block.payload
                block.type == TYPE_SPORT_INFO_PB -> {
                    val split = CorosSportInfoPbSplitter.split(block.payload)
                    warnings += split.warnings
                    sportInfoRecords += split.records
                }
                else -> Unit // Unknown/unmapped block type: already consumed by length, nothing to map.
            }
        }

        val summary = summary128?.let { parseSummary128(it, warnings) }
            ?: sportInfoRecords.firstNotNullOfOrNull { parseSummaryPb(it, warnings) }
        if (summary == null) {
            warnings += "No decodable summary (block 128 or SPORT_INFO_PB SUMMARY_PB); sport file produced no records"
            return DecodeResult(emptyList(), warnings)
        }

        val kind = CorosSportType.kindOf(summary.sportType)
        val laps = lap129Payloads.mapNotNull { parseLap129(it, kind, warnings) }
            .ifEmpty { sportInfoRecords.flatMap { parseLapsPb(it, warnings) } }

        val records = mutableListOf<HealthRecord>()
        records += toWorkout(summary)
        laps.forEachIndexed { index, lap -> records += toWorkoutLap(summary.start, index, lap) }
        CorosSportGpsBlocks.zip(gpsBlocksByType).forEach { records += toGpsSample(summary.start, it) }
        if (hrFrequencyBytes.isNotEmpty()) {
            val (samples, freqWarnings) = CorosSportFrequencyBlock.decode(concat(hrFrequencyBytes))
            warnings += freqWarnings
            samples.forEach { sample ->
                val bpm = sample.value.toInt()
                if (bpm in PLAUSIBLE_BPM) {
                    records += HealthRecord.WorkoutSample(
                        workoutStart = summary.start,
                        time = Instant.ofEpochSecond(sample.timeSeconds),
                        heartRate = bpm,
                    )
                }
            }
        }
        return DecodeResult(records, warnings)
    }

    private fun parseSummary128(payload: ByteArray, warnings: MutableList<String>): CorosSportSummaryBlock.Summary? = try {
        CorosSportSummaryBlock.parse(payload)
    } catch (e: Exception) {
        warnings += "Block 128 decode failed: ${e.message}"
        null
    }

    private fun parseSummaryPb(record: CorosSportInfoPbSplitter.Record, warnings: MutableList<String>): CorosSportSummaryBlock.Summary? {
        if (record.recordType != SPORT_INFO_RECORD_TYPE_SUMMARY) return null
        return try {
            CorosSportPbMapper.summary(SportSummaryPb.ADAPTER.decode(record.payload))
        } catch (e: IOException) {
            warnings += "SPORT_INFO_PB SummaryPb decode failed: ${e.message}"
            null
        }
    }

    private fun parseLap129(payload: ByteArray, kind: Int, warnings: MutableList<String>): CorosSportLapBlock.Lap? = try {
        CorosSportLapBlock.parse(payload, kind)
    } catch (e: Exception) {
        warnings += "Block 129 decode failed: ${e.message}"
        null
    }

    private fun parseLapsPb(record: CorosSportInfoPbSplitter.Record, warnings: MutableList<String>): List<CorosSportLapBlock.Lap> {
        if (record.recordType != SPORT_INFO_RECORD_TYPE_LAP) return emptyList()
        return try {
            CorosSportPbMapper.laps(SportLapPb.ADAPTER.decode(record.payload))
        } catch (e: IOException) {
            warnings += "SPORT_INFO_PB LapPb decode failed: ${e.message}"
            emptyList()
        }
    }

    private fun toWorkout(summary: CorosSportSummaryBlock.Summary): HealthRecord.Workout = HealthRecord.Workout(
        start = summary.start,
        end = summary.end,
        sport = CorosSportType.canonicalName(summary.sportType),
        distanceMeters = summary.distanceMeters.takeIf { it > 0.0 },
        activeKcal = summary.activeKcal.takeIf { it > 0 },
        avgHeartRate = summary.avgHeartRate,
        maxHeartRate = summary.maxHeartRate,
    )

    private fun toWorkoutLap(workoutStart: Instant, index: Int, lap: CorosSportLapBlock.Lap): HealthRecord.WorkoutLap = HealthRecord.WorkoutLap(
        workoutStart = workoutStart,
        index = index,
        start = lap.start,
        end = lap.end,
        distanceMeters = lap.distanceMeters.takeIf { it > 0.0 },
        calories = lap.calories.takeIf { it > 0 },
        avgHeartRate = lap.avgHeartRate,
        maxHeartRate = lap.maxHeartRate,
        avgCadence = lap.avgCadence,
        maxCadence = lap.maxCadence,
        ascentMeters = lap.ascentMeters,
        descentMeters = lap.descentMeters,
    )

    private fun toGpsSample(workoutStart: Instant, gps: CorosSportGpsBlocks.GpsSample): HealthRecord.WorkoutSample = HealthRecord.WorkoutSample(
        workoutStart = workoutStart,
        time = gps.time ?: workoutStart,
        latitude = gps.latitude,
        longitude = gps.longitude,
        altitudeMeters = gps.altitudeMeters,
        speedMps = gps.speedMps,
    )

    private fun concat(chunks: List<ByteArray>): ByteArray {
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        return out
    }
}
