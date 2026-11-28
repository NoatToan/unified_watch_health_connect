package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.ble.protocol.buildBytes
import com.unified.health.core.ble.protocol.hexToBytes
import org.junit.Assert.assertEquals
import org.junit.Test

class CorosDailyTagPayloadsTest {

    @Test
    fun `fitness time parses the spec C section 7 1 vector`() {
        val time = CorosFitnessTime.parse("000a97131c0000".hexToBytes())
        assertEquals(0x13970A00L, time.deviceSeconds)
        assertEquals(28, time.timezoneQuarterHours)
    }

    @Test
    fun `fitness time zero pads a short payload`() {
        val time = CorosFitnessTime.parse(byteArrayOf(0x00, 0x0a, 0x97.toByte(), 0x13))
        assertEquals(0x13970A00L, time.deviceSeconds)
        assertEquals(0, time.timezoneQuarterHours) // byte 4 missing -> zero padded
    }

    @Test
    fun `fitness hrm parses the spec C section 7 1 vector`() {
        val hrm = CorosFitnessHrm.parse("8095534800".hexToBytes())
        assertEquals(0x539580L, hrm.deviceMinutes)
        assertEquals(72, hrm.bpm)
        assertEquals(0, hrm.autoDetect)
    }

    @Test
    fun `fitness exercise parses the spec C section 7 2 vector`() {
        val exercise = CorosFitnessExercise.parse("8095538595535ae001c02b".hexToBytes())
        assertEquals(0x539580L, exercise.startDeviceMinutes)
        assertEquals(0x539585L, exercise.endDeviceMinutes)
        assertEquals(90, exercise.durationSeconds)
        assertEquals(120, exercise.calories)
        assertEquals(700, exercise.steps)
    }

    @Test
    fun `rhm parses the spec C section 7 1 vector`() {
        // tag-8 payload with the subtype byte (03) stripped.
        val rhm = CorosRhm.parse("000a97131c462d374e1821020000000000000000000000000000".hexToBytes())
        assertEquals(0x13970A00L, rhm.deviceSeconds)
        assertEquals(28, rhm.timezoneQuarterHours)
        assertEquals(70, rhm.hr)
        assertEquals(45, rhm.hrvMilliseconds)
        assertEquals(55, rhm.restingHr)
        assertEquals(14, rhm.respirationPerMinute)
        assertEquals(97, rhm.spo2Percent)
        assertEquals(33, rhm.stress)
        assertEquals(2, rhm.stressLevel)
    }

    @Test
    fun `ppg hrv parses the spec C section 7 3 vector`() {
        // tag-8 payload with the subtype byte (01) stripped.
        val ppg = CorosPpgHrv.parse("000a97131c53010000e015641f001e00dc000000a00000001801000024000000000000".hexToBytes())
        assertEquals(0x13970A00L, ppg.deviceSeconds)
        assertEquals(28, ppg.timezoneQuarterHours)
        assertEquals(3, ppg.status)
        assertEquals(42, ppg.rmssdMilliseconds)
        assertEquals(700, ppg.lf)
        assertEquals(800, ppg.hf)
        assertEquals(62, ppg.hrBpm30s)
        assertEquals(15, ppg.respirationPerMinute30s)
        assertEquals(55, ppg.sdnnMilliseconds)
        assertEquals(40, ppg.sd1Milliseconds)
        assertEquals(70, ppg.sd2Milliseconds)
        assertEquals(9, ppg.confidence)
    }

    @Test
    fun `fitness hrv round trips every store per spec C section 2 6`() {
        val payload = buildBytes {
            u32le(1_000L); u8(-20); u8(80); u8(60); u8(55); u8(42); u8(2); u8(85); u8(1); u8(0)
        }
        val hrv = CorosFitnessHrv.parse(payload)
        assertEquals(1_000L, hrv.deviceSeconds)
        assertEquals(-20, hrv.timezoneQuarterHours)
        assertEquals(80, hrv.hrvScore)
        assertEquals(60, hrv.hrvBase)
        assertEquals(55, hrv.hr)
        assertEquals(42, hrv.hrvMilliseconds)
        assertEquals(2, hrv.hrvZone)
        assertEquals(85, hrv.hrvMorningScore)
        assertEquals(1, hrv.hrvMorningZone)
        assertEquals(0, hrv.sportFilter)
    }

    @Test
    fun `hrv base marker only decodes the timestamp`() {
        val payload = buildBytes { u32le(2_000L); bytes(ByteArray(12)) }
        assertEquals(2_000L, CorosHrvBaseMarker.parse(payload).deviceSeconds)
    }

    @Test
    fun `daily stress round trips its plain fields`() {
        // parse() zero-pads to CorosDailyStress.SIZE itself; only the leading, decoded bytes matter here.
        val payload = buildBytes { u32le(3_000L); u8(28); u8(45); u8(10); u8(60) }
        val stress = CorosDailyStress.parse(payload)
        assertEquals(3_000L, stress.deviceSeconds)
        assertEquals(28, stress.timezoneQuarterHours)
        assertEquals(45, stress.stress)
        assertEquals(10, stress.stressHrv)
        assertEquals(60, stress.stressHr)
    }

    @Test
    fun `ppg hrv brief round trips its plain fields`() {
        // parse() zero-pads to CorosPpgHrvBrief.SIZE itself; only the leading, decoded bytes matter here.
        val payload = buildBytes { u32le(4_000L); u8(28); u8(35); u8(65); u8(16); u8(7) }
        val brief = CorosPpgHrvBrief.parse(payload)
        assertEquals(4_000L, brief.deviceSeconds)
        assertEquals(28, brief.timezoneQuarterHours)
        assertEquals(35, brief.rmssdMilliseconds)
        assertEquals(65, brief.hrBpm30s)
        assertEquals(16, brief.respirationPerMinute30s)
        assertEquals(7, brief.confidence)
    }

    @Test
    fun `sleep state sample decodes the timestamp and state code`() {
        val payload = buildBytes { u32le(5_000L); u8(4) } // "deep"
        val sample = CorosSleepStateSample.parse(payload)
        assertEquals(5_000L, sample.deviceSeconds)
        assertEquals(4, sample.stateCode)
    }

    @Test
    fun `sleep hr burst stops early at the terminator byte`() {
        val payload = buildBytes {
            u32le(6_000L)
            u8(60) // interval multiplier
            bytes(byteArrayOf(55, 56, 57, 0xFF.toByte(), 58, 59)) // terminator after 3 samples
            bytes(ByteArray(29 - 5 - 6)) // pad to the full 29-byte struct
        }
        val burst = CorosSleepHrBurst.parse(payload)
        assertEquals(6_000L, burst.startDeviceSeconds)
        assertEquals(60, burst.intervalMultiplier)
        assertEquals(listOf(55, 56, 57), burst.bpmSamples)
    }

    @Test
    fun `sleep non fixed heart decodes delta and heart rate per corrected spec semantics`() {
        // Two samples: (delta=12 -> 120s, bpm=58) and (delta=6 -> 60s, bpm=61).
        val payload = buildBytes { u32le(7_000L); u8(2); u8(12); u8(58); u8(6); u8(61) }
        val burst = CorosSleepNonFixedHeart.parse(payload)
        assertEquals(7_000L, burst.startDeviceSeconds)
        assertEquals(
            listOf(CorosSleepNonFixedHeartSample(12, 58), CorosSleepNonFixedHeartSample(6, 61)),
            burst.samples,
        )
    }

    @Test
    fun `sleep non fixed heart clamps a declared count larger than the available bytes`() {
        val payload = buildBytes { u32le(7_000L); u8(10); u8(1); u8(2) } // declares 10 samples, only 1 pair present
        val burst = CorosSleepNonFixedHeart.parse(payload)
        assertEquals(listOf(CorosSleepNonFixedHeartSample(1, 2)), burst.samples)
    }

    @Test
    fun `reset hrm decodes the resting heart rate`() {
        val payload = buildBytes { u32le(8_000L); u8(52); bytes(ByteArray(4)) }
        val reset = CorosResetHrm.parse(payload)
        assertEquals(8_000L, reset.deviceSeconds)
        assertEquals(52, reset.restingBpm)
    }
}
