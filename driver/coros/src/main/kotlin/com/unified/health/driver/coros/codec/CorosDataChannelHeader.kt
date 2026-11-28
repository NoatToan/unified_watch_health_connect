package com.unified.health.driver.coros.codec

/**
 * Bulk data-channel (`z`/`A`) per-fragment header shape, negotiated by the `supportIndex` field of
 * the cmd 124 reply (A2 §3.3, A §6.1). Every fragment on the data-write/notify characteristics
 * carries 0-3 header bytes before the payload bytes; this driver (TT) only requires the two data
 * channel characteristics to exist and subscribes to the notify side — the sync engine that reads
 * these headers is TS's job. Exposed here, pre-parsed, so TS does not have to re-derive the table.
 *
 * `Q` (packets-per-block, TX) and `R` (RX packet-counter modulus) come from the cmd 124 reply and
 * are **not** modelled here (TS owns the sync state machine that tracks them).
 */
internal enum class CorosDataChannelHeader(val byteCount: Int) {
    /** `supportIndex` bit0/bit1 both clear: no header bytes. */
    NONE(0),

    /** bit0 only (`supportPkgIndex`): one byte, `[pkgIndex % Q]`. */
    PACKET_INDEX(1),

    /** bit1 only (`supportCmdAndFileIndex`): two bytes, `[cmd/file index][dataIndex % 255]`. */
    CMD_FILE_INDEX(2),

    /** both bits set: three bytes, `[cmd/file index][pkgIndex % Q][dataIndex % 255]`. */
    CMD_FILE_PACKET(3),
    ;

    companion object {
        private const val SUPPORT_PKG_INDEX_BIT = 0x01
        private const val SUPPORT_CMD_AND_FILE_INDEX_BIT = 0x02

        /** @param supportIndex the cmd 124 reply's `supportIndex` byte. */
        fun from(supportIndex: Int): CorosDataChannelHeader {
            val pkgIndex = supportIndex and SUPPORT_PKG_INDEX_BIT != 0
            val cmdAndFileIndex = supportIndex and SUPPORT_CMD_AND_FILE_INDEX_BIT != 0
            return when {
                pkgIndex && cmdAndFileIndex -> CMD_FILE_PACKET
                cmdAndFileIndex -> CMD_FILE_INDEX
                pkgIndex -> PACKET_INDEX
                else -> NONE
            }
        }
    }

    /** Drops this header's leading bytes from one data-channel fragment, keeping the payload. */
    fun stripFrom(fragment: ByteArray): ByteArray =
        if (byteCount == 0) fragment else fragment.copyOfRange(minOf(byteCount, fragment.size), fragment.size)
}
