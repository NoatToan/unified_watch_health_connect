package com.unified.health.driver.coros.proto

import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.EOFException
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Round-trip and golden-byte tests for `command_envelope.proto`.
 */
class CommandEnvelopeTest {

    @Test
    fun `MasterSendCmd round-trips cmd and extra_data`() {
        val original = MasterSendCmd(cmd = 42, extra_data = "payload".encodeUtf8())
        assertEquals(original, MasterSendCmd.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `MasterSend round-trips a list of commands`() {
        val original = MasterSend(
            send_list = listOf(
                MasterSendCmd(cmd = 1, extra_data = "a".encodeUtf8()),
                MasterSendCmd(cmd = CmdE.HRM_BROADCAST.value, extra_data = "b".encodeUtf8()),
            ),
        )
        val decoded = MasterSend.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(2, decoded.send_list.size)
    }

    @Test
    fun `SlaveAckCmd round-trips cmd, protocol_ret and extra_data`() {
        val original = SlaveAckCmd(cmd = CmdE.HRM_BROADCAST.value, protocol_ret = 1, extra_data = "ok".encodeUtf8())
        assertEquals(original, SlaveAckCmd.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `SlaveAck round-trips a list of acks`() {
        val original = SlaveAck(
            ack_list = listOf(
                SlaveAckCmd(cmd = 1, protocol_ret = 0),
                SlaveAckCmd(cmd = 2, protocol_ret = 1),
            ),
        )
        val decoded = SlaveAck.ADAPTER.decode(original.encode())
        assertEquals(original, decoded)
        assertEquals(2, decoded.ack_list.size)
    }

    @Test
    fun `SlaveNotifyCmd round-trips cmd and extra_data`() {
        val original = SlaveNotifyCmd(cmd = CmdE.HRM_BROADCAST.value, extra_data = "sample".encodeUtf8())
        assertEquals(original, SlaveNotifyCmd.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `SlaveNotify round-trips a list of notifications`() {
        val original = SlaveNotify(notify_list = listOf(SlaveNotifyCmd(cmd = 205)))
        assertEquals(original, SlaveNotify.ADAPTER.decode(original.encode()))
    }

    @Test
    fun `CmdE carries only the two values recovered from dex9`() {
        assertEquals(2, CmdE.entries.size)
        assertEquals(0, CmdE.CMD_INVALID.value)
        assertEquals(205, CmdE.HRM_BROADCAST.value)
    }

    /**
     * Golden bytes for
     * `MasterSend{send_list=[MasterSendCmd{cmd=205, extra_data=HrmBroadcastSwitch{onoff=1}}]}`,
     * hand-computed from the protobuf wire format (see hr_payload.proto for HrmBroadcastSwitch,
     * command_envelope.proto for the envelope). Tag byte = (field_number << 3) | wire_type; field
     * numbers used below:
     *   HrmBroadcastSwitch.onoff = field 1, varint       -> tag byte (1<<3)|0 = 0x08
     *   MasterSendCmd.cmd        = field 1, varint       -> tag byte (1<<3)|0 = 0x08
     *   MasterSendCmd.extra_data = field 2, length-delim -> tag byte (2<<3)|2 = 0x12
     *   MasterSend.send_list     = field 1, length-delim (repeated *message* fields are never
     *                              packed, each element is its own tag+length+bytes) -> 0x0A
     *
     * 1. HrmBroadcastSwitch{onoff=1, sport_start_utc=0}: sport_start_utc is the proto3 identity
     *    value (0), so it is omitted entirely (implicit presence). Encoding:
     *      0x08 0x01                                                  (tag=1/varint, value=1)
     *    -> 2 bytes: 08 01
     *
     * 2. MasterSendCmd{cmd=205, extra_data=<the 2 bytes above>}. varint(205): 205 >= 0x80, so two
     *    base-128 digits (least-significant group first): 205 & 0x7F = 0x4D, continuation bit set
     *    -> 0xCD; remaining 205 >> 7 = 1, no continuation -> 0x01. varint(205) = [0xCD, 0x01].
     *      0x08 0xCD 0x01       (tag=1/varint, value=205)
     *      0x12 0x02 0x08 0x01  (tag=2/length-delim, length=2, then the HrmBroadcastSwitch bytes)
     *    -> 7 bytes: 08 cd 01 12 02 08 01
     *
     * 3. MasterSend{send_list=[<the 7 bytes above>]}:
     *      0x0A 0x07 <the 7 bytes above>  (tag=1/length-delim, length=7)
     *    -> 9 bytes total: 0a 07 08 cd 01 12 02 08 01
     */
    @Test
    fun `MasterSend golden bytes for HRM_BROADCAST enable`() {
        val hrmSwitch = HrmBroadcastSwitch(onoff = 1)
        assertEquals("0801".decodeHex(), hrmSwitch.encodeByteString())

        val message = MasterSend(
            send_list = listOf(
                MasterSendCmd(cmd = CmdE.HRM_BROADCAST.value, extra_data = hrmSwitch.encodeByteString()),
            ),
        )
        val expected = "0a0708cd0112020801".decodeHex()

        assertEquals(expected, message.encodeByteString())
        assertEquals(message, MasterSend.ADAPTER.decode(expected))
    }

    @Test(expected = EOFException::class)
    fun `decoding a MasterSendCmd with a truncated length-delimited extra_data throws`() {
        // Tag 0x12 = field 2 (extra_data), length-delimited; declares length 5, zero bytes follow.
        // A corrupt/truncated frame must fail loudly (EOFException), never silently decode partial
        // or garbage data.
        MasterSendCmd.ADAPTER.decode("1205".decodeHex())
    }
}
