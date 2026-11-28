package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.ble.protocol.buildBytes
import com.unified.health.core.ble.protocol.hexToBytes
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class CorosDailyDecoderTest {

    private fun timePayload(utc: Long, timezoneQuarterHours: Int): ByteArray = buildBytes {
        u32le(utc); u8(timezoneQuarterHours); u8(0); u8(0)
    }

    private fun hrmPayload(minutes: Long, bpm: Int): ByteArray = buildBytes {
        u8((minutes and 0xFF).toInt())
        u8(((minutes shr 8) and 0xFF).toInt())
        u8(((minutes shr 16) and 0xFF).toInt())
        u8(bpm)
        u8(0)
    }

    /** spec C §7.2's `fitness_exercise` payload: steps 700, calories 120, 2 minutes, at minute 0x539580. */
    private val exerciseVectorPayload = "8095538595535ae001c02b".hexToBytes()

    /** spec C §7.1's `rhm` tag-8 payload (subtype byte + 26-byte struct). */
    private val rhmVectorPayload = ("03" + "000a97131c462d374e1821020000000000000000000000000000").hexToBytes()

    @Test
    fun `spec C section 7 1 vector decodes to the expected health records`() {
        val blob = ("ef03a55a00000178563412000000c1839100000a97131c000073008095534800" +
            "d10503000a97131c462d374e1821020000000000000000000000000000").hexToBytes()

        val result = CorosDailyDecoder.decode(blob)

        assertTrue("no warnings expected: ${result.warnings}", result.warnings.isEmpty())
        val time = Instant.parse("2024-06-01T00:00:00Z")
        assertEquals(listOf(HealthRecord.HeartRate(time, 72)), result.records.filterIsInstance<HealthRecord.HeartRate>())
        assertEquals(listOf(HealthRecord.SpO2(time, 97)), result.records.filterIsInstance<HealthRecord.SpO2>())
        assertEquals(listOf(HealthRecord.Stress(time, 33)), result.records.filterIsInstance<HealthRecord.Stress>())
        assertEquals(
            listOf(HealthRecord.RestingHeartRate(LocalDate.of(2024, 6, 1), 55)),
            result.records.filterIsInstance<HealthRecord.RestingHeartRate>(),
        )
        assertEquals(listOf(CorosRespiratoryRateSample(time, 14)), result.respiratoryRate)
        // rhm.hrv_value is decoded but out of this task's HRV scope (see CorosDailyMapper's class doc).
        assertTrue(result.records.filterIsInstance<HealthRecord.HeartRateVariability>().isEmpty())
        assertEquals(CorosDailyCrc16.compute(blob, init = CorosDailyCrc16.WHOLE_BLOB_INIT), result.blobCrc16)
    }

    @Test
    fun `fitness exercise maps to steps and a per local day daily activity`() {
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(0, timePayload(utc = 0x13970A00L, timezoneQuarterHours = 28)) +
            CorosDailyTestBlobs.mainV1Record(2, exerciseVectorPayload)

        val result = CorosDailyDecoder.decode(blob)

        assertTrue(result.warnings.isEmpty())
        val start = Instant.parse("2024-06-01T00:00:00Z")
        val end = start.plusSeconds(300)
        assertEquals(listOf(HealthRecord.Steps(start, end, 700)), result.records.filterIsInstance<HealthRecord.Steps>())
        assertEquals(
            listOf(HealthRecord.DailyActivity(LocalDate.of(2024, 6, 1), steps = 700, activeKcal = 120, distanceMeters = null, exerciseMinutes = 2)),
            result.records.filterIsInstance<HealthRecord.DailyActivity>(),
        )
    }

    @Test
    fun `a timezone change mid blob buckets later segments into a different local day`() {
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(0, timePayload(utc = 0x13970A00L, timezoneQuarterHours = 28)) + // UTC+7
            CorosDailyTestBlobs.mainV1Record(2, exerciseVectorPayload) +
            CorosDailyTestBlobs.mainV1Record(0, timePayload(utc = 0x13970A00L, timezoneQuarterHours = -20)) + // UTC-5, same instant
            CorosDailyTestBlobs.mainV1Record(2, exerciseVectorPayload)

        val result = CorosDailyDecoder.decode(blob)

        assertTrue(result.warnings.isEmpty())
        assertEquals(2, result.records.filterIsInstance<HealthRecord.Steps>().size)
        val activity = result.records.filterIsInstance<HealthRecord.DailyActivity>()
        assertEquals(setOf(LocalDate.of(2024, 6, 1), LocalDate.of(2024, 5, 31)), activity.map { it.date }.toSet())
        activity.forEach {
            assertEquals(700, it.steps)
            assertEquals(120, it.activeKcal)
        }
    }

    @Test
    fun `an unknown tag is skipped and reported while surrounding records still decode`() {
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(20, byteArrayOf(1, 2)) + // tag 20 is not in spec C's tag table
            CorosDailyTestBlobs.mainV1Record(1, hrmPayload(minutes = 0x539580L, bpm = 72))

        val result = CorosDailyDecoder.decode(blob)

        assertEquals(listOf(HealthRecord.HeartRate(CorosDailyTimeBase.instantFromDeviceMinutes(0x539580L), 72)), result.records)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("tag 20"))
    }

    @Test
    fun `a block with a bad CRC is skipped and the remaining records still decode`() {
        val corrupted = CorosDailyTestBlobs.blockHeader(1).also { it[13] = (it[13].toInt() xor 0xFF).toByte() }
        val blob = corrupted +
            CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(1, hrmPayload(minutes = 0x539580L, bpm = 72))

        val result = CorosDailyDecoder.decode(blob)

        assertEquals(listOf(HealthRecord.HeartRate(CorosDailyTimeBase.instantFromDeviceMinutes(0x539580L), 72)), result.records)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("Skipped 16"))
    }

    @Test
    fun `a truncated record stops the scan but earlier records still decode`() {
        val fullRhmRecord = CorosDailyTestBlobs.mainV1Record(8, rhmVectorPayload)
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(0, timePayload(utc = 0x13970A00L, timezoneQuarterHours = 28)) +
            CorosDailyTestBlobs.mainV1Record(1, hrmPayload(minutes = 0x539580L, bpm = 72)) +
            fullRhmRecord.copyOf(fullRhmRecord.size - 15) // truncate well before the declared end

        val result = CorosDailyDecoder.decode(blob)

        assertEquals(listOf(HealthRecord.HeartRate(CorosDailyTimeBase.instantFromDeviceMinutes(0x539580L), 72)), result.records)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0], result.warnings[0].contains("stopping scan"))
    }

    @Test
    fun `the sleep state timeline becomes merged sleep stage segments end to end`() {
        val blob = CorosDailyTestBlobs.blockHeader(1) +
            CorosDailyTestBlobs.mainV1Record(4, buildBytes { u32le(0L); u8(3) }) + // light
            CorosDailyTestBlobs.mainV1Record(4, buildBytes { u32le(300L); u8(3) }) + // still light: merges
            CorosDailyTestBlobs.mainV1Record(4, buildBytes { u32le(600L); u8(5) }) + // eye (REM)
            CorosDailyTestBlobs.mainV1Record(4, buildBytes { u32le(900L); u8(0xFF) }) // terminator

        val result = CorosDailyDecoder.decode(blob)

        assertEquals(
            listOf(
                HealthRecord.Sleep(CorosDailyTimeBase.instantFromDeviceSeconds(0), CorosDailyTimeBase.instantFromDeviceSeconds(600), SleepStage.LIGHT),
                HealthRecord.Sleep(CorosDailyTimeBase.instantFromDeviceSeconds(600), CorosDailyTimeBase.instantFromDeviceSeconds(900), SleepStage.REM),
            ),
            result.records.filterIsInstance<HealthRecord.Sleep>(),
        )
    }

    @Test
    fun `an empty blob decodes to no records and one warning`() {
        val result = CorosDailyDecoder.decode(ByteArray(0))
        assertTrue(result.records.isEmpty())
        assertTrue(result.respiratoryRate.isEmpty())
        assertEquals(listOf("Empty daily blob"), result.warnings)
    }
}
