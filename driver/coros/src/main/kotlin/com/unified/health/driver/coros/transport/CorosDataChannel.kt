package com.unified.health.driver.coros.transport

import android.util.Log
import com.unified.health.core.ble.driver.WearableProtocolException
import com.unified.health.core.ble.gatt.GattCharacteristic
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.gatt.GattException
import com.unified.health.core.ble.gatt.WriteType
import com.unified.health.driver.coros.codec.CorosDataChannelHeader
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bulk data-channel receive/ack (`CorosUuids.DATA_WRITE`/`DATA_NOTIFY`), used by
 * [com.unified.health.driver.coros.CorosBlockTransfer] to pull one block's bytes while a cmd 124/125
 * block transfer is in progress (A2 §3.3, B §1.6 [V]).
 *
 * The data channel has its own framing, distinct from [com.unified.health.driver.coros.codec.CorosFraming]'s
 * command-channel `[cmd][remaining][chunk]`: fragments carry only the `supportIndex`-selected header
 * bytes ([CorosDataChannelHeader]) with no cmd/countdown/checksum at all (A2 §3.3), and the
 * periodic ack is the single raw byte `0x7C` (A2 §3.3 "empty cmd 124... single byte 7C on channel z"),
 * not a framed message.
 */
internal class CorosDataChannel(
    private val gatt: GattClient,
    private val dataWrite: GattCharacteristic,
    private val notifications: ReceiveChannel<ByteArray>,
) {
    /**
     * Accumulates exactly [byteCount] bytes for the current block, stripping [header]'s leading
     * bytes from every fragment and sending a short ack every [packetCountR] fragments (when `R >= 1`;
     * `R < 1` — a watch that never populated it — disables the periodic ack entirely rather than
     * dividing by zero).
     *
     * TODO(coros-protocol): fragments are trusted in arrival order and not cross-checked against
     * their own `supportIndex`-carried pkgIndex/dataIndex (A2 §3.3's "RX validates the packet counter
     * modulo R... and rejects packets whose pkgIndex != receivedCount % R or dataIndex != expected");
     * [com.unified.health.core.testing.FakeGattClient]'s notification channel never reorders or
     * interleaves messages, so this is unobservable in a unit test either way. Verify the stricter
     * reject-on-mismatch behaviour against a real watch or HCI snoop log before relying on it where
     * two transfers could ever interleave on the same link.
     *
     * @throws WearableProtocolException on a timeout before [byteCount] bytes arrive.
     */
    suspend fun receiveBlock(byteCount: Int, header: CorosDataChannelHeader, packetCountR: Int, timeoutMs: Long): ByteArray {
        val buffer = GrowableByteBuffer(byteCount)
        var fragmentsSinceAck = 0
        while (buffer.size < byteCount) {
            val fragment = withTimeoutOrNull(timeoutMs) { notifications.receiveCatching().getOrNull() }
                ?: throw WearableProtocolException("No data-channel bytes within ${timeoutMs}ms (have ${buffer.size}/$byteCount)")
            buffer.append(header.stripFrom(fragment))
            fragmentsSinceAck++
            if (packetCountR >= 1 && fragmentsSinceAck >= packetCountR) {
                sendAck()
                fragmentsSinceAck = 0
            }
        }
        return buffer.toByteArray(byteCount)
    }

    private suspend fun sendAck() {
        try {
            gatt.write(dataWrite, byteArrayOf(DATA_ACK_BYTE.toByte()), WriteType.WITHOUT_RESPONSE)
        } catch (e: GattException) {
            Log.w(TAG, "Data-channel ack failed: ${e.message}")
        }
    }

    /** Tiny append-only byte buffer, like the ones in [com.unified.health.driver.coros.codec.CorosFraming]. */
    private class GrowableByteBuffer(capacityHint: Int) {
        private var buffer = ByteArray(maxOf(capacityHint, 16))
        var size = 0
            private set

        fun append(data: ByteArray) {
            if (data.isEmpty()) return
            if (size + data.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + data.size))
            data.copyInto(buffer, size)
            size += data.size
        }

        /** Truncates to [maxBytes]: a fragment may carry a few trailing bytes past the exact block size. */
        fun toByteArray(maxBytes: Int): ByteArray = buffer.copyOf(minOf(size, maxBytes))
    }

    private companion object {
        const val TAG = "CorosDataChannel"

        /** cmd 124's id, reused as the bare single-byte data-channel ack (A2 §3.3). */
        const val DATA_ACK_BYTE = 124
    }
}
