package com.unified.health.core.domain.repository

import com.unified.health.core.model.BindConfirmRequest
import kotlinx.coroutines.flow.StateFlow

/** UI side of the out-of-band bind confirmation prompt: show [request] when non-null, then answer with [submit] or [cancel]. */
interface BindConfirmBroker {
    val request: StateFlow<BindConfirmRequest?>
    fun submit()
    fun cancel()
}
