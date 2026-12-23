package com.example.platform.sj01
import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test
class InitialWindowBaselineTest {
    @Test fun thirtySecondHeartRateWindowAlsoCompletesThirtySecondBaseline() {
        val engine=HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30,metricWindowSeconds=30,initialWindowBaseline=true))
        engine.start(0)
        assertTrue(engine.sample(TriggerEcgSample(1,30_000,73.2,null),30_000).isEmpty())
        assertEquals(HeartRateLoopPhase.ARMED,engine.phase)
        assertEquals(73.2,engine.baseline!!,0.001)
        assertEquals(0,engine.triggerCount)
    }
    @Test fun shortHeartRateWindowRunsConcurrentlyWithBaseline() {
        val engine=HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30,metricWindowSeconds=5,initialWindowBaseline=true))
        engine.start(0)
        for(second in 5..30)engine.sample(TriggerEcgSample(second.toLong(),second*1000L,73.0,null),second*1000L)
        assertEquals(HeartRateLoopPhase.ARMED,engine.phase)
        assertEquals(30,engine.baselineProgressSeconds)
    }
    @Test fun hrvUsesFirstValidWindowWithoutExtraWaitingOrImmediateTrigger() {
        for(metric in listOf(FeedbackMetric.RMSSD, FeedbackMetric.NUHF, FeedbackMetric.LF_HF)) {
            val engine=HeartRateLoop(HeartRateLoopConfig(metric=metric, initialWindowBaseline=true))
            engine.start(0)
            val at=metric.warmupSeconds*1000L
            val invalid=TriggerEcgSample(1,at,70.0,null)
            engine.sample(invalid,at)
            assertNull(engine.baseline)
            val valid=invalid.copy(sequence=2,receivedAtMs=at+1000,rmssd=20.0,rmssdUpdatedAtMs=at,nuHf=20.0,lfHf=20.0,frequencyUpdatedAtMs=at,lfHfUpdatedAtMs=at)
            assertTrue(engine.sample(valid,at+1000).isEmpty())
            assertEquals(20.0,engine.baseline!!,0.001)
            assertEquals(HeartRateLoopPhase.ARMED,engine.phase)
            assertEquals(0,engine.triggerCount)
        }
    }
}

