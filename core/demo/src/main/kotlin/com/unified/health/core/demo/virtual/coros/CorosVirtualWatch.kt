package com.unified.health.core.demo.virtual.coros

import com.unified.health.core.ble.gatt.ConnectionPriority
import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.gatt.GattDisconnectedException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.gatt.WriteType
import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.ble.virtual.VirtualDevice
import com.unified.health.driver.coros.proto.CmdE
import com.unified.health.driver.coros.proto.HrSample
import com.unified.health.driver.coros.proto.HrmBroadcastSwitch
import com.unified.health.driver.coros.proto.MasterSend
import com.unified.health.driver.coros.proto.SlaveAck
import com.unified.health.driver.coros.proto.SlaveAckCmd
import com.unified.health.driver.coros.proto.SlaveNotify
import com.unified.health.driver.coros.proto.SlaveNotifyCmd
import com.unified.health.driver.coros.proto.SynBlockHeader
import com.unified.health.driver.coros.proto.SynFileInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/**
 * A simulated COROS watch, reached through an in-memory [GattClient] instead of the radio, so
 * pairing it exercises the real `driver/coros` stack unmodified: scan → `CorosDriver.recognize` →
 * `CorosSession.open` (CONNECT_BOND → SYNC_TIME → DEVICE_PROFILE) → live heart rate (cmd 204/205) →
 * history sync (cmd 124/125/186, `CorosFileSync`/`CorosBlockTransfer`) → Room, the same mechanism
 * `GarminVirtualWatch`/`ZeppVirtualWatch`/`HuaweiVirtualWatch` already use for their brands
 * (`docs/DECISIONS.md` D-201/D-203/D-5xx). Debug/test builds only (see `core/demo/build.gradle.kts`).
 */
class CorosVirtualWatch(
    override val advertisement: Advertisement = CorosWireProtocol.advertisement(),
) : VirtualDevice {
    override suspend fun connect(): GattClient = CorosVirtualGattClient(advertisement.address)
}

/** In-memory GATT link of the simulated watch. */
internal class CorosVirtualGattClient(override val address: String) : GattClient {

    private val _connected = MutableStateFlow(true)
    override val connected: StateFlow<Boolean> = _connected.asStateFlow()

    override var mtu: Int = GattClient.DEFAULT_MTU
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Created eagerly (not lazily on first subscribe): the real driver always subscribes both
    // notify characteristics before writing anything (`CorosSession.open`), but nothing here depends
    // on that order — a reply is simply buffered (`Channel.UNLIMITED`) until the phone reads it.
    private val commandNotify = Channel<ByteArray>(Channel.UNLIMITED)
    private val dataNotify = Channel<ByteArray>(Channel.UNLIMITED)
    private val session = CorosWatchSession(scope, commandNotify, dataNotify)

    private val characteristics = listOf(
        CorosWireProtocol.COMMAND_WRITE_CHAR,
        CorosWireProtocol.COMMAND_NOTIFY_CHAR,
        CorosWireProtocol.DATA_WRITE_CHAR,
        CorosWireProtocol.DATA_NOTIFY_CHAR,
        CorosWireProtocol.MODEL_NUMBER_CHAR,
        CorosWireProtocol.SERIAL_NUMBER_CHAR,
        CorosWireProtocol.HARDWARE_REVISION_CHAR,
        CorosWireProtocol.BATTERY_LEVEL_CHAR,
    )

    override fun hasService(service: UUID): Boolean = characteristics.any { it.service == service }

    override fun findCharacteristic(characteristic: UUID, service: UUID?): GattCharacteristic? =
        characteristics.firstOrNull { it.uuid == characteristic && (service == null || it.service == service) }

    override fun requestConnectionPriority(priority: ConnectionPriority): Boolean = _connected.value

    override suspend fun requestMtu(mtu: Int): Int {
        ensureConnected()
        this.mtu = mtu.coerceIn(GattClient.DEFAULT_MTU, MAX_MTU)
        return this.mtu
    }

    override suspend fun read(characteristic: GattCharacteristic): ByteArray {
        ensureConnected()
        return when (characteristic.uuid) {
            StandardUuids.MODEL_NUMBER -> CorosVirtualWatchIdentity.MODEL.toByteArray()
            StandardUuids.SERIAL_NUMBER -> CorosVirtualWatchIdentity.SERIAL.toByteArray()
            StandardUuids.HARDWARE_REVISION -> CorosVirtualWatchIdentity.FIRMWARE.toByteArray()
            StandardUuids.BATTERY_LEVEL -> byteArrayOf(CorosVirtualWatchIdentity.BATTERY_PERCENT.toByte())
            else -> throw GattException("Characteristic ${characteristic.uuid} is not readable")
        }
    }

    override suspend fun write(characteristic: GattCharacteristic, value: ByteArray, type: WriteType) {
        ensureConnected()
        when (characteristic.uuid) {
            CorosWireProtocol.COMMAND_WRITE -> session.onCommandWrite(value)
            // Periodic single raw byte (0x7C) flow-control ack on the data channel (A2 §3.3); this
            // simulator never reorders/drops fragments, so there is nothing to react to.
            CorosWireProtocol.DATA_WRITE -> Unit
        }
    }

    override suspend fun subscribe(characteristic: GattCharacteristic): ReceiveChannel<ByteArray> {
        ensureConnected()
        return when (characteristic.uuid) {
            CorosWireProtocol.COMMAND_NOTIFY -> commandNotify
            CorosWireProtocol.DATA_NOTIFY -> dataNotify
            else -> throw GattException("Characteristic ${characteristic.uuid} does not notify")
        }
    }

    override suspend fun unsubscribe(characteristic: GattCharacteristic) {
        // No-op: both channels stay alive for the link's whole lifetime (close() tears them down).
    }

    override suspend fun close() {
        _connected.value = false
        scope.cancel()
        commandNotify.close()
        dataNotify.close()
    }

    private fun ensureConnected() {
        if (!_connected.value) throw GattDisconnectedException()
    }

    private companion object {
        const val MAX_MTU = 517
    }
}

/**
 * Plays the watch side of the full COROS V2 protocol against the real `driver/coros` stack:
 * CONNECT_BOND (always SUCCESS, unbound), SYNC_TIME, DEVICE_PROFILE, a passive cmd 8 reply, live
 * heart rate over cmd 204/205, and the cmd 124/125/186 sync engine serving one synthetic sport file
 * (data index [CorosWireProtocol.DATA_INDEX_SPORT_TAG]) and one synthetic daily blob (data index
 * [CorosWireProtocol.DATA_INDEX_DAILY]) built by [CorosSportFileBuilder]/[CorosDailyBlobBuilder].
 *
 * With exactly one file behind each data index, this simulator does not need to resolve a cmd 124
 * request's optional `file_type/file_id` or `SynBlockHeader` trailer at all (unlike a real watch, or
 * `driver/coros`'s own test double `FakeCorosWatch`, which both must disambiguate between several
 * files) — `dataIndex` alone already says which bytes to serve.
 */
internal class CorosWatchSession(
    private val scope: CoroutineScope,
    private val commandNotify: Channel<ByteArray>,
    private val dataNotify: Channel<ByteArray>,
) {
    private val reassembler = CorosWireFraming.FrameReassembler()

    @Volatile
    private var checksumEnabled = true // Pre-bind default (A doc §5.1); the bind reply keeps it on.

    private var liveHrJob: Job? = null

    /** Built once, lazily, so every field (timestamps, timezone) is consistent with the moment the watch is first used. */
    private val sportStart: Instant = Instant.now().minusSeconds(2 * 3600L)
    private val sportBytes: ByteArray by lazy { CorosSportFileBuilder.build(sportStart) }
    private val dailyBytes: ByteArray by lazy { CorosDailyBlobBuilder.build(Instant.now()) }

    /** Last data-channel block sent per data index, resent verbatim on an `ACK_STATUS_RETRY`. */
    private val lastSentBlock = HashMap<Int, ByteArray>()

    suspend fun onCommandWrite(chunk: ByteArray) {
        when (val event = reassembler.feed(chunk, checksumEnabled)) {
            null -> Unit
            is CorosWireFraming.FrameEvent.ChecksumError -> Unit // Never expected from a correctly-behaving driver.
            is CorosWireFraming.FrameEvent.Delivered -> onCommand(event.cmd, event.payload)
        }
    }

    private suspend fun onCommand(cmd: Int, payload: ByteArray) {
        when (cmd) {
            CorosWireProtocol.CMD_CONNECT_BOND -> onBind()
            CorosWireProtocol.CMD_SYNC_TIME -> reply(CorosWireProtocol.CMD_SYNC_TIME, byteArrayOf(1))
            CorosWireProtocol.CMD_DEVICE_PROFILE -> onDeviceProfile()
            CorosWireProtocol.CMD_GENERIC_MASTER -> onGenericMaster(payload)
            CorosWireProtocol.CMD_HEADER_QUERY -> onHeaderQuery()
            CorosWireProtocol.CMD_BLOCK_REQUEST -> onBlockRequest(payload)
            CorosWireProtocol.CMD_BLOCK_ACK -> onBlockAck(payload)
        }
    }

    /** CONNECT_BOND reply (A2 §5): plain, unauthenticated SUCCESS; no trailing checksum (see [CorosWireFraming.encodeBindReply]). */
    private suspend fun onBind() {
        val stateAndVersion = (BOND_STATE_SUCCESS and 0x0F) or ((BOND_VERSION and 0x0F) shl 4)
        val word = ((BLE_MTU_WORD and 0x1F) shl 9) or (1 shl 15) // bleMtu=0 (keep packetSize=20); isCheckCmd=1 (keep checksums on).
        val payload = byteArrayOf(stateAndVersion.toByte()) +
            ByteArray(6) + // ble_mac: unused by the driver.
            ByteArray(8) + // union: unused (no auth path is exercised, D-004).
            byteArrayOf((word and 0xFF).toByte(), ((word ushr 8) and 0xFF).toByte())
        commandNotify.send(CorosWireFraming.encodeBindReply(payload))
        checksumEnabled = true
        // Device-initiated cmd 8 (A doc §5.3/§6): exercises the driver's passive time/battery reply.
        scope.launch { delay(CMD8_DELAY_MS); reply(CorosWireProtocol.CMD_BACKGROUND, byteArrayOf(0, CorosVirtualWatchIdentity.BATTERY_PERCENT.toByte())) }
    }

    /** DEVICE_PROFILE (cmd 176) reply: `[ret, (type,len,value)×]` — sport types, feature string, feature bits, protocol version (A2 §4). */
    private suspend fun onDeviceProfile() {
        val featureString = "COROS".toByteArray(Charsets.UTF_8)
        val payload = byteArrayOf(1) +
            byteArrayOf(0, 2, SPORT_TYPE_RUN.toByte(), SPORT_TYPE_BIKE.toByte()) +
            byteArrayOf(1, featureString.size.toByte()) + featureString +
            byteArrayOf(2, 4, 0, 0, 0, 0) +
            byteArrayOf(4, 2, 2, 0)
        reply(CorosWireProtocol.CMD_DEVICE_PROFILE, payload)
    }

    /** cmd 204: HRM_BROADCAST enable/disable (ack'd synchronously) and the live-sample stream (A doc §7). */
    private suspend fun onGenericMaster(payload: ByteArray) {
        val message = MasterSend.ADAPTER.decode(payload)
        val item = message.send_list.firstOrNull { it.cmd == CmdE.HRM_BROADCAST.value } ?: return
        val onoff = HrmBroadcastSwitch.ADAPTER.decode(item.extra_data).onoff
        reply(
            CorosWireProtocol.CMD_GENERIC_MASTER,
            SlaveAck(ack_list = listOf(SlaveAckCmd(cmd = CmdE.HRM_BROADCAST.value, protocol_ret = PROTOCOL_RET_SUCCESS))).encode(),
        )
        if (onoff == 1) armLiveHeartRate() else disarmLiveHeartRate()
    }

    private fun armLiveHeartRate() {
        if (liveHrJob?.isActive == true) return
        liveHrJob = scope.launch {
            var bpm = LIVE_HR_START
            while (true) {
                bpm = (bpm + LIVE_HR_STEP.random()).coerceIn(LIVE_HR_MIN, LIVE_HR_MAX)
                val sample = HrSample(sport_start_utc = 0, timestamp_s = (System.currentTimeMillis() / 1000).toInt(), heart_rate = bpm)
                val notifyItem = SlaveNotifyCmd(cmd = CmdE.HRM_BROADCAST.value, extra_data = sample.encodeByteString())
                reply(CorosWireProtocol.CMD_GENERIC_MASTER, SlaveNotify(notify_list = listOf(notifyItem)).encode())
                delay(LIVE_HR_INTERVAL_MS)
            }
        }
    }

    private fun disarmLiveHeartRate() {
        liveHrJob?.cancel()
        liveHrJob = null
    }

    /** cmd 186: one tag-88 `SynFileInfo` entry listing the one synthetic sport file (B §1.2). */
    private suspend fun onHeaderQuery() {
        val fileInfo = SynFileInfo(file_type = CorosWireProtocol.SPORT_FILE_TYPE, file_id_arr = listOf(SPORT_FILE_ID)).encode()
        val payload = ByteWriter()
            .u8(1) // status ok
            .u8(2) // magic
            .u8(1) // file_count
            .u8(1) // entry_count
            .u8(CorosWireProtocol.TAG_SYN_FILE_INFO)
            .u8(fileInfo.size)
            .bytes(fileInfo)
            .toByteArray()
        reply(CorosWireProtocol.CMD_HEADER_QUERY, payload)
    }

    /**
     * cmd 124: one block descriptor plus the block's data-channel bytes (B §1.4-§1.6). With one
     * file per data index, [dataIndex] alone resolves which bytes to serve — see this class's KDoc
     * for why this simulator does not need to parse the request's optional file/header trailer.
     */
    private suspend fun onBlockRequest(payload: ByteArray) {
        val reader = ByteReader(payload)
        val dataIndex = reader.u8()
        val offset = reader.s32le()
        // sync_mode(1) + now_device_seconds(4) + timezone(1) + version(1); trailer unused (see KDoc).
        val bytes = fileFor(dataIndex)
        if (bytes == null) {
            replyBlockDescriptor(dataIndex, offset, blockSize = 0, remaining = 0, crc16 = 0, status = 1, hasOriginal = false, nextHeader = null)
            return
        }
        val remaining = bytes.size - offset
        if (remaining <= 0) {
            replyBlockDescriptor(dataIndex, offset, blockSize = 0, remaining = 0, crc16 = 0, status = 0, hasOriginal = false, nextHeader = null)
            return
        }
        val thisBlockSize = minOf(BLOCK_SIZE, remaining)
        val blockBytes = bytes.copyOfRange(offset, offset + thisBlockSize)
        lastSentBlock[dataIndex] = blockBytes
        // Daily is never backed by a cmd 186 entry (B §1.9), so a real watch never hands it a
        // resumable header either — only the sport (tag-88) transfer gets one.
        val nextHeader = if (dataIndex == CorosWireProtocol.DATA_INDEX_SPORT_TAG) {
            SynBlockHeader(
                index = offset / BLOCK_SIZE,
                file_index = SPORT_FILE_ID,
                block_crc32 = CorosWireCrc.crc32Jam(blockBytes).toInt(),
                block_size = thisBlockSize,
            ).encode()
        } else {
            null
        }
        replyBlockDescriptor(dataIndex, offset, thisBlockSize, remaining, CorosWireCrc.crc16(blockBytes), status = 0, hasOriginal = false, nextHeader = nextHeader)
        sendDataChannelBytes(blockBytes)
    }

    /** cmd 125: re-sends the last block on a retry ack, otherwise just reports the next resume header (B §1.6). */
    private suspend fun onBlockAck(payload: ByteArray) {
        val reader = ByteReader(payload)
        val newOffset = reader.s32le()
        val status = reader.u8()
        val dataIndex = reader.u8()
        if (status == ACK_STATUS_RETRY) {
            lastSentBlock[dataIndex]?.let { sendDataChannelBytes(it) }
        }
        val totalSize = fileFor(dataIndex)?.size ?: 0
        val remaining = totalSize - newOffset
        val nextHeader = if (dataIndex == CorosWireProtocol.DATA_INDEX_SPORT_TAG && remaining > 0) {
            SynBlockHeader(index = newOffset / BLOCK_SIZE, file_index = SPORT_FILE_ID).encode()
        } else {
            null
        }
        val ackReply = ByteWriter().u8(0).u8(nextHeader?.size ?: 0)
        nextHeader?.let { ackReply.bytes(it) }
        reply(CorosWireProtocol.CMD_BLOCK_ACK, ackReply.toByteArray())
    }

    private fun fileFor(dataIndex: Int): ByteArray? = when (dataIndex) {
        CorosWireProtocol.DATA_INDEX_DAILY -> dailyBytes
        CorosWireProtocol.DATA_INDEX_SPORT_TAG -> sportBytes
        else -> null
    }

    private suspend fun sendDataChannelBytes(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + CorosWireProtocol.DATA_FRAGMENT_SIZE, bytes.size)
            dataNotify.send(bytes.copyOfRange(offset, end))
            offset = end
        }
    }

    private suspend fun replyBlockDescriptor(
        dataIndex: Int,
        dataAddress: Int,
        blockSize: Int,
        remaining: Int,
        crc16: Int,
        status: Int,
        hasOriginal: Boolean,
        nextHeader: ByteArray?,
    ) {
        val writer = ByteWriter()
            .u32le(dataAddress.toLong())
            .u16le(blockSize)
            .u32le(remaining.toLong())
            .u16le(crc16)
            .u8(status)
            .u8(CorosWireProtocol.DEFAULT_PACKET_SIZE)
            .u8(PACKET_COUNT_R)
            .u8(dataIndex)
            .u8(0) // supportIndex: NONE — data-channel fragments carry no per-fragment header bytes.
            .u8(if (hasOriginal) 1 else 0)
            .u8(nextHeader?.size ?: 0)
        nextHeader?.let { writer.bytes(it) }
        reply(CorosWireProtocol.CMD_BLOCK_REQUEST, writer.toByteArray())
    }

    private suspend fun reply(cmd: Int, payload: ByteArray) {
        for (packet in CorosWireFraming.encode(cmd, payload, checksumEnabled = checksumEnabled)) {
            commandNotify.send(packet)
        }
    }

    private companion object {
        const val SPORT_FILE_ID = 1
        const val BLOCK_SIZE = 256
        const val PACKET_COUNT_R = 4
        const val ACK_STATUS_RETRY = 0

        const val BOND_STATE_SUCCESS = 1
        const val BOND_VERSION = 2 // < 3: the driver never bumps packetSize off ble_mtu (A doc §2).
        const val BLE_MTU_WORD = 0

        const val SPORT_TYPE_RUN = 1
        const val SPORT_TYPE_BIKE = 2

        const val PROTOCOL_RET_SUCCESS = 1
        const val CMD8_DELAY_MS = 500L

        const val LIVE_HR_START = 70
        const val LIVE_HR_MIN = 58
        const val LIVE_HR_MAX = 112
        const val LIVE_HR_INTERVAL_MS = 2_000L
        val LIVE_HR_STEP = listOf(-3, -2, -1, 0, 1, 2, 3)
    }
}
