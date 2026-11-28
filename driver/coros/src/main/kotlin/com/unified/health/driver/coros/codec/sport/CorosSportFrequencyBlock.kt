package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.ByteReader

/**
 * Frequency blocks 126 (heart rate)/127 (confidence)/123/109 — delta-packed time series
 * (`D_sport_blocks.md` §6 [V] native `parse_cadence_diff_info`). The device's wire format is **not**
 * the app's own `pack()` upload format (`ItemFrequencyPackage`'s `[start][len][8][interval][u64...]`,
 * B spec §2.1) — this decodes the *device* format only.
 *
 * Only a sample's raw `(timeSeconds, value)` pair is produced here; per-type meaning (126 bpm, 127
 * confidence, 123 "trust level", 109 steps/min) and whether the section's start time is Unix time or
 * sport-relative are the caller's concern — both are `[I]`, spec D §6/§9 open questions 2-3.
 */
internal object CorosSportFrequencyBlock {

    data class Sample(val timeSeconds: Long, val value: Long)

    private const val SECTION_HEADER_SIZE = 18
    private const val MAGIC_BYTE = 0xFF
    private const val MAX_TIME_DELTA_BITS = 8
    private const val MAX_VALUE_DELTA_BITS = 18

    /**
     * Decodes every sample across every section in [payload]. A would-be sample position whose
     * first byte is `0xFF` but whose next two bytes are not *also* `0xFF` is not a real section
     * header; the scanner records a warning and resynchronises one byte at a time ("the decoder logs
     * and skips one byte", §6) instead of throwing.
     */
    fun decode(payload: ByteArray): Pair<List<Sample>, List<String>> {
        val samples = mutableListOf<Sample>()
        val warnings = mutableListOf<String>()
        var cursor = 0
        while (cursor < payload.size) {
            if (!isSectionStart(payload, cursor)) {
                warnings += "Expected a frequency-block section header at offset $cursor; skipping 1 byte"
                cursor += 1
                continue
            }
            if (cursor + SECTION_HEADER_SIZE > payload.size) {
                warnings += "Truncated frequency-block section header at offset $cursor; stopping"
                break
            }
            val header = parseSectionHeader(payload, cursor)
            cursor += SECTION_HEADER_SIZE
            if (header.timeDeltaBits !in 1..MAX_TIME_DELTA_BITS || header.valueDeltaBits !in 1..MAX_VALUE_DELTA_BITS) {
                warnings += "Implausible T=${header.timeDeltaBits}/V=${header.valueDeltaBits} at offset ${cursor - SECTION_HEADER_SIZE}; stopping"
                break
            }
            // Ceiling, not the spec's literal "(T+V)/8": T+V is a multiple of 8 in the one worked
            // vector (§9.4) so both formulas agree there, but a truncating division would silently
            // under-read a non-byte-aligned T/V — unverified either way (TODO(coros-protocol)).
            val sampleBytes = (header.timeDeltaBits + header.valueDeltaBits + 7) / 8
            var time = header.startTimeSeconds
            var value = header.baseValue
            while (cursor < payload.size && !isSectionStart(payload, cursor)) {
                if (cursor + sampleBytes > payload.size) {
                    warnings += "Truncated frequency-block sample at offset $cursor; stopping"
                    cursor = payload.size
                    break
                }
                val bits = BitReader(payload, cursor, sampleBytes)
                time += bits.readBits(header.timeDeltaBits)
                value += signExtend(bits.readBits(header.valueDeltaBits), header.valueDeltaBits)
                samples += Sample(time, value)
                cursor += sampleBytes
            }
        }
        return samples to warnings
    }

    /** `(u32 LE at offset) and 0x00FFFFFF == 0x00FFFFFF`, i.e. the first 3 bytes (in memory order) are `0xFF` (§6). */
    private fun isSectionStart(payload: ByteArray, offset: Int): Boolean =
        offset + 3 <= payload.size &&
            (payload[offset].toInt() and 0xFF) == MAGIC_BYTE &&
            (payload[offset + 1].toInt() and 0xFF) == MAGIC_BYTE &&
            (payload[offset + 2].toInt() and 0xFF) == MAGIC_BYTE

    private fun signExtend(raw: Long, bits: Int): Long {
        val signBit = 1L shl (bits - 1)
        return if (raw and signBit != 0L) raw - (1L shl bits) else raw
    }

    private class SectionHeader(val startTimeSeconds: Long, val baseValue: Long, val timeDeltaBits: Int, val valueDeltaBits: Int)

    private fun parseSectionHeader(payload: ByteArray, offset: Int): SectionHeader {
        val reader = ByteReader(payload, offset + MAGIC_SIZE, offset + SECTION_HEADER_SIZE)
        val startTime = reader.u32le()
        val baseValue = reader.u64le() // Full 64-bit two's complement pattern; Kotlin's Long already reads it as signed.
        val t = reader.u8()
        val v = reader.u8()
        return SectionHeader(startTime, baseValue, t, v)
    }

    private const val MAGIC_SIZE = 4

    /** Reads bits MSB-first across [length] bytes starting at [offset], per §6's "big-endian bit order". */
    private class BitReader(payload: ByteArray, offset: Int, length: Int) {
        private val bytes = payload.copyOfRange(offset, offset + length)
        private var bitPos = 0

        fun readBits(count: Int): Long {
            var result = 0L
            repeat(count) {
                val byteIndex = bitPos / 8
                val bitInByte = 7 - (bitPos % 8)
                val bit = (bytes[byteIndex].toInt() ushr bitInByte) and 1
                result = (result shl 1) or bit.toLong()
                bitPos++
            }
            return result
        }
    }
}
