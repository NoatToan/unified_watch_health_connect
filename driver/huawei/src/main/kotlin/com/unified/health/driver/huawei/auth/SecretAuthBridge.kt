package com.unified.health.driver.huawei.auth

import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.pairing.PairingCodeRequester
import com.unified.health.driver.huawei.codec.CipherMode
import com.unified.health.driver.huawei.codec.HuaweiCommand
import com.unified.health.driver.huawei.codec.LinkParameters
import com.unified.health.driver.huawei.codec.TlvCodec
import com.unified.health.driver.huawei.transport.HuaweiCommandChannel
import com.unified.health.secret.api.HuaweiAuthRequest
import com.unified.health.secret.api.HuaweiAuthResult
import com.unified.health.secret.api.HuaweiChannel
import com.unified.health.secret.api.SecretAuthCapability
import com.unified.health.secret.api.SecretCipherMode
import kotlinx.coroutines.withTimeout

/**
 * Maps the 0x0101 TLV 7 ("deviceSupportType") to the sealed-auth capability the watch needs.
 *
 * 4 → HiChain3, 1/3 → HiChain, 2/8 → HiChainLite; every other value is legacy HMAC, which the
 * sealed implementation does not advertise ([V] `cke.java:38-43`, HUAWEI_DEVICE_PROTOCOL.md §6.1-6.3;
 * the same mapping as [HuaweiAuthMode.candidatesFor]). Kept separate from [HuaweiAuthMode] because
 * the sealed API exposes one capability per shipped mechanism, not a preference list.
 */
internal fun capabilityFor(link: LinkParameters): SecretAuthCapability? = when (link.authType) {
    4 -> SecretAuthCapability.HUAWEI_HICHAIN3
    1, 3 -> SecretAuthCapability.HUAWEI_HICHAIN
    2, 8 -> SecretAuthCapability.HUAWEI_HICHAIN_LITE
    else -> null
}

/**
 * Adapts the driver's command channel to [HuaweiChannel] for the sealed auth implementation.
 *
 * The sealed API exchanges a bare TLV list: the payload is decoded into [HuaweiCommand] TLVs and
 * the reply's TLVs are re-encoded without its service/command prefix. Authentication runs before a
 * work key exists, so every exchange stays clear text (HUAWEI_DEVICE_PROTOCOL.md §6: 0x0113 for
 * legacy HMAC, 0x0133/0x012C/0x010E for HiChainLite, 0x0128 for the HiChain relay; [V] all are
 * plain commands). The caller-supplied timeout bounds the whole exchange, on top of the transport's
 * own per-attempt timeout.
 */
internal class TransportHuaweiChannel(
    private val transport: HuaweiCommandChannel,
) : HuaweiChannel {
    override suspend fun exchange(serviceId: Int, commandId: Int, payload: ByteArray, timeoutMs: Long): ByteArray {
        val command = HuaweiCommand(serviceId, commandId, TlvCodec.decode(payload))
        val response = withTimeout(timeoutMs) { transport.request(command) }
        return TlvCodec.encode(response.tlvs)
    }
}

/**
 * Builds the sealed-auth request from the live link and [context].
 *
 * @throws WearableProtocolException when the 0x0101 reply carried no RandA (TLV 5); the sealed
 *  implementation cannot produce a HiChain token without it.
 */
internal fun huaweiAuthRequest(
    link: LinkParameters,
    context: SessionContext,
    pairingCodes: PairingCodeRequester,
): HuaweiAuthRequest = HuaweiAuthRequest(
    address = context.address,
    // TODO(HW-03): SessionContext has no display name yet; pass it once core exposes one.
    deviceName = null,
    authVersion = link.authVersion,
    authType = link.authType,
    bondStatus = link.bondStatus,
    randA = link.randA ?: throw WearableProtocolException("Huawei link parameters are missing RandA (TLV 5)"),
    encryptionMethod = link.encryptionMethod,
    authKeyInfoFlag = link.authKeyInfoFlag,
    credentials = context.credentials,
    credentialWriter = context.credentialWriter,
    pairingCodes = pairingCodes,
)

/**
 * The sealed implementation's cipher choice mapped to the driver envelope mode; null keeps the
 * link's own choice (HiChain3 must use GCM, [V] `cjy.java:193` — the caller passes it as [fallback]).
 */
internal fun HuaweiAuthResult.cipherModeOr(fallback: CipherMode): CipherMode = when (cipherMode) {
    SecretCipherMode.AES_GCM -> CipherMode.AES_GCM
    SecretCipherMode.AES_CBC_PKCS5 -> CipherMode.AES_CBC_PKCS5
    null -> fallback
}
