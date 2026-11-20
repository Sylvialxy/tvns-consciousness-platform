package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class WindowVotingTest {
    private fun armed(): HeartRateLoop {
        val engine = HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30, windowVoting = true))
        engine.start(0)
        for (i in 1..31) feed(engine, i, 70.0)
        assertEquals(HeartRateLoopPhase.ARMED, engine.phase)
        return engine
    }
    private fun feed(engine: HeartRateLoop, second: Int, hr: Double?) = engine.sample(
        TriggerEcgSample(second.toLong(), second * 1000L, hr, null), second * 1000L)

    @Test fun shortDipDoesNotEraseAllHighVotes() {
        val e = armed()
        feed(e, 32, 85.0); feed(e, 33, 79.0); feed(e, 34, 85.0)
        assertTrue(feed(e, 35, 85.0).contains(HeartRateLoopAction.START))
    }
    @Test fun isolatedSpikeAndPoorQualityCannotTrigger() {
        val e = armed()
        feed(e, 32, 85.0); feed(e, 33, null); feed(e, 34, null); feed(e, 35, 85.0)
        feed(e, 36, 85.0)
        assertEquals(HeartRateLoopPhase.ARMED, e.phase)
    }
    @Test fun oldHighVotesExpire() {
        val e = armed()
        feed(e, 32, 85.0); feed(e, 33, 85.0)
        for (i in 34..39) feed(e, i, null)
        feed(e, 40, 85.0)
        assertEquals(HeartRateLoopPhase.ARMED, e.phase)
    }
}
