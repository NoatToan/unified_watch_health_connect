package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16

/**
 * Splits the inner TLV stream of a sport block-191 (`SPORT_INFO_PB`) payload into its records, per
 * `rea-output/coros/spec/C_daily_native.md` §6 [V]. The *outer* sport-file block framing
 * (`[item_type u8][data_length u32][data_crc16 u16][data]`, spec B §2.1) is a separate, unrelated layer
 * and is not this file's concern: this only unpacks the payload of an outer block whose
 * `item_type == 191`.
 *
 * ```
 * repeat until payload exhausted:
 *   u8   record_type     // CRSLEnumDefine.CRSSportInfoType
 *   u32  payload_len     // LE
 *   u16  crc16           // CRC-16/CCITT-FALSE over payload
 *   u8   payload[payload_len]
 * ```
 *
 * Per spec C §6: a length/truncation error stops the whole scan; a CRC mismatch skips only that one
 * record (scanning continues at `7 + payload_len`); a zero `payload_len` record is dropped (no output)
 * but scanning also continues.
 *
 * This only splits the stream into `(record_type, payload)` pairs; it does not decode `record_type`'s
 * own protobuf payload (`SportSummaryPb` / `SportLapPb` / pace-strategy bytes) — that needs a protobuf
 * runtime, out of scope for this task.
 */
internal object CorosSportInfoPbSplitter {

    data class Record(val recordType: Int, val payload: ByteArray)
    data class SplitResult(val records: List<Record>, val warnings: List<String>)

    private const val HEADER_SIZE = 7

    fun split(blockPayload: ByteArray): SplitResult {
        val records = mutableListOf<Record>()
        val warnings = mutableListOf<String>()
        var cursor = 0
        while (cursor < blockPayload.size) {
            if (cursor + HEADER_SIZE > blockPayload.size) {
                warnings += "Truncated SPORT_INFO_PB header at offset $cursor; stopping"
                break
            }
            val recordType = blockPayload[cursor].toInt() and 0xFF
            val length = readU32le(blockPayload, cursor + 1)
            val storedCrc = (blockPayload[cursor + 5].toInt() and 0xFF) or ((blockPayload[cursor + 6].toInt() and 0xFF) shl 8)
            val payloadEnd = cursor.toLong() + HEADER_SIZE + length
            if (length == 0L) {
                warnings += "Zero-length SPORT_INFO_PB record (type=$recordType) at offset $cursor; dropped"
                cursor += HEADER_SIZE
                continue
            }
            if (payloadEnd > blockPayload.size) {
                warnings += "SPORT_INFO_PB length error (type=$recordType, declared len=$length) at offset $cursor; stopping"
                break
            }
            val payload = blockPayload.copyOfRange(cursor + HEADER_SIZE, payloadEnd.toInt())
            val computedCrc = CorosDailyCrc16.compute(payload)
            if (computedCrc == storedCrc) {
                records += Record(recordType, payload)
            } else {
                warnings += "SPORT_INFO_PB CRC error (type=$recordType) at offset $cursor; record skipped"
            }
            cursor = payloadEnd.toInt()
        }
        return SplitResult(records, warnings)
    }

    private fun readU32le(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 4) value = value or ((data[offset + i].toLong() and 0xFF) shl (i * 8))
        return value
    }
}
