package com.unified.health.core.demo.virtual.coros

import java.io.ByteArrayOutputStream
import java.time.Instant

/**
 * Builds one synthetic but protocol-correct sport file (sync data index 88, `SynFileType.SPORT`):
 * a bare concatenation of `W4DataBlock`s — `[item_type u8][data_length i32 LE][data_crc16 u16 LE][data]`,
 * no file header/count/terminator (`rea-output/coros/spec/D_sport_blocks.md` §1) — covering every
 * block type `driver/coros`'s `CorosSportFileDecoder` maps: 128 (summary), 129 (laps x2), GPS 100/
 * 101/102/103/106 and 126 (HR frequency), per the task brief. No block 191 (`SPORT_INFO_PB`): out of
 * this file's scope (the decoder only falls back to it when no 128/129 block is present).
 */
internal object CorosSportFileBuilder {

    private const val TYPE_SUMMARY = 128
    private const val TYPE_LAP = 129
    private const val TYPE_HR_FREQUENCY = 126
    private const val TYPE_GPS_TIME = 100
    private const val TYPE_GPS_LATITUDE = 101
    private const val TYPE_GPS_LONGITUDE = 102
    private const val TYPE_GPS_ALTITUDE = 103
    private const val TYPE_GPS_SPEED = 106

    private const val SPORT_TYPE_OUTDOOR_RUN = 100

    private const val SUMMARY_BLOCK_SIZE = 132
    private const val LAP_BLOCK_SIZE = 110

    private const val LAT_LON_SCALE = 1e7
    private const val ALTITUDE_SPEED_SCALE = 1e4

    /** Starting point for the synthetic route (an arbitrary, plausible outdoor location). */
    private const val START_LATITUDE = 21.028511
    private const val START_LONGITUDE = 105.804817

    fun build(start: Instant): ByteArray {
        val durationSeconds = 32 * 60L
        val end = start.plusSeconds(durationSeconds)
        val lapDuration = durationSeconds / 2

        val out = ByteArrayOutputStream()
        writeBlock(out, TYPE_SUMMARY, summaryBlock(start, end, distanceMeters = 5_200.0, activeKcal = 410, avgHr = 142, maxHr = 165))
        writeBlock(
            out, TYPE_LAP,
            lapBlock(
                end = start.plusSeconds(lapDuration), durationSeconds = lapDuration, distanceMeters = 2_600.0,
                calories = 205, avgHr = 138, maxHr = 155, elevGainM = 35, elevLossM = 10, avgCadence = 168, maxCadence = 182,
            ),
        )
        writeBlock(
            out, TYPE_LAP,
            lapBlock(
                end = end, durationSeconds = lapDuration, distanceMeters = 2_600.0,
                calories = 205, avgHr = 146, maxHr = 165, elevGainM = 15, elevLossM = 40, avgCadence = 170, maxCadence = 180,
            ),
        )

        val gpsPointCount = 8
        val step = durationSeconds / (gpsPointCount - 1)
        val times = IntArray(gpsPointCount) { (start.epochSecond + it * step).toInt() }
        val latitudes = IntArray(gpsPointCount) { ((START_LATITUDE + it * 0.0007) * LAT_LON_SCALE).toInt() }
        val longitudes = IntArray(gpsPointCount) { ((START_LONGITUDE + it * 0.0006) * LAT_LON_SCALE).toInt() }
        val altitudes = IntArray(gpsPointCount) { ((12 + (it % 3) * 3) * ALTITUDE_SPEED_SCALE).toInt() }
        val speeds = IntArray(gpsPointCount) { ((2.6 + 0.05 * (it % 4)) * ALTITUDE_SPEED_SCALE).toInt() }
        writeBlock(out, TYPE_GPS_TIME, i32ArrayBytes(times))
        writeBlock(out, TYPE_GPS_LATITUDE, i32ArrayBytes(latitudes))
        writeBlock(out, TYPE_GPS_LONGITUDE, i32ArrayBytes(longitudes))
        writeBlock(out, TYPE_GPS_ALTITUDE, i32ArrayBytes(altitudes))
        writeBlock(out, TYPE_GPS_SPEED, i32ArrayBytes(speeds))

        writeBlock(out, TYPE_HR_FREQUENCY, hrFrequencyBlock(start, durationSeconds))

        return out.toByteArray()
    }

    /** `[item_type u8][data_length i32 LE][data_crc16 u16 LE][data]` (CRC-16/CCITT-FALSE over `data` only). */
    private fun writeBlock(out: ByteArrayOutputStream, type: Int, payload: ByteArray) {
        out.write(type)
        val length = ByteArray(4)
        length.putU32LE(0, payload.size.toLong())
        out.write(length)
        val crc = CorosWireCrc.crc16(payload)
        out.write(crc and 0xFF)
        out.write((crc ushr 8) and 0xFF)
        out.write(payload)
    }

    /** Block 128 `COROS_SUMMARY_INFO`: only the absolute offsets `CorosSportSummaryBlock` reads. */
    private fun summaryBlock(start: Instant, end: Instant, distanceMeters: Double, activeKcal: Int, avgHr: Int, maxHr: Int): ByteArray {
        val block = ByteArray(SUMMARY_BLOCK_SIZE)
        block.putU64LE(39, start.toEpochMilli() / 10)
        block.putU64LE(48, end.toEpochMilli() / 10)
        block.putU32LE(66, (distanceMeters * 100).toLong())
        block.putU32LE(70, (end.epochSecond - start.epochSecond) * 100)
        block.putU32LE(74, activeKcal * 1_000L)
        block[78] = avgHr.toByte()
        block[79] = maxHr.toByte()
        block.putU16LE(130, SPORT_TYPE_OUTDOOR_RUN)
        return block
    }

    /** Block 129 `COROS_LAP_INFO`: base fields plus the run-kind cadence trailer (`CorosSportLapBlock`, `kind == KIND_RUN`). */
    private fun lapBlock(
        end: Instant,
        durationSeconds: Long,
        distanceMeters: Double,
        calories: Int,
        avgHr: Int,
        maxHr: Int,
        elevGainM: Int,
        elevLossM: Int,
        avgCadence: Int,
        maxCadence: Int,
    ): ByteArray {
        val block = ByteArray(LAP_BLOCK_SIZE)
        block.putU32LE(14, durationSeconds * 100)
        block.putU32LE(18, 0) // pause duration
        block.putU32LE(22, (distanceMeters * 100).toLong())
        block.putU32LE(26, calories.toLong())
        block[30] = avgHr.toByte()
        block[31] = maxHr.toByte()
        block.putU64LE(37, end.toEpochMilli() / 10)
        block.putU32LE(58, elevGainM.toLong())
        block.putU32LE(62, elevLossM.toLong())
        block[92 + 6] = avgCadence.toByte()
        block[92 + 7] = maxCadence.toByte()
        return block
    }

    private fun i32ArrayBytes(values: IntArray): ByteArray {
        val out = ByteArray(values.size * 4)
        values.forEachIndexed { index, value -> out.putU32LE(index * 4, value.toLong() and 0xFFFFFFFFL) }
        return out
    }

    /**
     * Block 126 HR frequency: one section — `[0xFF x4][startTime u32 LE][baseValue u64 LE][T u8][V u8]`
     * (18 bytes total, `T=V=8`) — then one `(timeDelta u8, valueDelta s8)` pair per sample (1
     * sample/minute across the whole workout), a plausible warm-up/steady-state/cool-down HR curve.
     */
    private fun hrFrequencyBlock(start: Instant, durationSeconds: Long): ByteArray {
        val sampleCount = (durationSeconds / 60).toInt()
        val baseHr = 128
        val out = ByteArrayOutputStream(18 + sampleCount * 2)
        out.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        val header = ByteArray(14) // startTime(4) + baseValue(8) + T(1) + V(1); MAGIC(4) + this(14) = SECTION_HEADER_SIZE(18).
        header.putU32LE(0, start.epochSecond)
        header.putU64LE(4, baseHr.toLong())
        header[12] = 8 // T: 8 bits of (unsigned) time delta per sample.
        header[13] = 8 // V: 8 bits of (signed) value delta per sample.
        out.write(header)

        var hr = baseHr
        repeat(sampleCount) { index ->
            val target = when {
                index < sampleCount / 4 -> 152 // warm-up
                index < sampleCount * 3 / 4 -> 160 // steady state
                else -> 136 // cool-down
            }
            val step = (target - hr).coerceIn(-5, 5)
            val jitter = listOf(-1, 0, 1).random()
            val next = (hr + step + jitter).coerceIn(110, 168)
            val delta = (next - hr).coerceIn(-127, 127)
            out.write(60) // timeDelta: 60 seconds/sample, well inside the declared 8 bits.
            out.write(delta and 0xFF)
            hr += delta
        }
        return out.toByteArray()
    }
}
