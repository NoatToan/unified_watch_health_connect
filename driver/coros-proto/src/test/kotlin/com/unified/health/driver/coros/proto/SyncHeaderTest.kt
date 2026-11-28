package com.unified.health.driver.coros.proto

import okio.ByteString.Companion.decodeHex
import okio.EOFException
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Round-trip and golden-byte tests for `sync_header.proto`.
 */
class SyncHeaderTest {

    private fun sampleHeader(index: Int = 0) = SynBlockHeader(
        start_utc = 1_732_000_000 + index,
        sport_type = 1,
        random_flag = 7,
        device_type = 3,
        index = index,
        block_exsit = 1,
        device_id = 99,
        block_id = index,
        block_crc32 = 0xDEADBEEFu.toInt(),
        block_size = 4096,
        file_type = SynFileType.SYN_FILE_TYPE_SPORT.value,
        file_index = 0,
        file_name = "activity_$index.fit",
    )

    @Test
    fun `SynBlockHeader round-trips every field`() {
        val original = sampleHeader()
        assertEquals(original, SynBlockHeader.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `SynFileInfo round-trips a packed repeated file_id_arr`() {
        val original = SynFileInfo(
            file_type = SynFileType.SYN_FILE_TYPE_SPORT.value,
            file_total_size = 12_345,
            file_id_arr = listOf(1, 2, 3, 500),
        )
        val decoded = SynFileInfo.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(listOf(1, 2, 3, 500), decoded.file_id_arr)
    }

    @Test
    fun `SynRecordInfo round-trips remain_size and a nested block_header`() {
        val original = SynRecordInfo(remain_size = 4096, block_header = sampleHeader())
        assertEquals(original, SynRecordInfo.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `ForceOverrideMark round-trips every field`() {
        val original = ForceOverrideMark(
            file_index = 5,
            force_key = "key-1",
            device_id = "device-1",
            firmware_type = "fw-2",
        )
        assertEquals(original, ForceOverrideMark.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `LastSyncHeader round-trips the resume map and override marks`() {
        val original = LastSyncHeader(
            firmware_type = "fw-2",
            device_id = "device-1",
            block_headers = mapOf(0 to sampleHeader(0), 5 to sampleHeader(5)),
            force_override_mark = listOf(
                ForceOverrideMark(file_index = 0, force_key = "k", device_id = "device-1", firmware_type = "fw-2"),
            ),
        )
        val decoded = LastSyncHeader.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(2, decoded.block_headers.size)
        assertEquals(5, decoded.block_headers.getValue(5).index)
    }

    @Test
    fun `SynFileType carries the recovered 6 values`() {
        assertEquals(6, SynFileType.entries.size)
        assertEquals(0, SynFileType.SYN_FILE_TYPE_SPORT.value)
        assertEquals(1, SynFileType.SYN_FILE_TYPE_VOICE_NOTE.value)
        assertEquals(2, SynFileType.SYN_FILE_TYPE_VOICE_NOTE_INDEX.value)
        assertEquals(3, SynFileType.SYN_FILE_TYPE_SYSINFO_RECORD.value)
        assertEquals(4, SynFileType.SYN_FILE_TYPE_SYSLOG_RECORD.value)
        assertEquals(5, SynFileType.SYN_FILE_TYPE_DAILY_RECORD.value)
    }

    /**
     * Golden bytes for a SynBlockHeader with only block_crc32 (field 9) and block_size (field 10)
     * set; every other field is left at its proto3 zero/empty default and therefore omitted from
     * the wire (implicit presence). Hand-computed:
     *
     *   tag(9, varint)  = (9 << 3)  | 0 = 0x48
     *   tag(10, varint) = (10 << 3) | 0 = 0x50
     *
     *   block_crc32 = 0xDEADBEEF (the classic "DEADBEEF" test pattern -- an arbitrary 32-bit value,
     *   not a computed CRC of anything). Base-128 digits of 0xDEADBEEF, least-significant group
     *   first: 0x6F, 0x7D, 0x36, 0x75, 0x0D -- every group but the last gets the continuation bit
     *   (0x80) set: varint(0xDEADBEEF) = [0xEF, 0xFD, 0xB6, 0xF5, 0x0D] (5 bytes; needs all 5
     *   groups because the value is close to UINT32_MAX).
     *
     *   block_size = 4096 = 0x1000. 4096 >= 0x80, so two base-128 digits: 4096 & 0x7F = 0 (4096 is
     *   an exact multiple of 128), continuation bit set -> 0x80; remaining 4096 >> 7 = 32, no
     *   continuation -> 0x20. varint(4096) = [0x80, 0x20].
     *
     *   0x48 0xEF 0xFD 0xB6 0xF5 0x0D  (field 9)
     *   0x50 0x80 0x20                 (field 10)
     *   -> 9 bytes total: 48 ef fd b6 f5 0d 50 80 20
     */
    @Test
    fun `SynBlockHeader golden bytes for block_crc32 and block_size only`() {
        val original = SynBlockHeader(block_crc32 = 0xDEADBEEFu.toInt(), block_size = 4096)
        val expected = "48effdb6f50d508020".decodeHex()

        assertEquals(expected, original.encodeByteString())
        assertEquals(original, SynBlockHeader.ADAPTER.decode(expected))
    }

    @Test(expected = EOFException::class)
    fun `decoding a SynBlockHeader with a truncated file_name throws`() {
        // Tag 0x6a = field 13 (file_name), length-delimited; declares length 5, zero bytes follow.
        SynBlockHeader.ADAPTER.decode("6a05".decodeHex())
    }
}
