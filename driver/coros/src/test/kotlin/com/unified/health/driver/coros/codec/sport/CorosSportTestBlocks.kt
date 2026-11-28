package com.unified.health.driver.coros.codec.sport

import com.unified.health.driver.coros.codec.daily.CorosDailyCrc16

/** Builds a `W4DataBlock`-framed `[type u8][len u32 LE][crc16 u16 LE][payload]` block for tests. */
internal fun w4Block(type: Int, payload: ByteArray): ByteArray {
    val crc = CorosDailyCrc16.compute(payload)
    val out = ByteArray(7 + payload.size)
    out[0] = type.toByte()
    out[1] = (payload.size and 0xFF).toByte()
    out[2] = ((payload.size ushr 8) and 0xFF).toByte()
    out[3] = ((payload.size ushr 16) and 0xFF).toByte()
    out[4] = ((payload.size ushr 24) and 0xFF).toByte()
    out[5] = (crc and 0xFF).toByte()
    out[6] = ((crc ushr 8) and 0xFF).toByte()
    payload.copyInto(out, 7)
    return out
}
