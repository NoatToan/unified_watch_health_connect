package com.unified.health.core.model

/**
 * The watch is showing a pairing code that the user has to type into the phone.
 *
 * The accepted digit count is [minLength]..[maxLength]: Garmin passkeys and the Bluetooth
 * PIN/passkey variants are exactly [maxLength] digits, which is why [minLength] defaults to
 * [maxLength], while Huawei/HiChain3 watches may show a 4–6 digit PIN ([minLength] < [maxLength]).
 * [minLength] must be in `1..maxLength`.
 */
data class PairingCodeRequest(
    val deviceName: String,
    val address: String,
    val maxLength: Int,
    val minLength: Int = maxLength,
) {
    init {
        require(minLength in 1..maxLength) { "minLength ($minLength) must be in 1..maxLength ($maxLength)" }
    }
}
