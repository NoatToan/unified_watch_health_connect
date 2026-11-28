package com.unified.health.driver.coros.codec.daily

/**
 * Extracts [bitWidth] bits (<= 32) starting at [bitOffset] from `this`, treating the byte array as
 * one contiguous little-endian, LSB-first bitstream: bit 0 is byte 0's bit 0, bit 8 is byte 1's bit 0,
 * and so on. This is how the daily blob packs `fitness_exercise` (tag 2, spec C §2.3) and `ppg_hrv`
 * (tag 8/1, §2.7): both describe their fields as a handful of overlapping native 64-bit windows (e.g.
 * `hr_30s = (A >> 55) | ((B & 0x1FF) << 9)`), but the net effect — hand-verified bit-for-bit against
 * every field of spec C §7.2's `fitness_exercise` vector and §7.3's `ppg_hrv` vector — is always one
 * contiguous run of bits, which is what this function extracts directly instead of replicating the
 * overlapping-window arithmetic field by field.
 *
 * Reading past the end of the array yields zero bits rather than throwing: callers already pad/trim
 * every tag payload to its documented size before extracting fields (see [CorosDailyTagPayloads]), so
 * this is a second, cheap safety net consistent with "never throw on malformed input", not the primary
 * bounds check.
 */
internal fun ByteArray.bitsLE(bitOffset: Int, bitWidth: Int): Long {
    require(bitWidth in 0..32) { "bitWidth must be 0..32, was $bitWidth" }
    var value = 0L
    for (i in 0 until bitWidth) {
        val bitIndex = bitOffset + i
        val byteIndex = bitIndex ushr 3
        if (byteIndex < 0 || byteIndex >= size) continue
        val bit = (this[byteIndex].toInt() ushr (bitIndex and 7)) and 1
        value = value or (bit.toLong() shl i)
    }
    return value
}
