package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.MalformedPayloadException

/**
 * DEVICE_PROFILE (cmd 176 / 0xB0) request/response (A doc §6, A2 §4). The request is the literal
 * type-id byte list (no TLV wrapper); the reply is `[ret, (type u8, len u8, value…)×]`.
 *
 * Only types 0/1/2/4 are requested and parsed (sport types, feature string, feature bits, protocol
 * version) — the model/serial/firmware/hardware strings do **not** come from this command (A2 §4:
 * "It returns no model/serial/firmware/hardware"); those stay on the SIG Device Information service.
 */
internal object CorosDeviceProfileCodec {

    const val TYPE_SPORT_TYPES = 0
    const val TYPE_FEATURE_STRING = 1
    const val TYPE_FEATURE_BITS = 2
    const val TYPE_PROTOCOL_VERSION = 4

    /** The exact 4 type bytes the app requests (A doc §6, §9). */
    val REQUEST_TYPES: ByteArray = byteArrayOf(
        TYPE_SPORT_TYPES.toByte(),
        TYPE_FEATURE_STRING.toByte(),
        TYPE_FEATURE_BITS.toByte(),
        TYPE_PROTOCOL_VERSION.toByte(),
    )

    /** @param ret the reply's own leading status byte; `1` observed meaning success elsewhere in the protocol (A doc §5.2), unconfirmed for this command specifically. */
    fun parse(payload: ByteArray): CorosDeviceProfile {
        if (payload.isEmpty()) throw MalformedPayloadException("DEVICE_PROFILE reply is empty")
        val reader = ByteReader(payload)
        val ret = reader.u8()
        var sportTypes: List<Int> = emptyList()
        var featureString: String? = null
        var featureBits: ByteArray? = null
        var protocolVersion: Int? = null
        val raw = LinkedHashMap<Int, ByteArray>()
        while (reader.hasRemaining) {
            if (reader.remaining < 2) {
                throw MalformedPayloadException("DEVICE_PROFILE reply has a truncated (type,len) entry")
            }
            val type = reader.u8()
            val length = reader.u8()
            val value = reader.bytes(length)
            raw[type] = value
            when (type) {
                TYPE_SPORT_TYPES -> sportTypes = value.map { it.toInt() and 0xFF }
                TYPE_FEATURE_STRING -> featureString = String(value, Charsets.UTF_8)
                TYPE_FEATURE_BITS -> featureBits = value
                TYPE_PROTOCOL_VERSION -> if (value.size >= 2) {
                    protocolVersion = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8)
                }
            }
        }
        return CorosDeviceProfile(ret, sportTypes, featureString, featureBits, protocolVersion, raw)
    }
}

/**
 * Parsed DEVICE_PROFILE (cmd 176) reply. [featureBits] is kept raw: TS decides what to do with it
 * (word/bit mapping below is for TS, e.g. [hasFeature] with [DYNAMIC_HEART_RATE_FEATURE_INDEX]) —
 * this driver (TT) does not gate anything on it itself.
 */
internal data class CorosDeviceProfile(
    val ret: Int,
    val sportTypes: List<Int>,
    val featureString: String?,
    val featureBits: ByteArray?,
    val protocolVersion: Int?,
    /** Every `(type, value)` entry seen, including unrecognised types, for forward compatibility. */
    val rawEntries: Map<Int, ByteArray>,
) {
    /**
     * `featureBits` is a little-endian `u32` word array; bit `b` (0..31) of word `w` is
     * `FunctionCode` index `32*w + b + 1` (1-based). Verified by re-reading the recovered dispatch
     * (`YfBtDeviceContext.java:456-464`, `FunctionCode.java`) — see [DYNAMIC_HEART_RATE_FEATURE_INDEX].
     */
    fun hasFeature(featureIndex1Based: Int): Boolean {
        val bits: ByteArray = featureBits ?: return false
        val zeroBased = featureIndex1Based - 1
        if (zeroBased < 0) return false
        val word = zeroBased / 32
        val bit = zeroBased % 32
        val byteOffset = word * 4
        if (byteOffset + bit / 8 >= bits.size) return false
        val byteValue = bits[byteOffset + bit / 8].toInt() and 0xFF
        return byteValue and (1 shl (bit % 8)) != 0
    }

    companion object {
        /**
         * `FunctionCode.DYNAMIC_HEART_RATE` = index 8 → word 0, bit 7, mask `0x80` (DeepSeek re-read
         * of `FunctionCode.java:1256,284-290` + `YfBtDeviceContext.java:456-464`, 2026-11-28). In the
         * stock app this bit only gates a *daily-data* dynamic-HR file read (`pc/c.java:71-110`), not
         * live BLE broadcast — nothing in the recovered 204/205 path consults it. TS (which owns the
         * daily sync engine) is the intended consumer; TT only stores the raw bits.
         */
        const val DYNAMIC_HEART_RATE_FEATURE_INDEX = 8
    }
}
