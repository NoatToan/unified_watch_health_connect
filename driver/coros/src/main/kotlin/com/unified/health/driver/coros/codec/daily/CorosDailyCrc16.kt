package com.unified.health.driver.coros.codec.daily

/**
 * CRC-16/CCITT-FALSE (polynomial `0x1021`), the only CRC variant used by the COROS daily-record
 * container: the v2 block-header sub-header CRC (§1.2.3) and the whole-blob checksum (§1.3) both use
 * it, only the seed differs ([CCITT_FALSE_INIT] for the former, [WHOLE_BLOB_INIT] for the latter)
 * [V] `rea-output/coros/spec/C_daily_native.md` §1.2.3, §1.3, §7 (`yfl_crc16_compute`). Check value
 * `crc16("123456789") == 0x29B1` with [CCITT_FALSE_INIT], per spec C §7's own citation.
 *
 * The same polynomial and seed also frame the sport block-191 `SPORT_INFO_PB` inner TLV stream
 * (spec C §6), so `codec/sport` reuses this object instead of re-deriving the table.
 */
internal object CorosDailyCrc16 {
    /** Seed for the v2 block-header sub-header CRC (spec C §1.2.3) and the block-191 TLV CRC (§6). */
    const val CCITT_FALSE_INIT = 0xFFFF

    /** Seed for the whole-blob checksum the native parser reports alongside its parsed result (§1.3). */
    const val WHOLE_BLOB_INIT = 0x0000

    private const val POLYNOMIAL = 0x1021
    private const val TOP_BIT = 0x8000
    private const val MASK_16 = 0xFFFF

    /** Computes the CRC over `bytes[offset, offset + length)`, seeded with [init]. */
    fun compute(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, init: Int = CCITT_FALSE_INIT): Int {
        var crc = init and MASK_16
        for (i in offset until offset + length) {
            crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and TOP_BIT != 0) ((crc shl 1) xor POLYNOMIAL) and MASK_16 else (crc shl 1) and MASK_16
            }
        }
        return crc
    }
}
