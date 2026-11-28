package com.unified.health.driver.coros.testing

import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_NOTIFY
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_READ
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE_NO_RESPONSE
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.testing.FakeGattClient
import com.unified.health.core.testing.characteristic
import com.unified.health.driver.coros.CorosUuids
import com.unified.health.driver.coros.codec.CorosFrameEvent
import com.unified.health.driver.coros.codec.CorosFrameReassembler
import com.unified.health.driver.coros.codec.CorosFraming
import com.unified.health.driver.coros.codec.CorosJamCrc32
import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16
import com.unified.health.driver.coros.codec.sync.CorosBlockAckCodec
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
import com.unified.health.driver.coros.proto.SynFileType
import com.unified.health.driver.coros.proto.SynRecordInfo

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

    // --- Sync scripting (cmd 186 header query / cmd 124 block request / cmd 125 block ack / data channel) ---

    /** `(file_type=0, file_id)` entries reported on cmd 186 (tag 88 `SynFileInfo.file_id_arr`); empty = no sport files. */
    var sportFileIds: List<Int> = emptyList()
        private set

    /** Complete file bytes served over 124/125, keyed by `file_id` (sport, `data_index = `[DATA_INDEX_SPORT_FILE] always). */
    private val sportFiles = mutableMapOf<Int, ByteArray>()

    /**
     * Complete file bytes served over 124/125 for a non-tag-88 cmd 186 entry (a record,
     * `rea-output/coros/spec/qa/sport_index_ack.log`'s "any other tag" case), keyed by `data_index` itself —
     * unlike [sportFiles], there is no separate file id: a record entry's `data_index` *is* its
     * whole identity, resolved purely by a `SynBlockHeader` once one exists, never a
     * `DeviceFileInfo`. Populated by [addRecordEntry] (bare, for [CorosBlockTransfer]-level tests)
     * or [addSportRecordEntry] (also advertised on the next cmd 186 reply, for [CorosFileSync]-level
     * tests).
     */
    private val recordEntries = mutableMapOf<Int, ByteArray>()

    /** One cmd 186 "record" (non-tag-88) entry to advertise on the next header query reply. */
    private data class RecordEntryAdvert(val tag: Int, val header: SynBlockHeader)

    /** Record entries (any tag other than 88) reported on the next cmd 186 reply; empty = none. */
    private var recordEntryAdverts: List<RecordEntryAdvert> = emptyList()

    /** Served on data index 5 (daily); no header query precedes it (§1.9). */
    var dailyBytes: ByteArray = ByteArray(0)

    /** Block size used when answering cmd 124; small by default so tests don't need huge payloads. */
    var blockSize: Int = 64

    /** `packet_number_receive` (R): how many data-channel fragments the driver should ack every round. */
    var packetCountR: Int = 4

    /** Every cmd 186 request's stored per-index headers (parsed), in order — for incremental-sync assertions. */
    val headerQueriesSeen = mutableListOf<Map<Int, ByteArray>>()

    /** Every data-channel ack (the raw byte(s) the driver wrote to [dataWrite]), in order. */
    val dataChannelAcks = mutableListOf<ByteArray>()

    /**
     * Forces the next [forceCrcFailures] data-channel deliveries (an initial send counts, each
     * retry-resend after a `ACK_STATUS_RETRY` also counts) to be corrupted (one flipped byte), for
     * CRC-retry tests; decrements on every delivery regardless of which block it belongs to.
     */
    var forceCrcFailures: Int = 0

    /**
     * When `true`, the *next* cmd 124 response reports `has_original = 1` (block_exsit skip, brief
     * item 2c) and sends no data-channel bytes for that round; consumed (reset to `false`) once used.
     */
    var forceBlockExsitOnce: Boolean = false

    private class Transfer(val bytes: ByteArray, val fileId: Int?) {
        var lastSentBlock: ByteArray = ByteArray(0)
    }

    /** Keyed by `dataIndex`: only one file is ever in flight per index at a time, like the real protocol. */
    private val transfers = mutableMapOf<Int, Transfer>()

    /** Registers a sport file the watch will answer file-id/header-variant 124 requests for. */
    fun addSportFile(fileId: Int, bytes: ByteArray) {
        sportFileIds = sportFileIds + fileId
        sportFiles[fileId] = bytes
    }

    /**
     * Registers a record-entry file the watch will answer at `data_index = dataIndex` (identified
     * purely by a `SynBlockHeader`, never a `DeviceFileInfo`) — unlike [addSportFile], this does not
     * surface through a cmd 186 `SynFileInfo`/tag-88 reply, matching the real protocol's "any other
     * tag" shape (`rea-output/coros/spec/qa/sport_index_ack.log`).
     */
    fun addRecordEntry(dataIndex: Int, bytes: ByteArray) {
        recordEntries[dataIndex] = bytes
    }

    /**
     * Advertises a `file_type = SPORT` record entry (any tag other than 88, e.g. 89 or a plain
     * record tag like 3) on the next cmd 186 reply as a `SynRecordInfo` carrying [header] whole, and
     * registers [bytes] to serve for it — [CorosFileSync] should build a work item for this and
     * download it exactly like a tag-88 file (`rea-output/coros/spec/qa/sport_index_ack.log` Q1).
     */
    fun addSportRecordEntry(tag: Int, header: SynBlockHeader, bytes: ByteArray) {
        require(header.file_type == SynFileType.SYN_FILE_TYPE_SPORT.value) { "header.file_type must be SPORT (0), was ${header.file_type}" }
        recordEntryAdverts = recordEntryAdverts + RecordEntryAdvert(tag, header)
        addRecordEntry(tag, bytes)
    }

    /**
     * Advertises a non-sport record entry (e.g. `file_type = SYSINFO_RECORD`) on the next cmd 186
     * reply, with no backing bytes at all — [CorosFileSync] must skip it without ever sending a cmd
     * 124/125 for this tag.
     */
    fun addNonSportRecordEntry(tag: Int, fileType: Int) {
        require(fileType != SynFileType.SYN_FILE_TYPE_SPORT.value) { "fileType must not be SPORT (0) for a non-sport entry" }
        recordEntryAdverts = recordEntryAdverts + RecordEntryAdvert(tag, SynBlockHeader(file_type = fileType))
    }

    // `applyBindExemption = false`: this reassembler parses what the *phone* wrote (a bind
    // *request*), not the bind *response* A2 §3.2 documents the exemption for — see its KDoc.
    private val reassembler = CorosFrameReassembler(applyBindExemption = false)
    private var checksumEnabled = true // Pre-bind default (A doc §5.1).

    init {
        gatt.onWrite = { characteristic, value -> onWrite(characteristic, value) }
    }

    private fun onWrite(characteristic: GattCharacteristic, value: ByteArray) {
        if (characteristic == dataWrite) {
            dataChannelAcks += value
            return
        }
        if (characteristic != commandWrite) return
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
            CMD_HEADER_QUERY -> onHeaderQuery(payload)
            CMD_BLOCK_REQUEST -> onBlockRequest(payload)
            CMD_BLOCK_ACK -> onBlockAck(payload)
        }
    }

    private fun onHeaderQuery(payload: ByteArray) {
        headerQueriesSeen += parseStoredHeaders(payload)
        // Each entry is `tag(u8) + len(u8) + payload`; a tag-88 SynFileInfo (if any sport files are
        // registered) always comes first, then one entry per advertised record (any other tag).
        val entries = mutableListOf<ByteArray>()
        if (sportFileIds.isNotEmpty()) {
            val fileInfo = SynFileInfo(file_type = SPORT_FILE_TYPE, file_id_arr = sportFileIds).encode()
            entries += ByteWriter(2 + fileInfo.size).u8(DATA_INDEX_SPORT_FILE).u8(fileInfo.size).bytes(fileInfo).toByteArray()
        }
        recordEntryAdverts.forEach { advert ->
            val recordInfo = SynRecordInfo(block_header = advert.header).encode()
            entries += ByteWriter(2 + recordInfo.size).u8(advert.tag).u8(recordInfo.size).bytes(recordInfo).toByteArray()
        }
        val writer = ByteWriter().u8(1).u8(2) // status ok, magic
        writer.u8(sportFileIds.size + recordEntryAdverts.size).u8(entries.size) // file_count, entry_count
        entries.forEach { writer.bytes(it) }
        reply(CMD_HEADER_QUERY, writer.toByteArray())
    }

    private fun parseStoredHeaders(payload: ByteArray): Map<Int, ByteArray> {
        val reader = ByteReader(payload)
        reader.u8() // sum_cmd
        reader.skip(reader.u8()) // n_types, type[n_types]
        if (!reader.hasRemaining) return emptyMap()
        val nHeaders = reader.u8()
        val result = linkedMapOf<Int, ByteArray>()
        repeat(nHeaders) {
            val fileIndex = reader.u8()
            result[fileIndex] = reader.bytes(reader.u8())
        }
        return result
    }

    private fun onBlockRequest(payload: ByteArray) {
        val reader = ByteReader(payload)
        val dataIndex = reader.u8()
        val offset = reader.s32le()
        reader.skip(SYNC_MODE_NOW_TZ_VERSION_SIZE)
        var fileId: Int? = null
        if (reader.hasRemaining) {
            fileId = if (reader.remaining == FILE_VARIANT_SIZE) {
                reader.s32le() // file_type, ignored (this fake only ever serves type 0).
                reader.s32le()
            } else {
                val header = runCatching { SynBlockHeader.ADAPTER.decode(reader.bytes(reader.u8())) }.getOrNull()
                header?.file_index
            }
        }
        // A request carrying neither a resolvable file id nor a header falls back to whichever file
        // is already in progress for this data index — the real app keeps one DeviceFileInfo alive
        // for a sport transaction's whole life (CorosBlockTransfer's own KDoc on the fix this fake
        // exists to exercise), so this fake must remember it the same way across several requests.
        if (fileId == null) fileId = transfers[dataIndex]?.fileId

        // data_index is the cmd 186 entry's own tag (rea-output/coros/spec/qa/sport_index_ack.log): 88 for every
        // tag-88 sport file regardless of file_id (DATA_INDEX_SPORT_FILE below resolves it by fileId
        // instead), the literal 5 for daily, and a record entry's own tag otherwise — notably NOT 0,
        // which this fake must reject the same way a real watch would (no file is registered there).
        val bytes = when (dataIndex) {
            DATA_INDEX_DAILY -> dailyBytes
            DATA_INDEX_SPORT_FILE -> fileId?.let { sportFiles[it] }
            else -> recordEntries[dataIndex]
        }
        if (bytes == null) {
            replyBlockDescriptor(dataIndex, offset, 0, 0, 0, status = 1, hasOriginal = false, nextHeader = null)
            return
        }
        transfers.getOrPut(dataIndex) { Transfer(bytes, fileId) }

        val remaining = bytes.size - offset
        if (remaining <= 0) {
            replyBlockDescriptor(dataIndex, offset, 0, 0, 0, status = 0, hasOriginal = false, nextHeader = null)
            return
        }
        val thisBlockSize = minOf(blockSize, remaining)

        if (forceBlockExsitOnce) {
            forceBlockExsitOnce = false
            val nextHeader = SynBlockHeader(index = offset / blockSize, file_index = fileId ?: 0).encode()
            replyBlockDescriptor(dataIndex, offset, thisBlockSize, remaining, 0, status = 0, hasOriginal = true, nextHeader = nextHeader)
            return // block_exsit skip: no data-channel bytes this round.
        }

        val blockBytes = bytes.copyOfRange(offset, offset + thisBlockSize)
        transfers.getValue(dataIndex).lastSentBlock = blockBytes
        val crc32 = CorosJamCrc32.compute(blockBytes)
        val nextHeader = SynBlockHeader(
            index = offset / blockSize,
            file_index = fileId ?: 0,
            block_crc32 = crc32.toInt(),
            block_size = thisBlockSize,
        ).encode()
        replyBlockDescriptor(dataIndex, offset, thisBlockSize, remaining, CorosDailyCrc16.compute(blockBytes), status = 0, hasOriginal = false, nextHeader = nextHeader)
        sendDataChannelBytes(blockBytes)
    }

    private fun onBlockAck(payload: ByteArray) {
        val reader = ByteReader(payload)
        val newOffset = reader.s32le()
        val status = reader.u8()
        val dataIndex = reader.u8()
        val transfer = transfers[dataIndex]
        if (status == CorosBlockAckCodec.ACK_STATUS_RETRY && transfer != null) {
            sendDataChannelBytes(transfer.lastSentBlock)
        }
        val remaining = (transfer?.bytes?.size ?: 0) - newOffset
        // file_index must round-trip here too: it is how a LATER request that only carries this
        // header (no file_type/file_id of its own) still resolves back to the right sport file.
        val nextHeader = if (transfer != null && remaining > 0) {
            SynBlockHeader(index = newOffset / blockSize, file_index = transfer.fileId ?: 0).encode()
        } else {
            null
        }
        reply(CMD_BLOCK_ACK, ByteWriter().u8(0).u8(nextHeader?.size ?: 0).apply { nextHeader?.let { bytes(it) } }.toByteArray())
    }

    private fun sendDataChannelBytes(bytes: ByteArray) {
        val toSend = if (forceCrcFailures > 0) {
            forceCrcFailures--
            corrupt(bytes)
        } else {
            bytes
        }
        var offset = 0
        while (offset < toSend.size) {
            val end = minOf(offset + DATA_FRAGMENT_SIZE, toSend.size)
            gatt.notify(dataNotify, toSend.copyOfRange(offset, end))
            offset = end
        }
    }

    private fun corrupt(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        return bytes.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
    }

    private fun replyBlockDescriptor(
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
            .u8(DEFAULT_PACKET_SIZE_HINT)
            .u8(packetCountR)
            .u8(dataIndex)
            .u8(0) // supportIndex: NONE (no per-fragment header bytes).
            .u8(if (hasOriginal) 1 else 0)
            .u8(nextHeader?.size ?: 0)
        nextHeader?.let { writer.bytes(it) }
        reply(CMD_BLOCK_REQUEST, writer.toByteArray())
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
        // The phone only ever writes a MasterSend here (never a SlaveAck/SlaveNotify-shaped
        // payload), so there is no ack-vs-notify ambiguity to resolve on this side: decode it
        // directly, unlike CorosSlaveMessageCodec (which the driver uses for the opposite
        // direction, where that ambiguity is real — see its KDoc).
        val message = MasterSend.ADAPTER.decode(payload)
        val item = message.send_list.firstOrNull { it.cmd == CmdE.HRM_BROADCAST.value } ?: return
        lastHrmOnoff = HrmBroadcastSwitch.ADAPTER.decode(item.extra_data).onoff
        val ret = hrBroadcastAckRet ?: return
        reply(CMD_GENERIC_MASTER, SlaveAck(ack_list = listOf(SlaveAckCmd(cmd = CmdE.HRM_BROADCAST.value, protocol_ret = ret))).encode())
    }

    /** Pushes a device-initiated cmd 8 (BACKGROUND) notification; the driver must reply with the time. */
    fun sendCmd8(reserved: Int = 0, batteryPercent: Int = 50) {
        reply(CMD_BACKGROUND, byteArrayOf(reserved.toByte(), batteryPercent.toByte()))
    }

    /** Pushes an unsolicited live HR sample (SlaveNotify-shaped cmd 204). */
    fun sendHrSample(heartRate: Int, timestampSeconds: Long = 0L, sportStartUtc: Long = 0L) {
        val sample = HrSample(sport_start_utc = sportStartUtc.toInt(), timestamp_s = timestampSeconds.toInt(), heart_rate = heartRate)
        val notifyItem = SlaveNotifyCmd(cmd = CmdE.HRM_BROADCAST.value, extra_data = sample.encodeByteString())
        reply(CMD_GENERIC_MASTER, SlaveNotify(notify_list = listOf(notifyItem)).encode())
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
        const val CMD_HEADER_QUERY = 186
        const val CMD_BLOCK_REQUEST = 124
        const val CMD_BLOCK_ACK = 125

        /**
         * `data_index` for every tag-88 (`SynFileInfo`) sport file, regardless of `file_id` — also the
         * cmd 186 reply entry's own tag (the two are the same number; `rea-output/coros/spec/qa/sport_index_ack.log`).
         * Not `0`: an earlier version of this fake (and the driver) used the wrong constant for this.
         */
        const val DATA_INDEX_SPORT_FILE = 88
        const val DATA_INDEX_DAILY = 5
        private const val PACKET_SIZE = 20

        private const val SPORT_FILE_TYPE = 0

        /** `sync_mode(1) + now_device_seconds(4) + timezone_15min(1) + version(1)`, the fixed middle of a cmd 124 request. */
        private const val SYNC_MODE_NOW_TZ_VERSION_SIZE = 7

        /** The file variant's fixed size: `file_type i32 + file_id i32`. */
        private const val FILE_VARIANT_SIZE = 8
        private const val DEFAULT_PACKET_SIZE_HINT = 20
        private const val DATA_FRAGMENT_SIZE = 20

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
