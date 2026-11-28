package com.unified.health.driver.coros.transport

import android.util.Log
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.driver.coros.codec.CorosTimePayloads
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.time.Clock

/**
 * SYNC_TIME (cmd 140) and the passive reply to device-initiated cmd 8 (A doc §5.3/§6, A2 §4).
 *
 * @param offsetSeconds current UTC offset in seconds, read fresh on every send so a time-zone
 *  change between calls is picked up without recreating this class.
 * @param is24Hour phone's preferred time format, same contract as [offsetSeconds].
 */
internal class CorosTimeKeeper(
    private val channel: CorosCommandChannel,
    private val clock: Clock,
    private val offsetSeconds: () -> Int,
    private val is24Hour: () -> Boolean,
) {
    private val _batteryUpdates = MutableSharedFlow<Int>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Battery percent from cmd 8's frame byte 3, published whenever the watch happens to send one (D-1001). */
    val batteryUpdates: Flow<Int> = _batteryUpdates

    /** Last cmd-8-reported battery percent, as a [com.unified.health.core.model.DeviceInfo] fallback when 0x2A19 is absent. */
    @Volatile
    var lastBatteryPercent: Int? = null
        private set

    /** Registers the cmd 8 handler; call once, before the watch can send its first cmd 8. */
    fun installCmd8Handler() {
        channel.setHandler(CMD_BACKGROUND) { _, payload -> onCmd8(payload) }
    }

    /** SYNC_TIME, cmd 140 (A doc §5.3/§6): 3 attempts, matching the vendor's own `repeatCount = 3`. */
    suspend fun syncTime() {
        val payload = CorosTimePayloads.syncTimePayload(clock.instant(), offsetSeconds(), is24Hour())
        try {
            val reply = channel.request(CMD_SYNC_TIME, payload, attempts = SYNC_TIME_ATTEMPTS)
            if (reply.isEmpty() || reply[0].toInt() != PROTOCOL_RET_SUCCESS) {
                Log.w(TAG, "SYNC_TIME answered with protocol_ret ${reply.firstOrNull()?.toInt()}")
            }
        } catch (e: WearableProtocolException) {
            // Best-effort: a failed time sync should not fail the whole session.
            Log.w(TAG, "SYNC_TIME failed: ${e.message}")
        } catch (e: GattException) {
            Log.w(TAG, "SYNC_TIME failed: ${e.message}")
        }
    }

    private suspend fun onCmd8(payload: ByteArray) {
        val notification = CorosTimePayloads.parseCmd8Notification(payload)
        if (notification == null) {
            Log.w(TAG, "Malformed cmd 8 notification (${payload.size} bytes); still replying with the current time")
        } else {
            // `notification.reserved` (payload byte 0) is deliberately not interpreted, see its KDoc.
            notification.batteryPercent?.let {
                lastBatteryPercent = it
                _batteryUpdates.tryEmit(it)
            }
        }
        val reply = CorosTimePayloads.cmd8ReplyPayload(clock.instant(), offsetSeconds(), is24Hour())
        try {
            channel.fireAndForget(CMD_BACKGROUND, reply)
        } catch (e: WearableProtocolException) {
            Log.w(TAG, "cmd 8 reply failed: ${e.message}")
        } catch (e: GattException) {
            Log.w(TAG, "cmd 8 reply failed: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "CorosTimeKeeper"
        const val CMD_BACKGROUND = 8
        const val CMD_SYNC_TIME = 0x8C
        const val PROTOCOL_RET_SUCCESS = 1

        /** A doc §5.4: SYNC_TIME is the one command the vendor app itself resends (`repeatCount = 3`). */
        const val SYNC_TIME_ATTEMPTS = 3
    }
}
