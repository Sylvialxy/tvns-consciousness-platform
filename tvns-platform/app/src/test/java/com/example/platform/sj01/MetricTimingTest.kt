package com.example.platform.sj01
import com.example.platform.logic.heartrate.*
import com.example.platform.ecg.TriggerEcgAnalyzer
import org.junit.Test
import org.junit.Assert.*
import kotlin.math.exp
class MetricTimingTest {
    @Test fun validatesAllBoundaries() {
        FeedbackMetric.values().forEach { m ->
            val low=if(m==FeedbackMetric.HEART_RATE) 5 else 30
            val high=if(m==FeedbackMetric.HEART_RATE) 30 else 300
            val updateLow=if(m==FeedbackMetric.HEART_RATE) 1 else 5
            val updateHigh=if(m==FeedbackMetric.HEART_RATE) 5 else 30
            MetricTimingSettings.validate(m,low,updateLow)
            MetricTimingSettings.validate(m,high,updateHigh)
            assertTrue(runCatching { MetricTimingSettings.validate(m,low-1,updateLow) }.isFailure)
            assertTrue(runCatching { MetricTimingSettings.validate(m,high+1,updateLow) }.isFailure)
            assertTrue(runCatching { MetricTimingSettings.validate(m,low,updateHigh+1) }.isFailure)
        }
    }
    @Test fun rmssdUsesConfiguredThirtySecondWindowAndTenSecondUpdates() {
        val metric=FeedbackMetric.RMSSD
        val oldWindow=metric.warmupSeconds;val oldInterval=metric.intervalSeconds
        try {
            metric.warmupSeconds=30;metric.intervalSeconds=10
            val analyzer=TriggerEcgAnalyzer()
            val results=(0 until 65).mapNotNull { second ->
                val values=DoubleArray(200) { i ->
                    val t=(second*200+i)/200.0
                    val beat=t%0.8
                    exp(-((beat-0.2)/0.015)*((beat-0.2)/0.015))
                }
                analyzer.accept(values,(second+1)*1000L)
            }
            assertTrue(results.filter { it.receivedAtMs<30000 }.all { it.rmssd==null })
            val timestamps=results.filter { it.rmssd!=null }.map { it.rmssdUpdatedAtMs }.distinct()
            assertTrue(timestamps.isNotEmpty())
            timestamps.zipWithNext().forEach { (a,b) -> assertEquals(10000L,b-a) }
        } finally { metric.warmupSeconds=oldWindow;metric.intervalSeconds=oldInterval }
    }
}
