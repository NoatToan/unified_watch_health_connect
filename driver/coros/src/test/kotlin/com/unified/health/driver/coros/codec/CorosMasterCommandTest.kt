package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.toHex
import com.unified.health.driver.coros.proto.CmdE
import com.unified.health.driver.coros.proto.HrmBroadcastSwitch
import com.unified.health.driver.coros.proto.MasterSend
import org.junit.Assert.assertEquals
import org.junit.Test

/** Golden bytes from `A_connection_transport.md` §5.3 item 3, now built from Wire-generated types. */
class CorosMasterCommandTest {

    @Test
    fun `encodes the outer MasterSend exactly like the worked example`() {
        val extraData = HrmBroadcastSwitch(onoff = 1).encode()

        val payload = CorosMasterCommand.encode(CmdE.HRM_BROADCAST.value, extraData)

        assertEquals("0a07 08cd01 1202 0801".replace(" ", ""), payload.toHex())
        assertEquals(
            MasterSend.ADAPTER.decode(payload).send_list.single().cmd,
            CmdE.HRM_BROADCAST.value,
        )
    }

    @Test
    fun `round-trips through CorosFraming exactly like the worked frame`() {
        val extraData = HrmBroadcastSwitch(onoff = 1).encode()
        val payload = CorosMasterCommand.encode(CmdE.HRM_BROADCAST.value, extraData)

        val frame = CorosFraming.encode(0xCC, payload, packetSize = 20, checksumEnabled = true).single()

        assertEquals("cc00 0a07 08cd01 1202 0801 04".replace(" ", ""), frame.toHex())
    }
}
