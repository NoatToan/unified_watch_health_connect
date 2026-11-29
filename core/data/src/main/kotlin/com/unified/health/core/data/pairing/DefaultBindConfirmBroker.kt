package com.unified.health.core.data.pairing

import com.unified.health.core.ble.pairing.BindConfirmRequester
import com.unified.health.core.domain.repository.BindConfirmBroker
import com.unified.health.core.model.BindConfirmRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class DefaultBindConfirmBroker @Inject constructor() : BindConfirmBroker, BindConfirmRequester {

    private val current = MutableStateFlow<BindConfirmRequest?>(null)
    private val lock = Any()
    @Volatile private var pending: CompletableDeferred<Boolean>? = null

    override val request: StateFlow<BindConfirmRequest?> = current.asStateFlow()

    override suspend fun confirm(request: BindConfirmRequest): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val replaced = synchronized(lock) {
            val previous = pending
            pending = deferred
            current.value = request
            previous
        }
        // A stale prompt is answered "cancel" so its caller sends the watch's cancel code.
        replaced?.complete(false)
        return try {
            deferred.await()
        } finally {
            synchronized(lock) {
                if (pending === deferred) {
                    pending = null
                    current.value = null
                }
            }
        }
    }

    override fun submit() {
        synchronized(lock) { pending }?.complete(true)
    }

    override fun cancel() {
        synchronized(lock) { pending }?.complete(false)
    }
}
