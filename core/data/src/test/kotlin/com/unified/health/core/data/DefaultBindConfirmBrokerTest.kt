package com.unified.health.core.data

import com.unified.health.core.data.pairing.DefaultBindConfirmBroker
import com.unified.health.core.model.BindConfirmRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultBindConfirmBrokerTest {
    private val request = BindConfirmRequest("AA:BB:CC:DD:EE:FF", "123456")

    @Test
    fun `submit returns true and clears the request`() = runTest {
        val broker = DefaultBindConfirmBroker()
        var result: Boolean? = null
        launch { result = broker.confirm(request) }
        advanceUntilIdle()
        assertEquals(request, broker.request.value)

        broker.submit()
        advanceUntilIdle()

        assertEquals(true, result)
        assertNull(broker.request.value)
    }

    @Test
    fun `cancel returns false and clears the request`() = runTest {
        val broker = DefaultBindConfirmBroker()
        var result: Boolean? = null
        launch { result = broker.confirm(request) }
        advanceUntilIdle()

        broker.cancel()
        advanceUntilIdle()

        assertEquals(false, result)
        assertNull(broker.request.value)
    }

    @Test
    fun `a new confirm replaces a pending one and the old one returns false`() = runTest {
        val broker = DefaultBindConfirmBroker()
        val replacement = BindConfirmRequest("11:22:33:44:55:66", "654321")
        var firstResult: Boolean? = null
        var secondResult: Boolean? = null
        launch { firstResult = broker.confirm(request) }
        advanceUntilIdle()

        launch { secondResult = broker.confirm(replacement) }
        advanceUntilIdle()

        assertEquals(false, firstResult)
        assertEquals(replacement, broker.request.value)
        assertNull(secondResult)

        broker.submit()
        advanceUntilIdle()

        assertEquals(true, secondResult)
        assertNull(broker.request.value)
    }

    @Test
    fun `cancelling the caller clears the request`() = runTest {
        val broker = DefaultBindConfirmBroker()
        val job = launch { broker.confirm(request) }
        advanceUntilIdle()
        assertEquals(request, broker.request.value)

        job.cancel()
        advanceUntilIdle()

        assertNull(broker.request.value)
    }
}
