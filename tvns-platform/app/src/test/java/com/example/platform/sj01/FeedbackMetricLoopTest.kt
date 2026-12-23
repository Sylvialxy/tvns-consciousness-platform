package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class FeedbackMetricLoopTest {
    @Test fun rejectedSpectrumSeparatesVotes() {
        val e=HeartRateLoop(HeartRateLoopConfig(metric=FeedbackMetric.LF_HF,initialWindowBaseline=true,
            windowVoting=true,sustainSeconds=2,riseBpm=0.5,recoveryBpm=0.2))
        e.start(0)
        fun put(t:Long,v:Double?)=e.sample(TriggerEcgSample(t,t,70.0,null,lfHf=v,lfHfUpdatedAtMs=t),t)
        put(60000,1.0)
        put(65000,1.1)
        put(70000,2.0)
        put(71000,null)
        check(put(75000,2.0).isEmpty() && e.sustainedSeconds==1)
        check(put(80000,2.0).isEmpty())
        check(HeartRateLoopAction.START in put(85000,2.0))
    }

    private fun sample(sequence: Long, now: Long, metricAt: Long, metric: FeedbackMetric, value: Double) =
        TriggerEcgSample(sequence, now, 70.0, if(metric == FeedbackMetric.RMSSD) value else null,
            rmssdUpdatedAtMs = metricAt, nuHf = if(metric == FeedbackMetric.NUHF) value else null,
            lfHf = if(metric == FeedbackMetric.LF_HF) value else null, frequencyUpdatedAtMs = metricAt)

    @Test fun eachMetricSupportsRisingAndFallingAndIgnoresCachedValues() {
        for (metric in listOf(FeedbackMetric.RMSSD, FeedbackMetric.NUHF, FeedbackMetric.LF_HF)) {
            for (falling in listOf(false,true)) {
                val engine = HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30, riseBpm=0.5,
                    recoveryBpm=0.2, sustainSeconds=2, windowVoting=true, totalSeconds=3600,
                    metric=metric, falling=falling))
                engine.start(0)
                var sequence=0L
                val step=metric.intervalSeconds*1000L
                var now=step
                while (engine.phase == HeartRateLoopPhase.BASELINE) {
                    engine.sample(sample(++sequence,now,(now / step) * step,metric,10.0),now)
                    now += 1000
                }
                assertEquals(10.0, engine.baseline!!, 0.001)
                val high=if(falling) 9.0 else 11.0
                engine.sample(sample(++sequence,now,now,metric,high),now)
                for(i in 1 until metric.intervalSeconds) {
                    val at=now+i*1000
                    assertTrue(engine.sample(sample(++sequence,at,now,metric,high),at).isEmpty())
                    assertEquals(1, engine.sustainedSeconds)
                }
                now += step
                engine.sample(sample(++sequence,now,now,metric,high),now)
                now += step
                assertEquals(listOf(HeartRateLoopAction.START),engine.sample(sample(++sequence,now,now,metric,high),now))
                assertEquals(HeartRateLoopPhase.STARTING,engine.phase)
                assertEquals(if(falling)9.5 else 10.5, engine.triggerThreshold!!, 0.001)
            }
        }
    }
}
