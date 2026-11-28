package com.unified.health.driver.coros.codec

/**
 * `bond_id` derivation for CONNECT_BOND (A2 §1, `je.b.a(-1, 8, userId u64 LE)`). The hash is
 * CRC-32/MPEG-2 (width 32, poly `0x04C11DB7`, init `0xFFFFFFFF`, refin=false, refout=false,
 * xorout=0) computed over the 8 raw bytes fed in — this driver has no COROS cloud account, so those
 * 8 bytes are a per-device random id persisted by [com.unified.health.driver.coros.CorosSession]
 * (D-113 follow-up), not a real account id; the hash algorithm itself is unaffected by what the 8
 * bytes mean.
 *
 * Only the default (non-legacy) wire layout is implemented: `bond_id[0..3] = crc as u32 LE`. A2 §1
 * also documents a legacy 16-byte big-endian encoding used only for original COROS PACE watches on
 * firmware older than "V 1.35" (`YfBtParamConfig.getBondId(true)`); this driver has no way to know a
 * device's firmware before bind, and the legacy branch only matters for one, very old watch model.
 * TODO(coros-protocol): implement the legacy 16-byte BE encoding if an original COROS PACE on old
 * firmware turns out to need it on a real device.
 */
internal object CorosBondId {

    /** `userId` must be exactly 8 bytes (u64, any byte order the caller chose — only the hash cares). */
    fun bondId(userIdBytes: ByteArray): ByteArray {
        require(userIdBytes.size == 8) { "userId must be 8 bytes, was ${userIdBytes.size}" }
        val crc = crc32Mpeg2(userIdBytes)
        return byteArrayOf(
            (crc and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 24) and 0xFF).toByte(),
        )
    }

    /**
     * CRC-32/MPEG-2: width 32, poly `0x04C11DB7`, init `0xFFFFFFFF`, refin=false, refout=false,
     * xorout=0 (A2 §1, verified against the standard check value `CRC("123456789") = 0x0376E6E7`,
     * also asserted by this class's test).
     */
    fun crc32Mpeg2(data: ByteArray): Int {
        var crc = INIT
        for (b in data) {
            crc = TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF] xor (crc shl 8)
        }
        return crc
    }

    private const val POLY = 0x04C11DB7
    private const val INIT = -1 // 0xFFFFFFFF as a signed Int.

    private val TABLE: IntArray = IntArray(256) { i ->
        var c = i shl 24
        repeat(8) {
            c = if (c and Int.MIN_VALUE != 0) (c shl 1) xor POLY else c shl 1
        }
        c
    }
}
