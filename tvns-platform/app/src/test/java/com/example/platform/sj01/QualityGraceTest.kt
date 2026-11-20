package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class QualityGraceTest {
    private fun running(): HeartRateLoop {
        val e = HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30, continuousBase = true, qualityGraceSeconds = 10))
        e.start(0); e.baseConfirmed(0)
        for (i in 1..35) e.sample(TriggerEcgSample(i.toLong(), i * 1000L, if (i <= 31) 70.0 else 90.0, null), i * 1000L)
        e.started(35000)
        assertEquals(HeartRateLoopPhase.STIMULATING, e.phase)
        return e
    }
    private fun bad(e: HeartRateLoop, i: Int) = e.sample(TriggerEcgSample(i.toLong(), i * 1000L, null, null, "伪差"), i * 1000L)
    @Test fun briefArtifactDoesNotExtendBOrPreventReturnToA() {
        val e = running()
        for (i in 36..40) { assertTrue(bad(e, i).isEmpty()); if (i < 40) e.tick(i * 1000L) }
        assertEquals(listOf(HeartRateLoopAction.BASE), e.tick(40000))
        e.baseConfirmed(41000)
        assertEquals(HeartRateLoopPhase.COOLDOWN, e.phase)
    }
    @Test fun persistentArtifactAfterReturnRequestsStop() {
        val e = running()
        for (i in 36..40) bad(e, i)
        e.tick(40000); e.baseConfirmed(41000)
        for (i in 41..45) assertTrue(bad(e, i).isEmpty())
        assertEquals(listOf(HeartRateLoopAction.STOP), bad(e, 46))
    }
    @Test fun missingStreamStillStopsWithoutGraceDelay() {
        val e = running()
        assertEquals(listOf(HeartRateLoopAction.STOP), e.tick(39000))
    }
}
