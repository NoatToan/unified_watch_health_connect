package com.unified.health.secret.api

import com.unified.health.core.ble.driver.CredentialReader
import com.unified.health.core.ble.driver.CredentialWriter
import com.unified.health.core.ble.pairing.BindConfirmRequester
import com.unified.health.core.ble.pairing.PairingCodeRequester
import com.unified.health.core.model.CloudBindSession
import com.unified.health.core.model.WearableVendor

/**
 * Vendor authentication/bind support supplied by the secret-protocol implementation.
 *
 * The real implementation is kept sealed (encrypted) outside the repository history and unsealed
 * into `:secret-protocol:impl` only for an authorized build; this module publishes just the stable
 * contract, so the rest of the app compiles without it. Keys, work keys and account material
 * handled here must never be logged.
 *
 * Implementations are Hilt contributions: bind each one into `Set<SecretAuth>` with
 * `@Binds @IntoSet`, and select one at runtime with [select].
 */
interface SecretAuth {
    /** Vendors this implementation can serve. */
    val vendors: Set<WearableVendor>

    /** Stable id of the implementation, used in diagnostics and [UnsupportedSecretAuthException]. */
    val implementationId: String

    /** Selection order when several implementations serve the same vendor/capability; higher wins. */
    val priority: Int get() = 100

    /** Operations this implementation really provides. The plaintext stub advertises none. */
    val capabilities: Set<SecretAuthCapability> get() = emptySet()

    /**
     * Runs the Huawei authentication handshake over [channel]. The sealed implementation keeps the
     * protocol and keys encrypted; nothing in [request] or the returned work key may be logged.
     */
    suspend fun huaweiAuth(channel: HuaweiChannel, request: HuaweiAuthRequest): HuaweiAuthResult =
        throw UnsupportedSecretAuthException(implementationId, "Huawei auth")

    /**
     * Runs the Xiaomi cloud-assisted bind over [channel]. The sealed implementation keeps the
     * protocol and keys encrypted; nothing in [request] or the returned token may be logged.
     */
    suspend fun xiaomiBind(channel: XiaomiChannel, request: XiaomiBindRequest): XiaomiBindResult =
        throw UnsupportedSecretAuthException(implementationId, "Xiaomi bind")
}

/**
 * A vendor authentication/bind variant a [SecretAuth] implementation can perform. A capability is
 * advertised only when the sealed impl really implements it, so the stub never matches a selection.
 */
enum class SecretAuthCapability {
    /** Huawei HiChain 3 (newer watch generations). */
    HUAWEI_HICHAIN3,

    /** Huawei HiChain. */
    HUAWEI_HICHAIN,

    /** Huawei HiChain Lite. */
    HUAWEI_HICHAIN_LITE,

    /** Legacy Huawei authentication with an empty CAK. */
    HUAWEI_LEGACY_EMPTY_CAK,

    /** Xiaomi PSK cloud-assisted bind. */
    XIAOMI_PSK_BIND,
}

/**
 * Returns the highest-[SecretAuth.priority] implementation that serves [vendor] and advertises
 * [capability], or null when none does. The plaintext stub advertises no capability, so it is
 * never selected.
 */
fun Set<SecretAuth>.select(vendor: WearableVendor, capability: SecretAuthCapability): SecretAuth? =
    asSequence().filter { vendor in it.vendors && capability in it.capabilities }.maxByOrNull { it.priority }

/** Thrown when a [SecretAuth] implementation is asked for an operation it does not provide. */
class UnsupportedSecretAuthException(implementationId: String, operation: String) :
    Exception("$implementationId does not implement $operation")

/** Vendor-specific frame exchange over an already-connected Huawei BLE link, supplied by the caller. */
interface HuaweiChannel {
    /**
     * Sends [payload] as service [serviceId] / command [commandId] and returns the device reply.
     * The sealed implementation supplies the framing/encryption; callers must not log payloads.
     */
    suspend fun exchange(serviceId: Int, commandId: Int, payload: ByteArray, timeoutMs: Long = 10_000): ByteArray
}

/** Block cipher mode the sealed Huawei authentication uses for the session work key. */
enum class SecretCipherMode { AES_CBC_PKCS5, AES_GCM }

/**
 * Inputs for [SecretAuth.huaweiAuth], built by the Huawei driver from the live handshake and the
 * user's stored credentials. [randA] and the credential readers carry key material: never log them.
 */
class HuaweiAuthRequest(
    val address: String,
    val deviceName: String?,
    val authVersion: Int,
    val authType: Int,
    val bondStatus: Int?,
    val randA: ByteArray,
    val encryptionMethod: Int,
    val authKeyInfoFlag: Int?,
    val credentials: CredentialReader,
    val credentialWriter: CredentialWriter,
    val pairingCodes: PairingCodeRequester,
) {
    override fun toString(): String =
        "HuaweiAuthRequest(address=$address, authVersion=$authVersion, authType=$authType, bondStatus=$bondStatus)"
}

/**
 * Output of [SecretAuth.huaweiAuth]. [workKey] is a defensive copy of the session key; keep it in
 * memory only, never log it. [toString] is redacted.
 */
class HuaweiAuthResult(
    workKey: ByteArray,
    val cipherMode: SecretCipherMode? = null,
    val ivCounterSeed: Long? = null,
) {
    val workKey: ByteArray = workKey.copyOf()

    override fun toString(): String = "HuaweiAuthResult(<redacted ${workKey.size} bytes>, cipherMode=$cipherMode)"
}

/** Vendor-specific frame exchange over an already-connected Xiaomi BLE link, supplied by the caller. */
interface XiaomiChannel {
    /**
     * Sends [request] and returns the device reply. The sealed implementation supplies the
     * framing/encryption; callers must not log payloads.
     */
    suspend fun exchange(request: ByteArray, timeoutMs: Long = 15_000): ByteArray
}

/**
 * Values read from the watch during the Xiaomi bind probe. [deviceRandom] is a defensive copy of
 * device randomness: never log it. [toString] prints only its size.
 */
class XiaomiProbeData(
    val verifyMode: Int,
    val oobMode: Int?,
    val serialNumber: String?,
    val mac: String?,
    val model: String?,
    val did: String?,
    deviceRandom: ByteArray?,
) {
    val deviceRandom: ByteArray? = deviceRandom?.copyOf()

    override fun toString(): String =
        "XiaomiProbeData(verifyMode=$verifyMode, oobMode=$oobMode, mac=$mac, model=$model, did=$did, " +
            "deviceRandom=${deviceRandom?.size ?: 0} bytes)"
}

/**
 * Inputs for [SecretAuth.xiaomiBind]. [account] is present when the flow needs the vendor cloud
 * session; the credential readers and probe carry key material that must never be logged.
 */
class XiaomiBindRequest(
    val address: String,
    val deviceName: String?,
    val userId: String,
    val appDeviceId: String,
    val probe: XiaomiProbeData,
    val account: CloudBindSession?,
    val credentials: CredentialReader,
    val credentialWriter: CredentialWriter,
    val oobConfirmation: BindConfirmRequester,
) {
    override fun toString(): String =
        "XiaomiBindRequest(address=$address, userId=$userId, probe=$probe, account=${account != null})"
}

/**
 * Output of [SecretAuth.xiaomiBind]. [token] is a defensive copy of the bind token; keep it in
 * memory only, never log it. [toString] is redacted.
 */
class XiaomiBindResult(
    token: ByteArray?,
    val userId: String? = null,
    val bound: Boolean = true,
) {
    val token: ByteArray? = token?.copyOf()

    override fun toString(): String = "XiaomiBindResult(bound=$bound, <redacted>)"
}
