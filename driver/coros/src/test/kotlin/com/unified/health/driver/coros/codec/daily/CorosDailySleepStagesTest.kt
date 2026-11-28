package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorosDailySleepStagesTest {

    private fun instant(seconds: Long) = CorosDailyTimeBase.instantFromDeviceSeconds(seconds)

    @Test
    fun `distinct consecutive states become distinct segments`() {
        val samples = listOf(
            CorosSleepStateSample(0, 3), // light
            CorosSleepStateSample(100, 4), // deep
            CorosSleepStateSample(200, 5), // eye (REM)
            CorosSleepStateSample(300, 0xFF), // terminator: closes the REM segment, no segment of its own
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(
            listOf(
                HealthRecord.Sleep(instant(0), instant(100), SleepStage.LIGHT),
                HealthRecord.Sleep(instant(100), instant(200), SleepStage.DEEP),
                HealthRecord.Sleep(instant(200), instant(300), SleepStage.REM),
            ),
            segments,
        )
    }

    @Test
    fun `contiguous equal states merge into one segment`() {
        // Three consecutive "light" points share one state, so their three raw intervals ([0,50),
        // [50,100), [100,200)) must merge into a single [0,200) segment; "deep" only gets its own
        // interval once a further sample (the terminator) closes it.
        val samples = listOf(
            CorosSleepStateSample(0, 3),
            CorosSleepStateSample(50, 3),
            CorosSleepStateSample(100, 3),
            CorosSleepStateSample(200, 4),
            CorosSleepStateSample(300, 0xFF),
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(
            listOf(
                HealthRecord.Sleep(instant(0), instant(200), SleepStage.LIGHT),
                HealthRecord.Sleep(instant(200), instant(300), SleepStage.DEEP),
            ),
            segments,
        )
    }

    @Test
    fun `wakeup awake and quiet all fold to AWAKE`() {
        val samples = listOf(
            CorosSleepStateSample(0, 0), // wakeup
            CorosSleepStateSample(60, 1), // awake
            CorosSleepStateSample(120, 2), // quiet
            CorosSleepStateSample(180, 3), // light, closes the merged AWAKE run
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(1, segments.size)
        assertEquals(SleepStage.AWAKE, segments[0].stage)
        assertEquals(instant(0), segments[0].start)
        assertEquals(instant(180), segments[0].end)
    }

    @Test
    fun `take off has no equivalent stage and is mapped to AWAKE`() {
        val samples = listOf(
            CorosSleepStateSample(0, 4), // deep
            CorosSleepStateSample(100, 0xF9), // take_off
            CorosSleepStateSample(200, 0xFF), // terminator
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(
            listOf(
                HealthRecord.Sleep(instant(0), instant(100), SleepStage.DEEP),
                HealthRecord.Sleep(instant(100), instant(200), SleepStage.AWAKE),
            ),
            segments,
        )
    }

    @Test
    fun `out of order samples are sorted before building segments`() {
        val samples = listOf(
            CorosSleepStateSample(200, 5),
            CorosSleepStateSample(0, 3),
            CorosSleepStateSample(100, 4),
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(
            listOf(
                HealthRecord.Sleep(instant(0), instant(100), SleepStage.LIGHT),
                HealthRecord.Sleep(instant(100), instant(200), SleepStage.DEEP),
            ),
            segments,
        )
    }

    @Test
    fun `a version marker contributes only a boundary never a segment`() {
        val samples = listOf(
            CorosSleepStateSample(0, 3),
            CorosSleepStateSample(50, 0xE0), // version marker
            CorosSleepStateSample(100, 4),
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(
            listOf(
                HealthRecord.Sleep(instant(0), instant(50), SleepStage.LIGHT),
            ),
            segments,
        )
        // the version marker itself never starts a segment, so the gap [50,100) is simply absent.
        assertTrue(segments.none { it.start == instant(50) })
    }

    @Test
    fun `duplicate timestamps produce a zero duration segment that is dropped`() {
        val samples = listOf(
            CorosSleepStateSample(0, 3),
            CorosSleepStateSample(0, 3), // duplicate timestamp
            CorosSleepStateSample(100, 4),
        )
        val segments = CorosDailySleepStages.toSegments(samples)
        assertEquals(listOf(HealthRecord.Sleep(instant(0), instant(100), SleepStage.LIGHT)), segments)
    }

    @Test
    fun `fewer than two samples yields no segments`() {
        assertEquals(emptyList<HealthRecord.Sleep>(), CorosDailySleepStages.toSegments(emptyList()))
        assertEquals(emptyList<HealthRecord.Sleep>(), CorosDailySleepStages.toSegments(listOf(CorosSleepStateSample(0, 3))))
    }
}
