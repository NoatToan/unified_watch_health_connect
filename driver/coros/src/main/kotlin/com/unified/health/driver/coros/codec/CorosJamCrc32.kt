package com.unified.health.driver.coros.codec

/**
 * JAMCRC: reflected IEEE CRC-32 (poly `0x04C11DB7`, reflected `0xEDB88320`), init `0xFFFFFFFF`,
 * refin/refout, and — unlike the common "CRC-32" used by zip/ethernet — **no final XOR**
 * (`B_sync_dataformats.md` §1.6 [V] `D7:je.b:14-21`: "CRC32 is the reflected IEEE table with init
 * `0xFFFFFFFF` and no final XOR (JAMCRC)"). Used to validate a sync block's `block_crc32` when that
 * field is non-zero; falls back to [com.unified.health.driver.coros.codec.daily.CorosDailyCrc16]
 * (CRC16-CCITT-FALSE) when it is 0 (§1.6).
 *
 * Check value `compute("123456789".toByteArray()) == 0x340BC6D9` (the standard JAMCRC check value,
 * asserted by this class's test) — equivalently `0xFFFFFFFF xor` the common CRC-32 check value
 * `0xCBF43926`, since JAMCRC is the same algorithm as CRC-32 minus its final complement.
 */
internal object CorosJamCrc32 {
    // Reflected form of 0x04C11DB7.
    private const val POLY_REFLECTED = -0x12477ce0 // 0xEDB88320 as a signed Int.
    private const val INIT = -1 // 0xFFFFFFFF as a signed Int.

    private val TABLE: IntArray = IntArray(256) { i ->
        var c = i
        repeat(8) {
            c = if (c and 1 != 0) (c ushr 1) xor POLY_REFLECTED else c ushr 1
        }
        c
    }

    fun compute(data: ByteArray): Long {
        var crc = INIT
        for (b in data) {
            crc = TABLE[(crc xor b.toInt()) and 0xFF] xor (crc ushr 8)
        }
        return crc.toLong() and 0xFFFFFFFFL
    }
}
