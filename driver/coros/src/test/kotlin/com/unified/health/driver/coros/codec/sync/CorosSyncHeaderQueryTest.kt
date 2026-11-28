package com.unified.health.driver.coros.codec.sync

import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.ble.protocol.toHex
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.proto.SynFileInfo
import com.unified.health.driver.coros.proto.SynRecordInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosSyncHeaderQueryTest {

    @Test
    fun `builds the default request with no stored headers (n_headers omitted)`() {
        val request = CorosSyncHeaderQuery.buildRequest()
        assertEquals("02 03 000203".replace(" ", ""), request.toHex())
    }

    @Test
    fun `builds a request with one stored header`() {
        val header = SynBlockHeader(index = 2, file_index = 7).encode()
        val request = CorosSyncHeaderQuery.buildRequest(storedHeaders = mapOf(7 to header))

        val expected = ByteWriter().u8(0x02).u8(3).u8(0).u8(2).u8(3).u8(1).u8(7).u8(header.size).bytes(header).toByteArray()
        assertEquals(expected.toHex(), request.toHex())
    }

    @Test
    fun `parses a response with one SynFileInfo (tag 88) and extracts sport file ids`() {
        val fileInfo = SynFileInfo(file_type = 0, file_id_arr = listOf(1, 2, 3)).encode()
        val payload = ByteWriter()
            .u8(1) // status ok
            .u8(2) // magic
            .u8(1) // file_count
            .u8(1) // entry_count
            .u8(88).u8(fileInfo.size).bytes(fileInfo)
            .toByteArray()

        val response = CorosSyncHeaderQuery.parseResponse(payload)

        assertTrue(response.isOk)
        assertTrue(response.warnings.isEmpty())
        assertEquals(listOf(0 to 1, 0 to 2, 0 to 3), CorosSyncHeaderQuery.sportFileIds(response))
    }

    @Test
    fun `a non-88 tag decodes as SynRecordInfo and is kept but not surfaced as a sport file id`() {
        val recordInfo = SynRecordInfo(remain_size = 10, block_header = SynBlockHeader(index = 1)).encode()
        val payload = ByteWriter()
            .u8(1).u8(2).u8(0).u8(1)
            .u8(89).u8(recordInfo.size).bytes(recordInfo)
            .toByteArray()

        val response = CorosSyncHeaderQuery.parseResponse(payload)

        assertTrue(response.entries.single() is CorosSyncHeaderQuery.Entry.RecordInfo)
        assertTrue(CorosSyncHeaderQuery.sportFileIds(response).isEmpty())
    }

    @Test
    fun `a bad status is surfaced via isOk but the entries are still parsed`() {
        val fileInfo = SynFileInfo(file_type = 0, file_id_arr = listOf(5)).encode()
        val payload = ByteWriter().u8(0).u8(2).u8(1).u8(1).u8(88).u8(fileInfo.size).bytes(fileInfo).toByteArray()

        val response = CorosSyncHeaderQuery.parseResponse(payload)

        assertFalse(response.isOk)
        assertEquals(listOf(0 to 5), CorosSyncHeaderQuery.sportFileIds(response))
    }

    @Test
    fun `a truncated entry is a warning, not a thrown exception, and other entries still parse`() {
        val fileInfo = SynFileInfo(file_type = 0, file_id_arr = listOf(9)).encode()
        val payload = ByteWriter()
            .u8(1).u8(2).u8(0).u8(2)
            .u8(88).u8(200) // declares 200 bytes, far more than remain -> warning, skipped
            .u8(88).u8(fileInfo.size).bytes(fileInfo)
            .toByteArray()

        val response = CorosSyncHeaderQuery.parseResponse(payload)

        assertEquals(1, response.warnings.size)
        assertEquals(listOf(0 to 9), CorosSyncHeaderQuery.sportFileIds(response))
    }

    @Test
    fun `a response shorter than the fixed prefix is malformed`() {
        assertThrows(MalformedPayloadException::class.java) { CorosSyncHeaderQuery.parseResponse(ByteArray(2)) }
    }
}
