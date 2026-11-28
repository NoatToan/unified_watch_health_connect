package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.ByteReader
import java.time.Instant

/**
 * GPS arrays 100-106/166 (`D_sport_blocks.md` §5 [V] `ItemGpsPackage.java:45-66`, `W4GpsArray.java:63-113`):
 * each is its own block, every element a 4-byte LE integer, zipped by array *index* — never block
 * order — using the longitude array's length as the point count; a missing array yields a default of
 * 0 for that element's raw value (same as the vendor's own primitive-array default), per the spec.
 *
 * Block 105 (vertical accuracy) and 166 (distance from start) are intentionally not zipped here:
 * 105 is "not decoded by the app" per the spec, and
 * [com.unified.health.core.model.HealthRecord.WorkoutSample] has no distance-from-start field for
 * 166 to populate.
 */
internal object CorosSportGpsBlocks {

    data class GpsSample(
        val time: Instant?,
        val latitude: Double,
        val longitude: Double,
        val altitudeMeters: Double?,
        val speedMps: Double?,
    )

    const val TYPE_TIME = 100
    const val TYPE_LATITUDE = 101
    const val TYPE_LONGITUDE = 102
    const val TYPE_ALTITUDE = 103
    const val TYPE_HORIZONTAL_ACCURACY = 104
    const val TYPE_SPEED = 106
    const val TYPE_DISTANCE_FROM_START = 166

    /** Every GPS block type this driver scans for while walking a sport file's [CorosW4BlockStream]. */
    val BLOCK_TYPES: Set<Int> = setOf(TYPE_TIME, TYPE_LATITUDE, TYPE_LONGITUDE, TYPE_ALTITUDE, TYPE_HORIZONTAL_ACCURACY, TYPE_SPEED, TYPE_DISTANCE_FROM_START)

    /** @return one sample per longitude element, dropping any point [isValidLatLong] rejects; empty when [blocksByType] has no longitude block at all. */
    fun zip(blocksByType: Map<Int, ByteArray>): List<GpsSample> {
        val longitudes = i32Array(blocksByType[TYPE_LONGITUDE]) ?: return emptyList()
        val latitudes = i32Array(blocksByType[TYPE_LATITUDE])
        val times = i32Array(blocksByType[TYPE_TIME])
        val altitudes = i32Array(blocksByType[TYPE_ALTITUDE])
        val speeds = i32Array(blocksByType[TYPE_SPEED])

        return longitudes.indices.mapNotNull { i ->
            val lat = (latitudes?.getOrNull(i) ?: 0) / LAT_LON_SCALE
            val lon = longitudes[i] / LAT_LON_SCALE
            if (!isValidLatLong(lat, lon)) return@mapNotNull null
            GpsSample(
                time = times?.getOrNull(i)?.let { Instant.ofEpochSecond(it.toLong() and 0xFFFFFFFFL) },
                latitude = lat,
                longitude = lon,
                altitudeMeters = altitudes?.getOrNull(i)?.let { it / ALTITUDE_SPEED_SCALE },
                speedMps = speeds?.getOrNull(i)?.let { it / ALTITUDE_SPEED_SCALE },
            )
        }
    }

    /** `isValidLatLong` (§5 [V] `W4GpsPoint.java:20-22`): rejects `(0,0)` and anything outside +-90/+-180. */
    private fun isValidLatLong(lat: Double, lon: Double): Boolean =
        !(lat == 0.0 && lon == 0.0) && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun i32Array(block: ByteArray?): IntArray? {
        if (block == null) return null
        val count = block.size / BYTES_PER_ELEMENT
        return IntArray(count) { i -> ByteReader(block, i * BYTES_PER_ELEMENT, i * BYTES_PER_ELEMENT + BYTES_PER_ELEMENT).s32le() }
    }

    private const val BYTES_PER_ELEMENT = 4
    private const val LAT_LON_SCALE = 1e7
    private const val ALTITUDE_SPEED_SCALE = 1e4
}
