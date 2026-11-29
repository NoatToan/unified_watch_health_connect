package com.unified.health.core.ble.pairing

import com.unified.health.core.model.BindConfirmRequest

/**
 * Asks the user to confirm a code the watch shows during out-of-band binding.
 *
 * Returns true when the user confirmed; false or an exception means the user cancelled. On
 * cancellation the caller must send the watch's cancel code instead of leaving it waiting.
 */
fun interface BindConfirmRequester {
    suspend fun confirm(request: BindConfirmRequest): Boolean
}
