package com.example.platform.sj01

import com.example.platform.logic.heartrate.MetricTrendSeries
import org.junit.Assert.*
import org.junit.Test

class MetricTrendSeriesTest {
    @Test fun shortRecoveredGapsHaveRealEndpointsForDisplayOnlyDashes() {
        val series=MetricTrendSeries();series.add(1000,70.0);series.add(2000,null);series.add(4000,76.0)
        val gap=series.window(4000).gaps(2000,1000).single()
        assertTrue(gap.short);assertEquals(70.0,gap.from!!.hr!!,0.0);assertEquals(76.0,gap.to!!.hr!!,0.0)
        assertEquals(3,series.window(4000).points.size) // No interpolated sample is inserted.
    }
    @Test fun longOrOpenGapsAreWaitingBandsWithoutAPredictedEndpoint() {
        val series=MetricTrendSeries();series.add(1000,70.0);series.add(2000,null)
        val open=series.window(8000).gaps(2000,1000).single()
        assertFalse(open.short);assertNull(open.to)
        series.add(10_000,75.0)
        assertFalse(series.window(10_000).gaps(2000,1000).single().short)
    }
    @Test fun viewportAdvancesAndExpiresHistoryWithoutNewSamples() {
        val series=MetricTrendSeries()
        series.add(1000,75.0);series.add(2000,76.0)
        val waiting=series.window(12_000)
        assertEquals(12_000L,waiting.end);assertEquals(10_000L,waiting.ageMs)
        assertEquals(2000L,waiting.points.last().at) // Never invent a flat tail.
        val expired=series.window(63_000)
        assertTrue(expired.points.isEmpty());assertEquals(61_000L,expired.ageMs)
    }
    @Test fun invalidDataAndLaterRecoveryStaySeparate() {
        val series=MetricTrendSeries()
        series.add(1000,75.0);series.add(2000,76.0);series.add(3000,null)
        series.add(4000,77.0);series.add(5000,78.0)
        val segments=series.window(5000).segments(2000)
        assertEquals(listOf(listOf(1000L,2000L),listOf(4000L,5000L)),segments.map { run -> run.map { it.at } })
    }
    @Test fun missingPacketsAlsoBreakTheCurve() {
        val series=MetricTrendSeries()
        series.add(1000,75.0);series.add(2000,76.0);series.add(10_000,80.0)
        assertEquals(2,series.window(10_000).segments(2000).size)
    }
    @Test fun duplicateMetricTimestampDoesNotRefreshItsAge() {
        val series=MetricTrendSeries()
        assertTrue(series.add(1000,75.0))
        assertFalse(series.add(1000,75.0))
        assertEquals(5000L,series.window(6000).ageMs)
        series.add(6500,null)
        assertFalse(series.add(1000,75.0))
    }
    @Test fun slowMetricsConnectOnlyAtTheirConfiguredCadence() {
        val series=MetricTrendSeries()
        series.add(1000,30.0);series.add(6000,32.0);series.add(11_000,31.0)
        assertEquals(1,series.window(11_000).segments(8000).size)
        assertEquals(3,series.window(11_000).segments(2000).size)
    }
    @Test fun bufferIsBoundedAndResetDropsOldSession() {
        val series=MetricTrendSeries(capacity=4)
        repeat(20) { series.add(it.toLong(),70.0) }
        assertEquals(4,series.window(20).points.size)
        series.reset();assertTrue(series.window(20).points.isEmpty());assertNull(series.window(20).lastValidAt)
    }
}
