package com.unified.health.driver.coros.codec.sport

import com.unified.health.core.ble.protocol.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vector from `D_sport_blocks.md` §9.4 (block 126, T=8/V=8). */
class CorosSportFrequencyBlockTest {

    /** Section payload only (the outer `[type][len][crc16]` is [CorosW4BlockStream]'s concern, not this decoder's). */
    private val sectionPayload = (
        "ffffff00" + "00f15365" + "4800000000000000" + "0808" + "0100" + "0105" + "01fe" + "0200"
    ).hexToBytes()

    @Test
    fun `decodes the worked T8V8 vector`() {
        val (samples, warnings) = CorosSportFrequencyBlock.decode(sectionPayload)

        assertTrue(warnings.isEmpty())
        assertEquals(
            listOf(
                1_700_000_001L to 72L,
                1_700_000_002L to 77L,
                1_700_000_003L to 75L,
                1_700_000_005L to 75L,
            ),
            samples.map { it.timeSeconds to it.value },
        )
    }

    @Test
    fun `an empty payload decodes to no samples and no warnings`() {
        val (samples, warnings) = CorosSportFrequencyBlock.decode(ByteArray(0))
        assertTrue(samples.isEmpty())
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `a non-magic byte at a sample position resynchronises one byte at a time`() {
        val corrupted = byteArrayOf(0x11) + sectionPayload

        val (samples, warnings) = CorosSportFrequencyBlock.decode(corrupted)

        assertEquals(1, warnings.size)
        assertEquals(4, samples.size)
    }

    @Test
    fun `a truncated section header stops the scan with a warning`() {
        val truncated = sectionPayload.copyOfRange(0, 10)

        val (samples, warnings) = CorosSportFrequencyBlock.decode(truncated)

        assertTrue(samples.isEmpty())
        assertEquals(1, warnings.size)
    }
}
