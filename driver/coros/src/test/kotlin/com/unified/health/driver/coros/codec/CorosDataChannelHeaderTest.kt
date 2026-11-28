package com.unified.health.driver.coros.codec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CorosDataChannelHeaderTest {

    @Test
    fun `maps supportIndex bits to the right header shape`() {
        assertEquals(CorosDataChannelHeader.NONE, CorosDataChannelHeader.from(0))
        assertEquals(CorosDataChannelHeader.PACKET_INDEX, CorosDataChannelHeader.from(1))
        assertEquals(CorosDataChannelHeader.CMD_FILE_INDEX, CorosDataChannelHeader.from(2))
        assertEquals(CorosDataChannelHeader.CMD_FILE_PACKET, CorosDataChannelHeader.from(3))
    }

    @Test
    fun `ignores bits outside the low two`() {
        assertEquals(CorosDataChannelHeader.CMD_FILE_PACKET, CorosDataChannelHeader.from(0xFF))
    }

    @Test
    fun `stripFrom drops the right number of leading bytes`() {
        val fragment = byteArrayOf(1, 2, 3, 4, 5)
        assertArrayEquals(fragment, CorosDataChannelHeader.NONE.stripFrom(fragment))
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), CorosDataChannelHeader.PACKET_INDEX.stripFrom(fragment))
        assertArrayEquals(byteArrayOf(3, 4, 5), CorosDataChannelHeader.CMD_FILE_INDEX.stripFrom(fragment))
        assertArrayEquals(byteArrayOf(4, 5), CorosDataChannelHeader.CMD_FILE_PACKET.stripFrom(fragment))
    }

    @Test
    fun `stripFrom never throws on a fragment shorter than the header`() {
        assertArrayEquals(ByteArray(0), CorosDataChannelHeader.CMD_FILE_PACKET.stripFrom(byteArrayOf(1)))
    }
}
