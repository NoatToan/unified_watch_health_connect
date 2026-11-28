package com.unified.health.driver.coros.transport

import android.util.Log
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.gatt.WriteType
import com.unified.health.driver.coros.codec.CorosFrameEvent
import com.unified.health.driver.coros.codec.CorosFrameReassembler
import com.unified.health.driver.coros.codec.CorosFraming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns every frame with one `cmd` id that the watch may send unsolicited (cmd 8, cmd 204). `suspend`
 * because cmd 8's own reply is itself a write on this same channel (A doc §3.9/§6); called on the
 * channel's reader coroutine, so a slow handler delays further notification processing — keep it
 * to one request/write, like [CorosTimeKeeper] and `CorosLiveHeartRate` do.
 */
internal fun interface CorosUnsolicitedHandler {
    suspend fun onFrame(cmd: Int, payload: ByteArray)
}

/**
 * Request/response engine over the COROS V2 command channel ([com.unified.health.driver.coros.CorosUuids.COMMAND_WRITE]/
 * [com.unified.health.driver.coros.CorosUuids.COMMAND_NOTIFY]): one write in flight, the reply
 * matched by `cmd` id, bounded per-call retries, and dedicated handlers for commands the watch can
 * send on its own (A2 §3, A doc §5.2/§5.4).
 *
 * [checksumEnabled] and [packetSize] start at the pre-bind defaults (checksums on, `N = 20`, A doc
 * §2/§5.1) and are updated exactly once, right after a successful CONNECT_BOND, by the session. A
 * write's *effective* packet size is always clamped to [GattClient.maxWriteLength] in addition to
 * [packetSize], so a write never exceeds what the link actually accepts.
 */
internal class CorosCommandChannel(
    private val gatt: GattClient,
    private val writeCharacteristic: GattCharacteristic,
    private val notifyCharacteristic: GattCharacteristic,
    private val scope: CoroutineScope,
) {
    private class Pending(val cmd: Int, val response: CompletableDeferred<ByteArray> = CompletableDeferred())

    private val requestLock = Mutex()
    private val writeLock = Mutex()
    private val pending = AtomicReference<Pending?>(null)
    private val reassembler = CorosFrameReassembler()
    private val handlers = ConcurrentHashMap<Int, CorosUnsolicitedHandler>()

    @Volatile
    var checksumEnabled: Boolean = true
        private set

    @Volatile
    var packetSize: Int = DEFAULT_PACKET_SIZE
        private set

    @Volatile
    private var linkClosed = false

    /** The bind response's `is_check_cmd` bit governs checksums for the rest of the session (A doc §4.2). */
    fun updateChecksumEnabled(enabled: Boolean) {
        checksumEnabled = enabled
    }

    /** Called once after bind when `version >= 3 && ble_mtu > 0` (A doc §2); still clamped to [GattClient.maxWriteLength] at write time. */
    fun updatePacketSize(n: Int) {
        packetSize = n
    }

    /** Registers the handler that owns every frame with this `cmd` id. It never competes with [request]. */
    fun setHandler(cmd: Int, handler: CorosUnsolicitedHandler) {
        handlers[cmd] = handler
    }

    /**
     * Enables notifications (CCCD) on the command-notify characteristic and starts the reader loop
     * in the session's scope. Bounded to [CCCD_TIMEOUT_MS] (A doc §2: the vendor app waits up to
     * 2000 ms per descriptor write, synchronously, before any command).
     */
    suspend fun start() {
        val notifications = withTimeoutOrNull(CCCD_TIMEOUT_MS) { gatt.subscribe(notifyCharacteristic) }
            ?: throw WearableProtocolException("Enabling notifications on ${notifyCharacteristic.uuid} timed out after ${CCCD_TIMEOUT_MS}ms")
        scope.launch {
            try {
                for (value in notifications) onNotification(value)
            } finally {
                linkClosed = true
                pending.getAndSet(null)?.response?.completeExceptionally(WearableProtocolException("COROS command channel closed"))
            }
        }
    }

    /**
     * Sends `[cmd]`/[payload] and waits for the watch's reply with the same `cmd` id, resending up
     * to [attempts] times on a timeout (bounded retries; the only documented case for `attempts > 1`
     * is SYNC_TIME's `repeatCount = 3`, A doc §5.4 — every other call site keeps the default of 1).
     *
     * @return the reply's application payload, i.e. the bytes *after* the `[cmd, 0]` frame header.
     *  `protocol_ret`/TLV parsing is each caller's job: CONNECT_BOND's reply has no `protocol_ret`
     *  byte at all (A2 §4.2), so the channel cannot enforce one convention for every command.
     * @throws WearableProtocolException on timeout after all attempts, or when the link is closed.
     */
    suspend fun request(cmd: Int, payload: ByteArray, timeoutMs: Long = DEFAULT_TIMEOUT_MS, attempts: Int = 1): ByteArray =
        requestLock.withLock {
            check(!handlers.containsKey(cmd)) { "cmd $cmd has a dedicated handler; use fireAndForget with it instead" }
            if (linkClosed) throw WearableProtocolException("COROS command channel closed")
            val waiter = Pending(cmd)
            pending.set(waiter) // Registered before the first write (concurrency rule).
            try {
                repeat(attempts) { attempt ->
                    if (attempt > 0) Log.w(TAG, "No reply to cmd $cmd, resend ${attempt + 1}/$attempts")
                    writeFramed(cmd, payload)
                    withTimeoutOrNull(timeoutMs) { waiter.response.await() }?.let { return@withLock it }
                }
                throw WearableProtocolException("COROS watch did not answer cmd $cmd within $attempts attempt(s) of ${timeoutMs}ms")
            } finally {
                pending.compareAndSet(waiter, null)
            }
        }

    /** Writes a framed message without registering a response waiter (cmd 8 passive replies, cmd 204 sends). */
    suspend fun fireAndForget(cmd: Int, payload: ByteArray) {
        if (linkClosed) throw WearableProtocolException("COROS command channel closed")
        writeFramed(cmd, payload)
    }

    private suspend fun writeFramed(cmd: Int, payload: ByteArray) {
        val effectiveN = minOf(packetSize, gatt.maxWriteLength)
        val packets = CorosFraming.encode(cmd, payload, effectiveN, checksumEnabled)
        writeLock.withLock {
            for (packet in packets) {
                try {
                    gatt.write(writeCharacteristic, packet, WriteType.WITHOUT_RESPONSE)
                } catch (e: GattException) {
                    throw WearableProtocolException("COROS write failed for cmd $cmd: ${e.message}", e)
                }
            }
        }
    }

    private suspend fun onNotification(value: ByteArray) {
        val event = try {
            reassembler.feed(value, checksumEnabled)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Dropped malformed COROS notification (${value.size} bytes): ${e.message}")
            null
        } ?: return
        when (event) {
            is CorosFrameEvent.ChecksumError -> Log.w(TAG, "Checksum error reassembling cmd ${event.cmd}; dropping the message")
            is CorosFrameEvent.Delivered -> onFrame(event.cmd, event.payload)
        }
    }

    private suspend fun onFrame(cmd: Int, payload: ByteArray) {
        handlers[cmd]?.let { handler ->
            try {
                handler.onFrame(cmd, payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WearableProtocolException) {
                Log.w(TAG, "Handler for cmd $cmd failed: ${e.message}", e)
            } catch (e: GattException) {
                Log.w(TAG, "Handler for cmd $cmd failed: ${e.message}", e)
            } catch (e: RuntimeException) {
                // A handler bug must not kill the reader loop (and with it the whole link).
                Log.w(TAG, "Handler for cmd $cmd failed: ${e.message}", e)
            }
            return
        }
        val waiter = pending.get()
        if (waiter != null && waiter.cmd == cmd && pending.compareAndSet(waiter, null)) {
            waiter.response.complete(payload)
        } else {
            Log.d(TAG, "Unsolicited COROS frame cmd=$cmd (${payload.size} bytes), no handler registered")
        }
    }

    companion object {
        private const val TAG = "CorosCommandChannel"
        private const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val DEFAULT_PACKET_SIZE = 20

        /** A doc §2: the vendor app waits up to 2000 ms per CCCD descriptor write, synchronously. */
        const val CCCD_TIMEOUT_MS = 2_000L
    }
}
