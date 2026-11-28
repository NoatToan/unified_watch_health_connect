package com.unified.health.driver.coros.codec

import com.unified.health.driver.coros.proto.MasterSend
import com.unified.health.driver.coros.proto.MasterSendCmd
import okio.ByteString.Companion.toByteString

/**
 * Builds the cmd 204 outer envelope (`MasterSend{send_list=[{cmd, extra_data}]}`, A doc §5.3/§7)
 * using the Wire-generated types from `:driver:coros-proto`'s `command_envelope.proto`.
 */
internal object CorosMasterCommand {

    /** [extraData] is the already-encoded inner message (e.g. `HrmBroadcastSwitch`). */
    fun encode(cmd: Int, extraData: ByteArray): ByteArray =
        MasterSend(send_list = listOf(MasterSendCmd(cmd = cmd, extra_data = extraData.toByteString()))).encode()
}
