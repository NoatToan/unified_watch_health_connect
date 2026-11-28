package com.unified.health.driver.coros

import android.util.Log
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.protocol.MalformedPayloadException
import com.unified.health.core.model.HealthRecord
import com.unified.health.driver.coros.codec.CorosMasterCommand
import com.unified.health.driver.coros.codec.CorosSlaveMessage
import com.unified.health.driver.coros.codec.CorosSlaveMessageCodec
import com.unified.health.driver.coros.proto.CmdE
import com.unified.health.driver.coros.proto.HrSample
import com.unified.health.driver.coros.proto.HrmBroadcastSwitch
import com.unified.health.driver.coros.transport.CorosCommandChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference

/**
 * Live heart rate over the generic master command (outer cmd 204, inner cmd 205 `HRM_BROADCAST`,
 * A doc §7). The outer frame id is shared by the enable/disable acknowledgement *and* the ongoing
 * sample push (both are `[cmd=204, 0, <protobuf>]` on the wire), so this class registers itself as
 * [CorosCommandChannel]'s single handler for cmd 204 and tells the two apart by inspecting the
 * decoded protobuf shape (see [com.unified.health.driver.coros.codec.CorosSlaveMessageCodec]).
 *
 * **Unverified against a real watch**: a DeepSeek re-read of the recovered dispatch found no call
 * site that ever constructs `HeartRateBroadcastRequest` in the main app flow (the only cmd 204
 * sender found is an unrelated partner-SDK bridge) — this wiring follows the protobuf schema and
 * the worked byte examples (A doc §5.3 items 3-4, §7) but has not been observed live.
 * TODO(coros-protocol): confirm the whole 204/205 flow end to end on a real watch or HCI snoop log.
 *
 * Cold and reference-counted like `GarminLiveHeartRate`: the first collector enables the broadcast,
 * the last one to leave disables it; [close] force-disables it regardless of collector count.
 */
internal class CorosLiveHeartRate(
    private val channel: CorosCommandChannel,
    private val clock: Clock,
) {
    private val live = MutableSharedFlow<HealthRecord.HeartRate>(extraBufferCapacity = BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val lock = Mutex()
    private var collectors = 0
    private var enabled = false
    private val pendingAck = AtomicReference<CompletableDeferred<Int>?>(null)

    val flow: Flow<HealthRecord.HeartRate> = flow {
        var acquired = false
        try {
            emitAll(live.onSubscription { acquire(); acquired = true })
        } finally {
            if (acquired) withContext(NonCancellable) { release() }
        }
    }

    init {
        channel.setHandler(CMD_GENERIC_MASTER) { _, payload -> onFrame(payload) }
    }

    /** Force-disables the broadcast, regardless of how many collectors are still attached. Never throws. */
    suspend fun close() = lock.withLock {
        collectors = 0
        disableLocked()
    }

    private suspend fun acquire() = lock.withLock {
        if (collectors == 0) enableLocked()
        collectors++
    }

    private suspend fun release() = lock.withLock {
        if (--collectors > 0) return@withLock
        disableLocked()
    }

    private suspend fun enableLocked() {
        enabled = trySetBroadcast(onoff = 1)
        if (!enabled) Log.w(TAG, "Watch did not acknowledge enabling live heart rate")
    }

    private suspend fun disableLocked() {
        if (!enabled) return
        enabled = false
        trySetBroadcast(onoff = 0)
    }

    private suspend fun trySetBroadcast(onoff: Int): Boolean {
        val waiter = CompletableDeferred<Int>()
        pendingAck.set(waiter) // Registered before the write (concurrency rule).
        return try {
            val extraData = HrmBroadcastSwitch(onoff = onoff).encode()
            val payload = CorosMasterCommand.encode(CmdE.HRM_BROADCAST.value, extraData)
            channel.fireAndForget(CMD_GENERIC_MASTER, payload)
            withTimeoutOrNull(ACK_TIMEOUT_MS) { waiter.await() } == PROTOCOL_RET_SUCCESS
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "HRM_BROADCAST onoff=$onoff failed: ${e.message}")
            false
        } catch (e: GattException) {
            Log.w(TAG, "HRM_BROADCAST onoff=$onoff failed: ${e.message}")
            false
        } finally {
            pendingAck.compareAndSet(waiter, null)
        }
    }

    private fun onFrame(payload: ByteArray) {
        val message = try {
            CorosSlaveMessageCodec.decode(payload)
        } catch (e: MalformedPayloadException) {
            Log.w(TAG, "Malformed cmd 204 payload (${payload.size} bytes): ${e.message}")
            return
        } catch (e: IOException) {
            // CorosSlaveMessageCodec.decode delegates the chosen shape to a Wire-generated
            // SlaveAckCmd/SlaveNotifyCmd adapter, which throws an IOException (okio.EOFException)
            // for a truncated/corrupt embedded item rather than MalformedPayloadException.
            Log.w(TAG, "Malformed cmd 204 payload (${payload.size} bytes): ${e.message}")
            return
        }
        when (message) {
            is CorosSlaveMessage.Ack -> message.items.firstOrNull { it.cmd == CmdE.HRM_BROADCAST.value }?.let { item ->
                pendingAck.get()?.complete(item.protocol_ret)
            }
            is CorosSlaveMessage.Notify -> message.items
                .filter { it.cmd == CmdE.HRM_BROADCAST.value }
                .forEach { onSample(it.extra_data.toByteArray()) }
        }
    }

    private fun onSample(extraData: ByteArray) {
        val sample = try {
            HrSample.ADAPTER.decode(extraData)
        } catch (e: IOException) {
            // A corrupt frame is a logged protocol error, never a crash (engineering rule); Wire
            // throws okio.EOFException (an IOException) for a truncated/corrupt message.
            Log.w(TAG, "Malformed HrSample (${extraData.size} bytes): ${e.message}")
            return
        }
        if (sample.heart_rate !in MIN_BPM..MAX_BPM) return
        live.tryEmit(HealthRecord.HeartRate(clock.instant(), sample.heart_rate))
    }

    private companion object {
        const val TAG = "CorosLiveHeartRate"
        const val CMD_GENERIC_MASTER = 204

        /** `SlaveAckCmd.protocol_ret == 1` means success, same convention as every other COROS command. */
        const val PROTOCOL_RET_SUCCESS = 1
        const val ACK_TIMEOUT_MS = 5_000L
        const val BUFFER = 16
        const val MIN_BPM = 1
        const val MAX_BPM = 250
    }
}
