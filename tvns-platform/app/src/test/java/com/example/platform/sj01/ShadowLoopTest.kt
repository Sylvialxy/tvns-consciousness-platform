package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class ShadowLoopTest {
    @Test fun filteredResultsVoteOnceAndSimulateReturnWithoutAnEndpoint() {
        val loop = ShadowLoop(HeartRateLoopConfig(metric=FeedbackMetric.RMSSD, initialWindowBaseline=true,
            falling=true, percentageChange=true, riseBpm=10.0, sustainSeconds=2, windowVoting=true,
            stimulationSeconds=5,qualityGraceSeconds=10),0)
        fun feed(t:Long,v:Double,updated:Long=t):ShadowLoop.Report {
            val frame=TriggerEcgSample(t,t,70.0,v,rmssdUpdatedAtMs=updated,individualQualityAvailable=true)
            return loop.accept(frame,frame.copy(qualityIssue="工频",rmssd=null),60,60,false)
        }
        feed(60000,50.0)
        feed(65000,51.0)
        feed(70000,42.0)
        repeat(4) { feed(71000L+it*1000,42.0,70000) }
        assertEquals(0,loop.triggers)
        assertEquals(3,loop.recovered)
        assertEquals("SHADOW_TRIGGER",feed(75000,41.0).event)
        assertEquals("SHADOW_RETURN",feed(80000,46.0).event)
        assertEquals(1,loop.triggers)
    }
}
