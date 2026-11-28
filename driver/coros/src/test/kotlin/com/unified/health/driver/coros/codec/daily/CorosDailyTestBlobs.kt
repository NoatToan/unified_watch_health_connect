package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.ble.protocol.buildBytes

/**
 * Builds synthetic daily-blob fragments for tests, running [CorosDailyRecordScanner]'s decode formulas
 * (hand-verified against every spec C §7 vector) in reverse. Test-only support code, not a test class
 * itself (no `@Test` methods).
 */
internal object CorosDailyTestBlobs {

    /** A valid v2 block header (16 bytes, spec C §1.2.3): `unitCount` is `B` for following v1 records. */
    fun blockHeader(unitCount: Int, blockId: Long = 0x12345678L): ByteArray {
        val word = encodeWord(tag = BLOCK_HEADER_TAG, a = 14)
        val sub = buildBytes {
            u8(0xA5)
            u8(0x5A)
            u8(0) // unused
            u8(0) // unused
            u8(unitCount)
            u32le(blockId)
            u8(0) // mi[0x0d], not read by this decoder
            u8(0) // mi[0x12], not read by this decoder
            u8(0) // unused
        }
        val crc = CorosDailyCrc16.compute(sub, length = 12)
        return buildBytes {
            u16le(word)
            bytes(sub)
            u16le(crc)
        }
    }

    /** A main-v1 record (2-byte header + [payload], spec C §1.2.2), assuming `B == unitCount`. */
    fun mainV1Record(tag: Int, payload: ByteArray, unitCount: Int = 1): ByteArray {
        require((payload.size + 2) % unitCount == 0) {
            "payload size ${payload.size} + 2 must be a multiple of unitCount=$unitCount"
        }
        val a = (payload.size + 2) / unitCount
        val word = encodeWord(tag, a)
        return buildBytes {
            u16le(word)
            bytes(payload)
        }
    }

    /** A compact-v1 record (1-byte header + [payload], spec C §1.2.1), assuming `B == unitCount`. */
    fun compactV1Record(tag: Int, payload: ByteArray, unitCount: Int = 1): ByteArray {
        require((payload.size + 1) % unitCount == 0) {
            "payload size ${payload.size} + 1 must be a multiple of unitCount=$unitCount"
        }
        val a = (payload.size + 1) / unitCount
        require(tag in 0..7) { "compact v1 tag must fit 3 bits, was $tag" }
        require(a in 0..15) { "compact v1 length unit must fit 4 bits, was $a" }
        val byte0 = (tag shl 1) or (a shl 4)
        return buildBytes {
            u8(byte0)
            bytes(payload)
        }
    }

    /** Finds the 16-bit little-endian word whose [CorosDailyRecordScanner] decode yields [tag]/[a] (bit0 always 1). */
    private fun encodeWord(tag: Int, a: Int): Int {
        for (w in 0..0xFFFF) {
            if (w and 1 != 1) continue
            val decodedTag = ((w ushr 5) and 0x18) or ((w ushr 1) and 0x07)
            val decodedA = ((w ushr 6) and 0x3F0) or ((w ushr 4) and 0x0F)
            if (decodedTag == tag && decodedA == a) return w
        }
        error("No 16-bit word encodes tag=$tag a=$a")
    }

    private const val BLOCK_HEADER_TAG = 0x1F
}
