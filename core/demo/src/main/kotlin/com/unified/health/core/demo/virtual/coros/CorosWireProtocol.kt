package com.unified.health.core.demo.virtual.coros

import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_NOTIFY
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_READ
import com.unified.health.core.ble.gatt.GattCharacteristic.Companion.PROPERTY_WRITE_NO_RESPONSE
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.scan.Advertisement
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Public identity of the simulated watch: the handful of facts `CorosWatchE2ETest` (in `:app`'s
 * androidTest, a different Gradle module) asserts against. Everything protocol-shaped stays
 * `internal` in [CorosWireProtocol] and the other `virtual/coros` files below.
 *
 * `NAME` is both a COROS recognition-table hit (`driver/coros`'s `CorosDeviceNames.matches` accepts
 * any `"COROS "`-prefixed name) *and* a `core:model` `WatchCatalog` hit
 * (`coros_pace_3`'s pattern `^COROS PACE 3(?: [0-9A-F]{6})?$`), so pairing it also exercises the
 * product-image lookup, per the task brief.
 */
object CorosVirtualWatchIdentity {
    const val ADDRESS = "02:DE:30:00:00:07"
    const val NAME = "COROS PACE 3 1A2B3C"
    const val MODEL = "PACE 3"
    const val FIRMWARE = "3.10.0"
    const val SERIAL = "CRSIM000007"
    const val BATTERY_PERCENT = 71
}

/**
 * Wire identifiers the simulated watch advertises/exposes, restating `driver/coros`'s own
 * (`internal`, different Gradle module) `CorosUuids`/cmd-id constants — see `GarminWireProtocol`'s
 * own class doc for why this is a restatement rather than a shared dependency: `:core:demo` depends
 * on no driver module's *business logic* (only on `:driver:coros-proto`'s pure message schemas, see
 * `core/demo/build.gradle.kts`).
 */
internal object CorosWireProtocol {

    /** V2 command channel (bind/time/device-profile/HR-broadcast), `rea-output/coros/spec/A_connection_transport.md` §2. */
    val COMMAND_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-77656C6F6F70")
    val COMMAND_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-77656C6F6F70")
    val COMMAND_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-77656C6F6F70")

    /** V2 data channel (sync/file transfer, cmd 124/125/186), same spec §2. */
    val DATA_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    val DATA_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val DATA_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")

    val COMMAND_WRITE_CHAR = GattCharacteristic(COMMAND_SERVICE, COMMAND_WRITE, PROPERTY_WRITE_NO_RESPONSE)
    val COMMAND_NOTIFY_CHAR = GattCharacteristic(COMMAND_SERVICE, COMMAND_NOTIFY, PROPERTY_NOTIFY)
    val DATA_WRITE_CHAR = GattCharacteristic(DATA_SERVICE, DATA_WRITE, PROPERTY_WRITE_NO_RESPONSE)
    val DATA_NOTIFY_CHAR = GattCharacteristic(DATA_SERVICE, DATA_NOTIFY, PROPERTY_NOTIFY)

    val MODEL_NUMBER_CHAR = GattCharacteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.MODEL_NUMBER, PROPERTY_READ)
    val SERIAL_NUMBER_CHAR = GattCharacteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.SERIAL_NUMBER, PROPERTY_READ)

    /** COROS stores its firmware string at the SIG "Hardware Revision String" (0x2A27), not 0x2A26 — see `CorosSession.readDeviceInfo`'s KDoc in `driver/coros`. */
    val HARDWARE_REVISION_CHAR = GattCharacteristic(StandardUuids.DEVICE_INFORMATION_SERVICE, StandardUuids.HARDWARE_REVISION, PROPERTY_READ)
    val BATTERY_LEVEL_CHAR = GattCharacteristic(StandardUuids.BATTERY_SERVICE, StandardUuids.BATTERY_LEVEL, PROPERTY_READ)

    fun advertisement(): Advertisement = Advertisement(
        address = CorosVirtualWatchIdentity.ADDRESS,
        name = CorosVirtualWatchIdentity.NAME,
        rssi = -48,
        // Both required V2 services present (A doc §2 "Required-layout rule") — a bonus recognition
        // signal on top of the name match (`CorosDriver.recognize`'s `RecognitionScore.VENDOR_SERVICE`).
        serviceUuids = setOf(COMMAND_SERVICE, DATA_SERVICE),
    )

    // --- Command ids ---
    const val CMD_CONNECT_BOND = 0xA5
    const val CMD_BACKGROUND = 8
    const val CMD_SYNC_TIME = 0x8C
    const val CMD_DEVICE_PROFILE = 176
    const val CMD_GENERIC_MASTER = 204
    const val CMD_HEADER_QUERY = 186
    const val CMD_BLOCK_REQUEST = 124
    const val CMD_BLOCK_ACK = 125

    /** `SyncParam.fileIndex` for every tag-88 (`SynFileInfo`) sport entry, verbatim (never literal 0) — D-117, `rea-output/coros/spec/qa/sport_index_ack.log` Q1. */
    const val DATA_INDEX_SPORT_TAG = 88
    const val DATA_INDEX_DAILY = 5
    const val SPORT_FILE_TYPE = 0
    const val TAG_SYN_FILE_INFO = 88

    const val DEFAULT_PACKET_SIZE = 20
    const val DATA_FRAGMENT_SIZE = 20
}

/**
 * COROS V2 command-channel framing: `[cmd u8][remaining u8][chunk]`, with an 8-bit running-sum
 * checksum appended to the last packet only while checksums are enabled (restates
 * `driver/coros`'s own `internal CorosFraming`/`CorosFrameReassembler`, A2 §3.1/§3.2).
 */
internal object CorosWireFraming {
    private const val HEADER_SIZE = 2

    /** 8-bit running sum over the original payload bytes only, mod 256. */
    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) sum = (sum + (b.toInt() and 0xFF)) and 0xFF
        return sum
    }

    fun encode(
        cmd: Int,
        payload: ByteArray,
        packetSize: Int = CorosWireProtocol.DEFAULT_PACKET_SIZE,
        checksumEnabled: Boolean = true,
    ): List<ByteArray> {
        val chunkSize = packetSize - HEADER_SIZE
        if (payload.isEmpty()) return listOf(byteArrayOf(cmd.toByte(), 0))
        val checksumByte = if (checksumEnabled) checksum(payload) else null
        val effectiveLength = payload.size + if (checksumByte != null) 1 else 0
        val packetCount = (effectiveLength + chunkSize - 1) / chunkSize
        return List(packetCount) { index ->
            val remaining = packetCount - 1 - index
            val chunkStart = index * chunkSize
            val chunkEnd = minOf(chunkStart + chunkSize, payload.size)
            val isLastPacket = index == packetCount - 1
            val out = ByteArrayOutputStream(HEADER_SIZE + chunkSize + 1)
            out.write(cmd)
            out.write(remaining)
            if (chunkStart < payload.size) out.write(payload, chunkStart, chunkEnd - chunkStart)
            if (isLastPacket && checksumByte != null) out.write(checksumByte)
            out.toByteArray()
        }
    }

    /**
     * CONNECT_BOND reply only (A2 §3.2): never carries a trailing checksum byte, even though
     * checksums default on pre-bind — the phone's own reassembler exempts cmd 0xA5 from the strip,
     * so a real watch's bind reply is the two header bytes plus the raw 17-byte payload, nothing else.
     */
    fun encodeBindReply(payload: ByteArray): ByteArray =
        byteArrayOf(CorosWireProtocol.CMD_CONNECT_BOND.toByte(), 0) + payload

    sealed interface FrameEvent {
        class Delivered(val cmd: Int, val payload: ByteArray) : FrameEvent
        data class ChecksumError(val cmd: Int) : FrameEvent
    }

    /**
     * Rebuilds command-channel messages from what the *phone* writes. Unlike
     * `driver/coros`'s own reassembler (which parses the *watch's* notifications and so defaults to
     * `applyBindExemption = true`), this side always strips a trailing checksum byte for a
     * single-packet message when checksums are enabled — nothing documents the cmd-0xA5 exemption
     * for a real watch's own receiver, and the bind *request*'s trailing byte is a genuine checksum
     * (see `driver/coros`'s `CorosFrameReassembler` KDoc, and its own test double `FakeCorosWatch`,
     * which makes the same choice for the same reason).
     */
    class FrameReassembler {
        private val buffers = HashMap<Int, ByteArrayOutputStream>()

        fun feed(packet: ByteArray, checksumEnabled: Boolean): FrameEvent? {
            if (packet.size < 2) return null
            val cmd = packet[0].toInt() and 0xFF
            val remaining = packet[1].toInt() and 0xFF

            if (packet.size <= 2) return FrameEvent.Delivered(cmd, ByteArray(0))

            if (remaining != 0) {
                buffers.getOrPut(cmd) { ByteArrayOutputStream() }.write(packet, 2, packet.size - 2)
                return null
            }

            val cache = buffers.remove(cmd)
            if (cache == null) {
                val body = packet.copyOfRange(2, packet.size)
                return if (!checksumEnabled || body.isEmpty()) {
                    FrameEvent.Delivered(cmd, body)
                } else {
                    FrameEvent.Delivered(cmd, body.copyOf(body.size - 1))
                }
            }

            if (!checksumEnabled) {
                cache.write(packet, 2, packet.size - 2)
                return FrameEvent.Delivered(cmd, cache.toByteArray())
            }
            cache.write(packet, 2, packet.size - 3)
            val expected = packet[packet.size - 1].toInt() and 0xFF
            val actual = checksum(cache.toByteArray())
            return if (expected == actual) FrameEvent.Delivered(cmd, cache.toByteArray()) else FrameEvent.ChecksumError(cmd)
        }
    }
}

/**
 * CRC-16/CCITT-FALSE (poly `0x1021`, seed [CCITT_FALSE_INIT] by default) and JAMCRC (reflected
 * IEEE CRC-32, poly `0xEDB88320`, init `0xFFFFFFFF`, no final XOR) — restates `driver/coros`'s own
 * `internal CorosDailyCrc16`/`CorosJamCrc32` (`B_sync_dataformats.md` §1.6, `C_daily_native.md` §1.2.3/§1.3/§7).
 */
internal object CorosWireCrc {
    const val CCITT_FALSE_INIT = 0xFFFF
    const val WHOLE_BLOB_INIT = 0x0000

    private const val POLY_16 = 0x1021
    private const val TOP_BIT_16 = 0x8000
    private const val MASK_16 = 0xFFFF

    fun crc16(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, init: Int = CCITT_FALSE_INIT): Int {
        var crc = init and MASK_16
        for (i in offset until offset + length) {
            crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and TOP_BIT_16 != 0) ((crc shl 1) xor POLY_16) and MASK_16 else (crc shl 1) and MASK_16
            }
        }
        return crc
    }

    // Reflected form of 0x04C11DB7.
    private const val POLY_32_REFLECTED = -0x12477ce0 // 0xEDB88320 as a signed Int.
    private val CRC32_TABLE: IntArray = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor POLY_32_REFLECTED else c ushr 1 }
        c
    }

    fun crc32Jam(data: ByteArray): Long {
        var crc = -1 // 0xFFFFFFFF
        for (b in data) crc = CRC32_TABLE[(crc xor b.toInt()) and 0xFF] xor (crc ushr 8)
        return crc.toLong() and 0xFFFFFFFFL
    }
}

/** Little-endian absolute-offset writes into an already-allocated [ByteArray] (block/struct layouts have sparse, non-sequential fields). */
internal fun ByteArray.putU8(offset: Int, value: Int) {
    this[offset] = value.toByte()
}

internal fun ByteArray.putU16LE(offset: Int, value: Int) {
    this[offset] = value.toByte()
    this[offset + 1] = (value ushr 8).toByte()
}

internal fun ByteArray.putU32LE(offset: Int, value: Long) {
    for (i in 0 until 4) this[offset + i] = (value ushr (i * 8)).toByte()
}

internal fun ByteArray.putU64LE(offset: Int, value: Long) {
    for (i in 0 until 8) this[offset + i] = (value ushr (i * 8)).toByte()
}

/** Writes [bitWidth] bits of [value] starting at [bitOffset], LSB-first — the exact inverse of `driver/coros`'s `ByteArray.bitsLE` reader. */
internal fun ByteArray.putBitsLE(bitOffset: Int, bitWidth: Int, value: Long) {
    for (i in 0 until bitWidth) {
        val bitIndex = bitOffset + i
        val byteIndex = bitIndex ushr 3
        if (byteIndex !in indices) continue
        val bit = ((value ushr i) and 1L).toInt()
        val mask = 1 shl (bitIndex and 7)
        this[byteIndex] = if (bit == 1) (this[byteIndex].toInt() or mask).toByte() else (this[byteIndex].toInt() and mask.inv()).toByte()
    }
}
