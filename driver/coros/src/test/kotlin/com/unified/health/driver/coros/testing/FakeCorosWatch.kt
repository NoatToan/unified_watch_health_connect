package com.unified.health.driver.coros.testing

import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_NOTIFY
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_READ
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE_NO_RESPONSE
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.characteristic
import com.unified.health.driver.coros.CorosUuids
import com.unified.health.driver.coros.codec.CorosFrameEvent
import com.unified.health.driver.coros.codec.CorosFrameReassembler
import com.unified.health.driver.coros.codec.CorosFraming
import com.unified.health.driver.coros.codec.CorosHrProto
import com.unified.health.driver.coros.codec.CorosSlaveMessage
import com.unified.health.driver.coros.codec.ProtoReader
import com.unified.health.driver.coros.codec.ProtoWriter

/**
 * Scripted COROS V2 watch on top of [FakeGattClient]. It decodes what the driver writes with the
 * (separately unit-tested) codec and answers like the protocol spec describes; tests script the
 * reply fields (`bondState`, `deviceProfileReply`, …) before calling `CorosSession.open`/`CorosDriver.openSession`.
 */
internal class FakeCorosWatch(mtu: Int = 23, includeSigServices: Boolean = true) {

    val commandWrite = characteristic(CorosUuids.COMMAND_SERVICE, CorosUuids.COMMAND_WRITE, PROPERTY_WRITE_NO_RESPONSE)
    val commandNotify = characteristic(CorosUuids.COMMAND_SERVICE, CorosUuids.COMMAND_NOTIFY, PROPERTY_NOTIFY)
    val dataWrite = characteristic(CorosUuids.DATA_SERVICE, CorosUuids.DATA_WRITE, PROPERTY_WRITE_NO_RESPONSE)
    val dataNotify = characteristic(CorosUuids.DATA_SERVICE, CorosUuids.DATA_NOTIFY, PROPERTY_NOTIFY)

    private val modelNumber = characteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.MODEL_NUMBER, PROPERTY_READ)
    private val serialNumber = characteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.SERIAL_NUMBER, PROPERTY_READ)

    // COROS stores its firmware string at the SIG-named "Hardware Revision String" (0x2A27), see
    // CorosSession.readDeviceInfo's KDoc.
    private val firmware = characteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.HARDWARE_REVISION, PROPERTY_READ)
    private val batteryLevel = characteristic(StandardUuids.BATTERY_SERVICE, StandardUuids.BATTERY_LEVEL, PROPERTY_READ)

    val gatt = FakeGattClient(
        listOf(commandWrite, commandNotify, dataWrite, dataNotify) +
            (if (includeSigServices) listOf(modelNumber, serialNumber, firmware, batteryLevel) else emptyList()),
        mtu = mtu,
    ).apply {
        if (includeSigServices) {
            readValues[StandardUuids.MODEL_NUMBER] = "PACE 2".toByteArray()
            readValues[StandardUuids.SERIAL_NUMBER] = "SN12345".toByteArray()
            readValues[StandardUuids.HARDWARE_REVISION] = "3.2.1".toByteArray()
            readValues[StandardUuids.BATTERY_LEVEL] = byteArrayOf(88)
        }
    }

    /** CONNECT_BOND reply fields (A2 §5); default is a plain, unauthenticated SUCCESS. */
    var bondState: Int = 1
    var bondVersion: Int = 2
    var bondBleMtu: Int = 0
    var bondIsCheckCmd: Boolean = true

    /** DEVICE_PROFILE (cmd 176) reply payload, leading `ret` byte included; null = no reply at all. */
    var deviceProfileReply: ByteArray? = defaultDeviceProfileReply()

    /** SYNC_TIME (cmd 140) reply payload; null = no reply (to exercise a timeout). */
    var timeSyncReply: ByteArray? = byteArrayOf(1)

    /** HRM_BROADCAST ack `protocol_ret`; null = no ack at all (to exercise a timeout). */
    var hrBroadcastAckRet: Int? = 1

    /** Last `onoff` value decoded from a HRM_BROADCAST enable/disable request. */
    var lastHrmOnoff: Int? = null
        private set

    /** Every fully reassembled `(cmd, payload)` the driver sent, in order. */
    val received = mutableListOf<Pair<Int, ByteArray>>()

    // `applyBindExemption = false`: this reassembler parses what the *phone* wrote (a bind
    // *request*), not the bind *response* A2 §3.2 documents the exemption for — see its KDoc.
    private val reassembler = CorosFrameReassembler(applyBindExemption = false)
    private var checksumEnabled = true // Pre-bind default (A doc §5.1).

    init {
        gatt.onWrite = { characteristic, value -> onWrite(characteristic, value) }
    }

    private fun onWrite(characteristic: GattCharacteristic, value: ByteArray) {
        if (characteristic != commandWrite) return // Data channel: TS territory, not scripted here.
        when (val event = reassembler.feed(value, checksumEnabled)) {
            null -> Unit
            is CorosFrameEvent.ChecksumError -> error("Fake watch received a corrupt frame for cmd ${event.cmd}")
            is CorosFrameEvent.Delivered -> onCommand(event.cmd, event.payload)
        }
    }

    private fun onCommand(cmd: Int, payload: ByteArray) {
        received += cmd to payload
        when (cmd) {
            CMD_CONNECT_BOND -> onBind()
            CMD_SYNC_TIME -> timeSyncReply?.let { reply(CMD_SYNC_TIME, it) }
            CMD_DEVICE_PROFILE -> deviceProfileReply?.let { reply(CMD_DEVICE_PROFILE, it) }
            CMD_GENERIC_MASTER -> onGenericMaster(payload)
        }
    }

    /** Overrides the whole scripted CONNECT_BOND reply payload, e.g. to exercise a malformed/short one. */
    var bindReplyOverride: ByteArray? = null

    private fun onBind() {
        val response = bindReplyOverride ?: run {
            val stateAndVersion = (bondState and 0x0F) or ((bondVersion and 0x0F) shl 4)
            val word = ((bondBleMtu and 0x1F) shl 9) or (if (bondIsCheckCmd) 1 shl 15 else 0)
            byteArrayOf(stateAndVersion.toByte()) +
                ByteArray(6) + // ble_mac: unused by the current test matrix
                ByteArray(8) + // union: unused (no auth path is exercised)
                byteArrayOf((word and 0xFF).toByte(), ((word ushr 8) and 0xFF).toByte())
        }
        // A2 §3.2: bond replies carry no trailing checksum byte, even though checksums default on.
        gatt.notify(commandNotify, byteArrayOf(CMD_CONNECT_BOND.toByte(), 0) + response)
        checksumEnabled = bondIsCheckCmd
    }

    private fun onGenericMaster(payload: ByteArray) {
        // A MasterSend has the identical wire shape as a Notify-shaped SlaveNotify (both: outer
        // field 1 = repeated embedded {cmd varint, extra_data bytes}), so the same decoder applies.
        val message = CorosHrProto.decodeSlaveMessage(payload) as? CorosSlaveMessage.Notify ?: return
        val item = message.items.firstOrNull { it.cmd == CorosHrProto.HRM_BROADCAST_CMD } ?: return
        lastHrmOnoff = ProtoReader(item.extraData).fields().firstOrNull { it.number == 1 }?.varint?.toInt()
        val ret = hrBroadcastAckRet ?: return
        val ackItem = ProtoWriter().varintField(1, CorosHrProto.HRM_BROADCAST_CMD.toLong()).varintField(2, ret.toLong()).toByteArray()
        reply(CMD_GENERIC_MASTER, ProtoWriter().messageField(1, ackItem).toByteArray())
    }

    /** Pushes a device-initiated cmd 8 (BACKGROUND) notification; the driver must reply with the time. */
    fun sendCmd8(reserved: Int = 0, batteryPercent: Int = 50) {
        reply(CMD_BACKGROUND, byteArrayOf(reserved.toByte(), batteryPercent.toByte()))
    }

    /** Pushes an unsolicited live HR sample (SlaveNotify-shaped cmd 204). */
    fun sendHrSample(heartRate: Int, timestampSeconds: Long = 0L, sportStartUtc: Long = 0L) {
        val sample = ProtoWriter()
            .varintField(1, sportStartUtc)
            .varintField(2, timestampSeconds)
            .varintField(3, heartRate.toLong())
            .toByteArray()
        val notifyItem = ProtoWriter().varintField(1, CorosHrProto.HRM_BROADCAST_CMD.toLong()).bytesField(2, sample).toByteArray()
        reply(CMD_GENERIC_MASTER, ProtoWriter().messageField(1, notifyItem).toByteArray())
    }

    /** Every cmd 8 reply the driver sent back (decoded as raw payload bytes), in order. */
    fun cmd8Replies(): List<ByteArray> = received.filter { it.first == CMD_BACKGROUND }.map { it.second }

    fun sent(cmd: Int): List<ByteArray> = received.filter { it.first == cmd }.map { it.second }

    private fun reply(cmd: Int, payload: ByteArray) {
        for (packet in CorosFraming.encode(cmd, payload, packetSize = PACKET_SIZE, checksumEnabled = checksumEnabled)) {
            gatt.notify(commandNotify, packet)
        }
    }

    companion object {
        const val CMD_CONNECT_BOND = 0xA5
        const val CMD_SYNC_TIME = 0x8C
        const val CMD_DEVICE_PROFILE = 176
        const val CMD_GENERIC_MASTER = 204
        const val CMD_BACKGROUND = 8
        private const val PACKET_SIZE = 20

        fun defaultDeviceProfileReply(): ByteArray {
            val featureString = "COROS".toByteArray(Charsets.UTF_8)
            return byteArrayOf(1) +
                byteArrayOf(0, 2, 1, 2) +
                byteArrayOf(1, featureString.size.toByte()) + featureString +
                byteArrayOf(2, 4, 0, 0, 0, 0) +
                byteArrayOf(4, 2, 2, 0)
        }
    }
}
