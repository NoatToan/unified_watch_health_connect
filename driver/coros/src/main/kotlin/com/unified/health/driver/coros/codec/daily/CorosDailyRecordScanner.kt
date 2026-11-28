package com.unified.health.driver.coros.codec.daily

/**
 * Scans a raw COROS daily blob (sync data index 5, `YfBtResultDailyData.original`) into a flat list of
 * `(tag, payload)` records, per the magic-delimited container format in
 * `rea-output/coros/spec/C_daily_native.md` §1.2 [V].
 *
 * Three record shapes share one 16-bit little-endian discriminator word `W` at each cursor position:
 * - `bit0(W) == 0`: **compact v1** record (§1.2.1). Entirely inside byte 0: a 1-byte header, 3-bit tag
 *   `(b0>>1)&7`, 4-bit length unit count `A = (b0>>4)&0xF`.
 * - `bit0(W) == 1`, 5-bit type `((W>>5)&0x18)|((W>>1)&7) != 0x1F`: **main v1** record (§1.2.2), a 2-byte
 *   header, 5-bit tag, 10-bit `A = ((W>>6)&0x3F0)|((W>>4)&0xF)`.
 * - same word, type `== 0x1F`: **v2 block header** (§1.2.3), not a dispatched record: a 14-byte
 *   sub-header (`A5 5A` marker, the `unit_count` multiplier `B` used by every following v1 record, a
 *   `block_id`, and a CRC16-CCITT-FALSE over its first 12 bytes).
 *
 * Both v1 forms compute `payload_len = A*B - header_len`. `B` starts at 0 (no block header seen yet),
 * which makes `payload_len` negative until the first v2 block header sets it — so, without any extra
 * state machine, only a v2 block header can ever be the first accepted record, matching the spec's own
 * "`mi.valid` is sticky" description [V]. Every quantity here is hand-verified against spec C §7.1-7.3's
 * test vectors (block header + `fitness_time` + `fitness_hrm` + `rhm` chained in one 61-byte blob, the
 * bit-packed `fitness_exercise` record, and the bit-packed `ppg_hrv` record) — see
 * [CorosDailyRecordScannerTest] and [CorosDailyDecoderTest].
 *
 * **Not implemented, by design:**
 * - *Legacy v0 4-byte block headers* (§1.2.4, old firmware only — spec C itself says "modern watches
 *   use §1.2.3"). Asked to resolve a self-contradiction in the spec text (`bit0 = 0` cannot coexist
 *   with "low nibble of byte0 = 0xF", since bit0 is part of the low nibble), DeepSeek re-checked
 *   `find_magic_index`/`fetch_magic_info` on 2026-11-28 and confirmed: the real discriminator is
 *   `byte0 & 0x0F == 0x0F` plus a 4-byte byte-sum checksum (bit0 is never examined for it), checked
 *   **only** before the very first header of either kind is found, and accepting it switches the *rest
 *   of the blob* to a different, old-style per-record encoding (tag = low nibble, length unit = high
 *   nibble) that this decoder does not implement. A blob that never contains a v2 header therefore
 *   decodes to zero records plus one coalesced warning (the byte-by-byte resync below never finds
 *   anything to dispatch) rather than silently mis-parsing it as if it were legacy v1/v2. The same
 *   answer flagged that the state-2 (modern) advance arithmetic recovered straight from the disassembly
 *   (`header_len + A*B`) looks one `header_len` longer than `payload_len = A*B - header_len`
 *   (§1.2.1/§1.2.2) and this file assume — but that longer stride does **not** reproduce spec C §7.1's
 *   61-byte composite vector (it would overrun the blob before the third record), so this file follows
 *   the vectors; DeepSeek's own conclusion was "UNRESOLVED without a real blob". TODO(coros-protocol):
 *   settle both open points — full old-style dispatch and the exact stride formula — against a real
 *   capture or HCI snoop log before relying on a blob whose shape differs from the §7 vectors.
 * - `check_block_is_repeat` duplicate-block skipping (§1.2.3): confirmed by the same DeepSeek answer to
 *   be keyed purely on block-header state (`mi[0]==2 && tag==0x1F`), orthogonal to record decoding, and
 *   `HealthRecord`'s own contract already requires idempotent storage keyed on `(device, type, start)`
 *   for exactly this reason (a sync may deliver the same record twice) — so skipping it only risks a
 *   redundant record, never a wrong one, and storage is defined to tolerate that already.
 */
internal object CorosDailyRecordScanner {

    /** One dispatched record: [tag] from the discriminator word, [payload] exactly `payload_len` bytes. */
    data class RawRecord(val tag: Int, val payload: ByteArray)

    /**
     * @property blobCrc16 `CRC16/CCITT-FALSE(blob, init=0)`, the parse-level checksum the native parser
     *  reports alongside its result (§1.3). It is **not** embedded in the blob, so there is nothing
     *  here to validate it against; exposed for a future caller that independently knows the expected
     *  value (e.g. a checksum cached from a previous sync).
     */
    data class ScanResult(val records: List<RawRecord>, val warnings: List<String>, val blobCrc16: Int)

    private const val BLOCK_HEADER_TAG = 0x1F
    private const val BLOCK_SUBHEADER_LENGTH = 14
    private const val MARKER_BYTE_0 = 0xA5
    private const val MARKER_BYTE_1 = 0x5A

    fun scan(blob: ByteArray): ScanResult {
        val records = mutableListOf<RawRecord>()
        val warnings = mutableListOf<String>()
        var cursor = 0
        var unitCount = 0
        var skipStart = -1

        fun flushSkip(end: Int) {
            if (skipStart >= 0 && end > skipStart) {
                warnings += "Skipped ${end - skipStart} unrecognized byte(s) at [$skipStart, $end) while resynchronizing"
            }
            skipStart = -1
        }

        while (cursor < blob.size) {
            val decoded = decodeAt(blob, cursor, unitCount)
            if (decoded == null) {
                if (skipStart < 0) skipStart = cursor
                cursor += 1
                continue
            }
            flushSkip(cursor)
            val recordEnd = cursor + decoded.headerLength + decoded.payloadLength
            if (recordEnd > blob.size) {
                warnings += "Record tag=${decoded.tagOrHeaderMarker} at offset $cursor declares " +
                    "${decoded.headerLength + decoded.payloadLength} byte(s), exceeding the " +
                    "${blob.size - cursor} remaining; stopping scan"
                break
            }
            val payload = blob.copyOfRange(cursor + decoded.headerLength, recordEnd)
            when (decoded) {
                is Decoded.BlockHeader -> unitCount = decoded.unitCount
                is Decoded.Data -> records += RawRecord(decoded.tag, payload)
            }
            cursor = recordEnd
        }
        flushSkip(cursor)
        val blobCrc16 = CorosDailyCrc16.compute(blob, init = CorosDailyCrc16.WHOLE_BLOB_INIT)
        return ScanResult(records, warnings, blobCrc16)
    }

    private sealed interface Decoded {
        val tagOrHeaderMarker: Int
        val headerLength: Int
        val payloadLength: Int

        data class BlockHeader(val unitCount: Int, override val payloadLength: Int) : Decoded {
            override val tagOrHeaderMarker get() = BLOCK_HEADER_TAG
            override val headerLength get() = 2
        }

        data class Data(val tag: Int, override val headerLength: Int, override val payloadLength: Int) : Decoded {
            override val tagOrHeaderMarker get() = tag
        }
    }

    /** @return `null` when nothing at [cursor] parses as any of the three record shapes (caller resyncs +1 byte). */
    private fun decodeAt(blob: ByteArray, cursor: Int, unitCount: Int): Decoded? {
        val byte0 = blob[cursor].toInt() and 0xFF
        if (byte0 and 1 == 0) {
            // Compact v1 (§1.2.1): both fields live entirely inside byte0 (bits 1-3 and 4-7).
            val tag = (byte0 ushr 1) and 0x07
            val a = (byte0 ushr 4) and 0x0F
            val payloadLength = a * unitCount - 1
            return if (unitCount != 0 && payloadLength >= 0) Decoded.Data(tag, headerLength = 1, payloadLength) else null
        }
        if (cursor + 1 >= blob.size) return null // bit0=1 needs a full 2-byte word; none left.
        val word = byte0 or ((blob[cursor + 1].toInt() and 0xFF) shl 8)
        val tag = ((word ushr 5) and 0x18) or ((word ushr 1) and 0x07)
        val a = ((word ushr 6) and 0x3F0) or ((word ushr 4) and 0x0F)
        if (tag == BLOCK_HEADER_TAG) return decodeBlockHeader(blob, cursor, a)
        val payloadLength = a * unitCount - 2
        return if (unitCount != 0 && payloadLength >= 0) Decoded.Data(tag, headerLength = 2, payloadLength) else null
    }

    /**
     * Requires the full 14-byte sub-header to be physically present before validating marker/CRC
     * (rather than validating a zero-padded short tail, which the native `fetch_copy_size` convention
     * would allow): this only matters for a blob truncated in its last <16 bytes, a pathological case
     * the generic byte-resync below already handles safely (it just reports a coalesced "skipped N
     * bytes" warning instead of a block-specific one).
     */
    private fun decodeBlockHeader(blob: ByteArray, cursor: Int, subHeaderDeclaredLength: Int): Decoded? {
        if (subHeaderDeclaredLength > BLOCK_SUBHEADER_LENGTH) return null
        val subStart = cursor + 2
        if (subStart + BLOCK_SUBHEADER_LENGTH > blob.size) return null
        val sub = blob.copyOfRange(subStart, subStart + BLOCK_SUBHEADER_LENGTH)
        if ((sub[0].toInt() and 0xFF) != MARKER_BYTE_0 || (sub[1].toInt() and 0xFF) != MARKER_BYTE_1) return null
        val computedCrc = CorosDailyCrc16.compute(sub, offset = 0, length = 12)
        val storedCrc = (sub[12].toInt() and 0xFF) or ((sub[13].toInt() and 0xFF) shl 8)
        if (computedCrc != storedCrc) return null
        val unitCount = sub[4].toInt() and 0xFF
        return Decoded.BlockHeader(unitCount, payloadLength = subHeaderDeclaredLength)
    }
}
