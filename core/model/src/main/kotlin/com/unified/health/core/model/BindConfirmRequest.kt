package com.unified.health.core.model

/**
 * Asks the user to confirm a code the watch is showing during out-of-band binding (e.g. Xiaomi's
 * bind confirmation). The UI shows [code] for [deviceAddress]; the user confirms or cancels.
 */
data class BindConfirmRequest(
    val deviceAddress: String,
    val code: String,
)
