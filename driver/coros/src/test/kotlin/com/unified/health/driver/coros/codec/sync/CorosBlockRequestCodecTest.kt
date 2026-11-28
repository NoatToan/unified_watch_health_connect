package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.ble.protocol.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden bytes from `B_sync_dataformats.md` §1.4/§1.5. */
class CorosBlockRequestCodecTest {

    /** `now = 1_764_316_800` (2025-11-28T08:00Z) -> device epoch `0x1665FC00` (A2 §5's shared worked instant). */
    private val nowDeviceSeconds = 1_764_316_800L - 1_388_534_400L

    @Test
    fun `builds the worked daily first-request example (data index 5, AUTO_BACKGROUND, UTC+7)`() {
        val request = CorosBlockRequestCodec.buildRequest(
            dataIndex = 5,
            offset = 0,
            syncMode = CorosSyncMode.AUTO_BACKGROUND,
            nowDeviceSeconds = nowDeviceSeconds,
            timezoneQuarterHours = 28,
            variant = CorosBlockRequestCodec.RequestVariant.None,
        )
        assertEquals("05 00000000 00 00fc6516 1c 03".replace(" ", ""), request.toHex())
    }

    @Test
    fun `the header variant appends a length-prefixed header`() {
        val header = byteArrayOf(1, 2, 3)
        val request = CorosBlockRequestCodec.buildRequest(
            dataIndex = 0,
            offset = 4096,
            syncMode = CorosSyncMode.MANUAL,
            nowDeviceSeconds = nowDeviceSeconds,
            timezoneQuarterHours = 0,
            variant = CorosBlockRequestCodec.RequestVariant.Header(header),
        )
        assertEquals("00 00100000 01 00fc6516 00 03 03 010203".replace(" ", ""), request.toHex())
    }

    @Test
    fun `the file variant appends file_type and file_id as i32 LE`() {
        val request = CorosBlockRequestCodec.buildRequest(
            dataIndex = 0,
            offset = 0,
            syncMode = CorosSyncMode.AUTO_FOREGROUND,
            nowDeviceSeconds = nowDeviceSeconds,
            timezoneQuarterHours = 0,
            variant = CorosBlockRequestCodec.RequestVariant.File(fileType = 0, fileId = 7),
        )
        assertEquals("00 00000000 02 00fc6516 00 03 00000000 07000000".replace(" ", ""), request.toHex())
    }

    /**
     * `rea-output/coros/spec/qa/sport_index_ack.log` (Q1): a sport file's own `data_index` is the cmd 186 reply
     * entry's tag, `88` for every tag-88 `SynFileInfo` entry regardless of `file_id` — never `0`.
     */
    @Test
    fun `a real sport file request carries data_index 88, not 0, with its DeviceFileInfo trailer`() {
        val request = CorosBlockRequestCodec.buildRequest(
            dataIndex = 88,
            offset = 0,
            syncMode = CorosSyncMode.AUTO_FOREGROUND,
            nowDeviceSeconds = nowDeviceSeconds,
            timezoneQuarterHours = 0,
            variant = CorosBlockRequestCodec.RequestVariant.File(fileType = 0, fileId = 3),
        )
        assertEquals("58 00000000 02 00fc6516 00 03 00000000 03000000".replace(" ", ""), request.toHex())
    }

    @Test
    fun `parses a block descriptor with a next header`() {
        val nextHeader = byteArrayOf(9, 8, 7)
        val payload = ("00000000" + "0010" + "00100000" + "3412" + "00" + "14" + "3c" + "00" + "00" + "01" + "03" + "090807").hexToBytes()

        val descriptor = CorosBlockRequestCodec.parseResponse(payload)

        assertEquals(0, descriptor.dataAddress)
        assertEquals(4096, descriptor.blockSize)
        assertEquals(4096, descriptor.remainingSize)
        assertEquals(0x1234, descriptor.blockCrc16)
        assertEquals(0, descriptor.status)
        assertEquals(0x14, descriptor.packetSizeHint)
        assertEquals(0x3c, descriptor.packetCountR)
        assertEquals(0, descriptor.dataIndex)
        assertEquals(0, descriptor.supportIndex)
        assertTrue(descriptor.hasOriginal)
        assertEquals(listOf<Byte>(9, 8, 7), descriptor.nextHeader?.toList())
        assertFalse(descriptor.isEndOfFile)
        assertEquals(4096, descriptor.effectiveBlockSize)
    }

    @Test
    fun `a zero block_size and zero remaining_size is end of file`() {
        val payload = ("00000000" + "0000" + "00000000" + "0000" + "00" + "00" + "00" + "00" + "00" + "00" + "00").hexToBytes()

        val descriptor = CorosBlockRequestCodec.parseResponse(payload)

        assertTrue(descriptor.isEndOfFile)
        assertNull(descriptor.nextHeader)
        // §1.4: a header block_size of 0 still means the 4096 default.
        assertEquals(4096, descriptor.effectiveBlockSize)
    }

    @Test
    fun `a response shorter than the fixed prefix is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosBlockRequestCodec.parseResponse(ByteArray(5)) }
    }
}
