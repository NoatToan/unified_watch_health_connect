package com.unified.health.driver.xiaomi.auth

import com.unified.health.driver.xiaomi.transport.L2Frame
import com.unified.health.driver.xiaomi.transport.XiaomiLink
import com.unified.health.secret.api.XiaomiChannel
import com.unified.health.secret.api.XiaomiProbeData

/**
 * Bridges the plaintext MiWear link to the sealed secret-protocol Xiaomi bind.
 *
 * The bind happens before any session key exists, so every sealed exchange runs over the same
 * plaintext channel-1 primitive as the bind probe and local bind (protocol §7.1/§7.3 [V]:
 * `L2Frame.TYPE_PB_PLAINTEXT`, i.e. opCode [com.unified.health.driver.xiaomi.transport.XiaomiOpCode.WRITE]).
 * The sealed implementation does its own framing/parsing; this adapter only forwards bytes.
 */
internal class LinkXiaomiChannel(private val link: XiaomiLink) : XiaomiChannel {
    override suspend fun exchange(request: ByteArray, timeoutMs: Long): ByteArray =
        link.requestRaw(L2Frame.TYPE_PB_PLAINTEXT, request, timeoutMs)
}

/**
 * Converts the driver's decoded `ha0` probe into the public API type. [XiaomiProbeData]'s
 * constructor makes the defensive copy of [XiaomiBindProbe.deviceRandom], so the watch's bind
 * nonce is never shared with the sealed core by reference.
 */
internal fun XiaomiBindProbe.toSecretProbe(): XiaomiProbeData = XiaomiProbeData(
    verifyMode = verifyMode,
    oobMode = oobMode,
    serialNumber = serialNumber,
    mac = mac,
    model = model,
    did = did,
    deviceRandom = deviceRandom,
)
