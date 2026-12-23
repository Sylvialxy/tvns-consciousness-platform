package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class PercentageFeedbackTest {
    private fun baseline(value: Double, falling: Boolean = false, metric: FeedbackMetric = FeedbackMetric.RMSSD): HeartRateLoop {
        val loop = HeartRateLoop(HeartRateLoopConfig(metric=metric, percentageChange=true, riseBpm=12.5,
            recoveryBpm=5.0, falling=falling, initialWindowBaseline=true))
        loop.start(1000)
        loop.sample(TriggerEcgSample(1,2000,70.0,value,rmssdUpdatedAtMs=2000,nuHf=value,frequencyUpdatedAtMs=2000),2000)
        return loop
    }
    @Test fun percentUsesReferenceAndDirection() {
        val rising=baseline(40.0)
        assertEquals(45.0,rising.triggerThreshold!!,0.00001)
        assertFalse(rising.isBeyond(44.9,12.5));assertTrue(rising.isBeyond(45.0,12.5))
        val falling=baseline(40.0,true)
        assertEquals(35.0,falling.triggerThreshold!!,0.00001)
        assertTrue(falling.isBeyond(35.0,12.5));assertFalse(falling.isBeyond(35.1,12.5))
        assertEquals(38.0,falling.thresholdFor(5.0)!!,0.00001)
    }
    @Test fun missingOrZeroReferenceNeverTriggers() {
        val loop=baseline(0.0)
        assertNull(loop.triggerThreshold);assertFalse(loop.isBeyond(100.0,12.5))
        val unready=HeartRateLoop(HeartRateLoopConfig(percentageChange=true))
        assertNull(unready.triggerThreshold);assertFalse(unready.isBeyond(100.0,10.0))
    }
    @Test fun boundedMetricClampsThreshold() {
        assertEquals(100.0,baseline(95.0,metric=FeedbackMetric.NUHF).triggerThreshold!!,0.00001)
    }
    @Test fun percentThresholdDrivesRealDecisionsOnlyWithFreshResults() {
        val loop=baseline(40.0)
        fun sample(seq:Long,at:Long,value:Double)=TriggerEcgSample(seq,at,70.0,value,rmssdUpdatedAtMs=at)
        assertTrue(loop.sample(sample(2,3000,44.9),3000).isEmpty())
        assertTrue(loop.sample(sample(3,4000,45.0),4000).isEmpty())
        assertTrue(loop.sample(sample(4,5000,45.0),5000).isEmpty())
        assertTrue(loop.sample(sample(5,6000,45.0),6000).isEmpty())
        assertEquals(listOf(HeartRateLoopAction.START),loop.sample(sample(6,7000,45.0),7000))
    }
    @Test(expected=IllegalArgumentException::class) fun rejectsMoreThanOneDecimal() {
        HeartRateLoopConfig(percentageChange=true,riseBpm=12.55)
    }
    @Test fun currentLevelFollowsBothModesIncludingManualChanges() {
        val plan=LoopIntensityPlan(1,3,2,8,followCurrent=true)
        assertEquals(3,plan.level(2))
        plan.confirmed(1,5)
        assertEquals(5,plan.level(1));assertEquals(5,plan.level(2))
        plan.confirmed(2,2)
        assertEquals(2,plan.level(1));assertEquals(2,plan.level(2))
        plan.confirmed(1,0)
        assertEquals(0,plan.level(2))
    }
}
