package com.unified.health.driver.coros

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.UUID

class CorosUuidsTest {

    /** Self-documenting: the command-channel suffix decodes to COROS's predecessor brand name. */
    @Test
    fun `command service suffix decodes to ASCII weloop`() {
        val suffixHex = CorosUuids.COMMAND_SERVICE.toString().substringAfterLast('-')
        val bytes = ByteArray(suffixHex.length / 2) { i -> suffixHex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        assertEquals("weloop", String(bytes, StandardCharsets.US_ASCII))
    }

    @Test
    fun `command and data channel share the standard characteristic offsets`() {
        // Service (…0001), write (…0002), notify (…0003) — same shape for both base UUIDs.
        assertEquals(UUID.fromString("6E400002-B5A3-F393-E0A9-77656C6F6F70"), CorosUuids.COMMAND_WRITE)
        assertEquals(UUID.fromString("6E400003-B5A3-F393-E0A9-77656C6F6F70"), CorosUuids.COMMAND_NOTIFY)
        assertEquals(UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E"), CorosUuids.DATA_WRITE)
        assertEquals(UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E"), CorosUuids.DATA_NOTIFY)
    }

    @Test
    fun `legacy aliases still point at the renamed command-data constants`() {
        assertEquals(CorosUuids.COMMAND_SERVICE, CorosUuids.WELOOP_UART_SERVICE)
        assertEquals(CorosUuids.DATA_SERVICE, CorosUuids.NORDIC_UART_SERVICE)
    }

    @Test
    fun `REQUIRED_V2_SERVICES is exactly the command and data services`() {
        assertEquals(setOf(CorosUuids.COMMAND_SERVICE, CorosUuids.DATA_SERVICE), CorosUuids.REQUIRED_V2_SERVICES)
    }

    @Test
    fun `vendor services contains every custom and dfu service but not the raw characteristics`() {
        assertEquals(
            setOf(
                CorosUuids.COMMAND_SERVICE,
                CorosUuids.DATA_SERVICE,
                CorosUuids.ALT_COMMAND_SERVICE,
                CorosUuids.ADF7_SERVICE,
                CorosUuids.NORDIC_DFU_SERVICE,
            ),
            CorosUuids.VENDOR_SERVICES,
        )
    }

    @Test
    fun `every UUID is unique`() {
        val all = listOf(
            CorosUuids.COMMAND_SERVICE, CorosUuids.COMMAND_WRITE, CorosUuids.COMMAND_NOTIFY,
            CorosUuids.DATA_SERVICE, CorosUuids.DATA_WRITE, CorosUuids.DATA_NOTIFY,
            CorosUuids.ALT_COMMAND_SERVICE, CorosUuids.ALT_COMMAND_WRITE, CorosUuids.ALT_COMMAND_NOTIFY,
            CorosUuids.ADF7_SERVICE, CorosUuids.ADF7_CHAR_1, CorosUuids.ADF7_CHAR_2,
            CorosUuids.NORDIC_DFU_SERVICE, CorosUuids.NORDIC_DFU_CONTROL_POINT, CorosUuids.NORDIC_DFU_PACKET,
        )
        assertTrue(all.size == all.toSet().size)
    }
}
