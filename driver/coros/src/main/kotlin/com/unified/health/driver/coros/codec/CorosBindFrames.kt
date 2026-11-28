package com.unified.health.driver.coros.codec

import com.unified.health.core.ble.protocol.ByteReader
import com.unified.health.core.ble.protocol.ByteWriter
import com.unified.health.core.ble.protocol.MalformedPayloadException
import java.time.Instant

/** CONNECT_BOND (cmd 165 / 0xA5) request/response (A doc §4.1/§4.2, A2 §5 — A2 supersedes A's worked example). */
internal object CorosBindFrames {

    const val CMD = 0xA5
    const val REQUEST_SIZE = 17
    const val RESPONSE_SIZE = 17

    private const val PHONE_TYPE_ANDROID = 1
    private const val FLAG_TIME_FORMAT_12H = 0x01
    private const val FLAG_IMPERIAL = 0x02
    private const val FLAG_SUPPORT_AUTH = 0x20
    private const val IS_CHECK_CMD_BIT = 0x80

    /** `YfBtParamConfig.deviceSettings` default (A2 §6). */
    const val DEFAULT_CUSTOM_INFO = 7L

    /**
     * Builds the 17-byte `YfBtSystemBond` payload (A2 §5 table). `support_auth` and `is_check_cmd`
     * are always 1 (this driver never attempts the keyed-auth path, D-004); `cmd_reverse` is always 0.
     *
     * @param bondId 4 bytes from [CorosBondId.bondId].
     * @param now phone's current time; converted to the device epoch internally.
     * @param offsetSeconds current UTC offset in seconds (DST already applied by the caller).
     * @param is24Hour phone's preferred time format.
     * @param metric phone's preferred unit system.
     * @param language `DeviceLanguageType` ordinal (A2 §6); callers should fall back to `1` (English)
     *  for anything the watch's limited enum does not cover.
     */
    fun buildRequest(
        bondId: ByteArray,
        now: Instant,
        offsetSeconds: Int,
        is24Hour: Boolean,
        metric: Boolean,
        language: Int,
        customInfo: Long = DEFAULT_CUSTOM_INFO,
    ): ByteArray {
        require(bondId.size == 4) { "bondId must be 4 bytes, was ${bondId.size}" }
        var flags = FLAG_SUPPORT_AUTH
        if (!is24Hour) flags = flags or FLAG_TIME_FORMAT_12H
        if (!metric) flags = flags or FLAG_IMPERIAL
        return ByteWriter(REQUEST_SIZE)
            .u8(PHONE_TYPE_ANDROID)
            .bytes(bondId)
            .u32le(CorosTimePayloads.toDeviceEpochSeconds(now))
            .u8(CorosTimeZone.quarterHourByte(offsetSeconds))
            .u8(language)
            .u8(flags)
            .u32le(customInfo)
            .u8(IS_CHECK_CMD_BIT)
            .toByteArray()
    }

    /**
     * Parses the 17-byte `YfBtResultSystemBond` payload. Unlike most COROS replies this has **no**
     * leading `protocol_ret` byte (A2 §4.2 correction #4) — byte 0 is `bond_state`/`version` directly.
     */
    fun parseResponse(payload: ByteArray): CorosBindResponse {
        if (payload.size < RESPONSE_SIZE) {
            throw MalformedPayloadException("CONNECT_BOND response is ${payload.size} bytes, need $RESPONSE_SIZE")
        }
        val reader = ByteReader(payload)
        val stateAndVersion = reader.u8()
        val bleMac = reader.bytes(6)
        // Union `u` (A §4.2, A2 §5): `setting`/`userid`/`authState` share these 8 bytes. This driver
        // never attempts auth (D-004), so it is kept opaque rather than parsed into its 3 shapes.
        val unionRaw = reader.bytes(8)
        val word = reader.u16le()
        return CorosBindResponse(
            bondState = CorosBindState.fromWire(stateAndVersion and 0x0F),
            version = (stateAndVersion ushr 4) and 0x0F,
            bleMac = bleMac,
            vendorId = word and 0x3F,
            vendorLockMode = (word ushr 6) and 0x3,
            vendorLockState = (word ushr 8) and 0x1 != 0,
            bleMtu = (word ushr 9) and 0x1F,
            resOta = (word ushr 14) and 0x1 != 0,
            isCheckCmd = (word ushr 15) and 0x1 != 0,
            unionRaw = unionRaw,
        )
    }
}

internal data class CorosBindResponse(
    val bondState: CorosBindState,
    val version: Int,
    val bleMac: ByteArray,
    val vendorId: Int,
    val vendorLockMode: Int,
    val vendorLockState: Boolean,
    val bleMtu: Int,
    val resOta: Boolean,
    val isCheckCmd: Boolean,
    val unionRaw: ByteArray,
) {
    /** `ble_mac` is rendered reversed by the vendor app (A2 §5: "index 5 -> 0"). */
    fun macAddressString(): String = bleMac.reversed().joinToString(":") { "%02X".format(it) }
}

/** `DeviceBindState` (A doc §4.2; A2 §5 note on wire `15` decoding to `BEFORE_BIND`). */
internal sealed interface CorosBindState {
    val wireValue: Int

    data object Success : CorosBindState {
        override val wireValue = 1
    }

    /** Meaning unresolved in the evidence (A doc/A2 do not elaborate); treated as a safe failure, never as success. */
    data object Recovery : CorosBindState {
        override val wireValue = 0
    }

    /** 4-bit field cannot encode -1; wire value 15 decodes to this (A2 §5). */
    data object BeforeBind : CorosBindState {
        override val wireValue = 15
    }

    data object BondByOther : CorosBindState {
        override val wireValue = 2
    }

    data object Unactivated : CorosBindState {
        override val wireValue = 3
    }

    data object UnAuth : CorosBindState {
        override val wireValue = 4
    }

    data object AuthFailed : CorosBindState {
        override val wireValue = 5
    }

    data object NotPaired : CorosBindState {
        override val wireValue = 6
    }

    /** Any nibble value (7..14) with no documented meaning. */
    data class Unknown(override val wireValue: Int) : CorosBindState

    companion object {
        fun fromWire(raw: Int): CorosBindState = when (raw) {
            Success.wireValue -> Success
            Recovery.wireValue -> Recovery
            BeforeBind.wireValue -> BeforeBind
            BondByOther.wireValue -> BondByOther
            Unactivated.wireValue -> Unactivated
            UnAuth.wireValue -> UnAuth
            AuthFailed.wireValue -> AuthFailed
            NotPaired.wireValue -> NotPaired
            else -> Unknown(raw)
        }
    }
}

/**
 * Short, Vietnamese, user-facing text per [CorosBindState] (task brief example, adapted per
 * state). Never includes developer diagnostics (UUIDs, raw bytes) — those stay in logcat.
 */
internal fun CorosBindState.userMessage(): String = when (this) {
    CorosBindState.Success -> error("Success is not a failure state")
    CorosBindState.BondByOther ->
        "Đồng hồ COROS đang liên kết với ứng dụng COROS. Hãy huỷ liên kết trong ứng dụng COROS hoặc đặt lại đồng hồ, rồi kết nối lại."
    CorosBindState.UnAuth ->
        "Đồng hồ COROS yêu cầu xác thực mà ứng dụng này chưa hỗ trợ. Hãy huỷ liên kết trong ứng dụng COROS hoặc đặt lại đồng hồ, rồi kết nối lại."
    CorosBindState.AuthFailed ->
        "Xác thực với đồng hồ COROS thất bại. Hãy huỷ liên kết trong ứng dụng COROS hoặc đặt lại đồng hồ, rồi kết nối lại."
    CorosBindState.Unactivated ->
        "Đồng hồ COROS chưa được kích hoạt. Hãy kích hoạt đồng hồ bằng ứng dụng COROS, sau đó kết nối lại."
    CorosBindState.NotPaired ->
        "Không thể liên kết với đồng hồ COROS. Hãy thử kết nối lại."
    CorosBindState.Recovery, CorosBindState.BeforeBind, is CorosBindState.Unknown ->
        "Không thể liên kết với đồng hồ COROS (trạng thái ${this.wireValue} không xác định). Hãy thử kết nối lại hoặc đặt lại đồng hồ."
}
