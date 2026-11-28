package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16

/**
 * Splits a whole sport file (sync data index 0) into its `W4DataBlock` blocks: a bare concatenation
 * of `[item_type u8][data_length i32][data_crc16 u16][data]` blocks, no file header, count or
 * terminator (`D_sport_blocks.md` §1 [V] `J:W4DataBlock.java:19-35`, `J:W4SportDataPackage.java:538-565`).
 *
 * CRC is CRC-16/CCITT-FALSE over the payload only (poly `0x1021`, init `0xFFFF`); a bad CRC drops
 * that one block but the scan still advances by `7 + data_length` so the rest of the file stays
 * aligned, and a declared length that would run past the end of the file stops the scan (§1
 * "Bad CRC"/"End"). This mirrors [com.unified.health.driver.coros.codec.sport.CorosSportInfoPbSplitter]'s
 * framing almost exactly (the same 7-byte header shape, the same CRC, nearly the same error
 * semantics) but is kept as a separate implementation: that splitter is scoped to block 191's *inner*
 * TLV stream specifically (its own KDoc, landed and already tested by the daily-decoder task), while
 * this one is the *outer* file-level stream — `item_type` ranges over the whole sport block-type
 * catalogue (128/129/135/100-106/166/126/127/191/...), not just `SPORT_INFO_PB`'s own record types.
 *
 * TODO(coros-protocol): a CRC error in the very first block of a type-118 multi-sport file is
 * documented as *fatal* for that file (§1 "A CRC error in the first block of a 118 file is fatal"),
 * unlike every other position; this scanner always treats a bad CRC as "skip this one block, keep
 * going" (no special case for "first block of an 118 file"), since knowing whether we are inside a
 * 118 container is a decision for [com.unified.health.driver.coros.codec.sport.CorosSportFileDecoder],
 * not this generic scanner. Revisit if a real 118 file's first block is ever seen corrupted.
 */
internal object CorosW4BlockStream {

    data class Block(val type: Int, val payload: ByteArray)
    data class ScanResult(val blocks: List<Block>, val warnings: List<String>)

    private const val HEADER_SIZE = 7

    fun scan(bytes: ByteArray): ScanResult {
        val blocks = mutableListOf<Block>()
        val warnings = mutableListOf<String>()
        var cursor = 0
        while (cursor < bytes.size) {
            if (cursor + HEADER_SIZE > bytes.size) {
                warnings += "Truncated W4DataBlock header at offset $cursor; stopping"
                break
            }
            val type = bytes[cursor].toInt() and 0xFF
            val length = readU32le(bytes, cursor + 1)
            val storedCrc = (bytes[cursor + 5].toInt() and 0xFF) or ((bytes[cursor + 6].toInt() and 0xFF) shl 8)
            val payloadEnd = cursor.toLong() + HEADER_SIZE + length
            if (length < 0 || payloadEnd > bytes.size) {
                warnings += "W4DataBlock length error (type=$type, declared len=$length) at offset $cursor; stopping"
                break
            }
            val payload = bytes.copyOfRange(cursor + HEADER_SIZE, payloadEnd.toInt())
            val computedCrc = CorosDailyCrc16.compute(payload)
            if (computedCrc == storedCrc) {
                blocks += Block(type, payload)
            } else {
                warnings += "W4DataBlock CRC error (type=$type) at offset $cursor; block skipped"
            }
            cursor = payloadEnd.toInt()
        }
        return ScanResult(blocks, warnings)
    }

    private fun readU32le(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) value = value or ((data[offset + i].toLong() and 0xFF) shl (i * 8))
        return value
    }
}
