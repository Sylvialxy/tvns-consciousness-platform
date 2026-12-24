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

    @Test fun alternatingReasonsAndOldResultCannotRestartProtection() {
        val e = running()
        for(i in 36..46) {
            val t=i*1000L
            val frame=when(i%3) {
                0 -> TriggerEcgSample(i.toLong(),t,null,null,sourceQualityIssue="hard")
                1 -> TriggerEcgSample(i.toLong(),t,70.0,null,heartRateUpdatedAtMs=t-1000)
                else -> TriggerEcgSample(i.toLong(),t,null,null)
            }
            val result=e.sample(frame,t)
            if(i<46) assertTrue(result.isEmpty()) else assertEquals(listOf(HeartRateLoopAction.STOP),result)
        }
    }

    @Test fun freshRecoveryResetsProtection() {
        val e = running()
        for(i in 36..44) bad(e,i)
        e.sample(TriggerEcgSample(45,45000,75.0,null),45000)
        for(i in 46..55) assertTrue(bad(e,i).isEmpty())
        assertEquals(listOf(HeartRateLoopAction.STOP),bad(e,56))
    }

    @Test fun frequencyCanArriveAfterFrameWithoutBorrowingHeartRateStatus() {
        val f=TriggerEcgSample(1,31000,null,null,qualityIssue="HR warming",
            individualQualityAvailable=true,hrEstimatorPending=true,nuHf=50.0,lfHf=1.0,
            frequencyUpdatedAtMs=30000,rmssdStatus="RMSSD rejected")
        for(m in listOf(FeedbackMetric.NUHF, FeedbackMetric.LF_HF)) {
            assertNull(m.controlIssue(f))
            assertNotNull(m.controlIssue(f.copy(sourceQualityIssue="hard")))
            assertNotNull(m.controlIssue(f.copy(receivedAtMs=32000)))
            assertNotNull(m.controlIssue(f.copy(hrEstimatorPending=false)))
        }
        assertNotNull(FeedbackMetric.HEART_RATE.controlIssue(f))
        assertNotNull(FeedbackMetric.RMSSD.controlIssue(f))
    }

    @Test fun missingAnalysisFramesClearVotesEvenOnSlowMetrics() {
        val e=HeartRateLoop(HeartRateLoopConfig(metric=FeedbackMetric.LF_HF,initialWindowBaseline=true,
            windowVoting=true,sustainSeconds=2,riseBpm=0.5,recoveryBpm=0.2))
        e.start(0)
        fun put(t:Long,v:Double)=e.sample(TriggerEcgSample(t,t,70.0,null,lfHf=v,
            individualQualityAvailable=true,lfHfUpdatedAtMs=t),t)
        put(60000,1.0)
        put(65000,2.0)
        put(70000,2.0)
        assertTrue(put(75000,2.0).isEmpty())
        assertEquals(1,e.sustainedSeconds)
    }

    @Test fun pauseRequiresStopAckFreshResultAndManualResumeForEveryMetric() {
        for (metric in FeedbackMetric.values()) {
            val e=HeartRateLoop(HeartRateLoopConfig(metric=metric,continuousBase=true,initialWindowBaseline=true,
                baselineSeconds=30,metricWindowSeconds=30,qualityGraceSeconds=10))
            e.start(0); e.baseConfirmed(0)
            fun frame(t:Long, at:Long=t)=TriggerEcgSample(t,t,70.0,45.0,rmssdUpdatedAtMs=at,nuHf=50.0,
                lfHf=1.0,frequencyUpdatedAtMs=at,heartRateUpdatedAtMs=at,individualQualityAvailable=true)
            e.sample(frame(30000),30000)
            assertEquals(HeartRateLoopPhase.ARMED,e.phase)
            val ref=e.baseline
            for(i in 31..41) {
                val t=i*1000L
                val actions=e.sample(frame(t).copy(sourceQualityIssue="noise"),t)
                if(i<41) assertTrue(actions.isEmpty()) else assertEquals(listOf(HeartRateLoopAction.STOP),actions)
            }
            assertTrue(e.continueAfterQuality(41000).isEmpty())
            e.stopped(41200)
            assertEquals(HeartRateLoopPhase.QUALITY_PAUSED,e.phase)
            assertTrue(e.tick(100000).isEmpty())
            assertEquals(e.remainingSeconds(41200),e.remainingSeconds(100000))
            e.sample(frame(101000,41000),101000)
            assertFalse(e.canContinue(101000))
            assertTrue(e.sample(frame(102000),102000).isEmpty())
            assertTrue(e.canContinue(102000))
            assertFalse(e.canContinue(104000))
            e.sample(frame(105000),105000)
            assertEquals(listOf(HeartRateLoopAction.BASE),e.continueAfterQuality(105000))
            assertTrue(e.continueAfterQuality(105000).isEmpty())
            e.baseConfirmed(105200)
            assertEquals(HeartRateLoopPhase.COOLDOWN,e.phase)
            assertEquals(ref,e.baseline)
            assertEquals(1759L,e.remainingSeconds(105200))
        }
    }

    @Test fun pauseKeepsRecorderOpenButUnconfirmedStopIsTerminal() = kotlinx.coroutines.runBlocking {
        for (stopFails in listOf(false,true)) {
            var now=0L
            var bases=0
            var releases=0
            val events=mutableListOf<String>()
            val endpoint=object:HeartRateLoopEndpoint {
                override suspend fun baseConfirmed() { bases++ }
                override suspend fun startConfirmed() { error("unexpected B") }
                override fun cancelPendingStart() {}
                override suspend fun stopConfirmed() { check(!stopFails) }
                override fun release() { releases++ }
            }
            val e=HeartRateLoop(HeartRateLoopConfig(continuousBase=true,qualityGraceSeconds=10,
                initialWindowBaseline=true,metricWindowSeconds=30,baselineSeconds=30))
            val session=HeartRateLoopSession(e,endpoint,this,{now},{name,_,_-> events.add(name) },{})
            session.start()
            for(i in 30..41) {
                now=i*1000L
                session.sample(TriggerEcgSample(now,now,70.0,null,if(i>30)"noise" else null))
            }
            session.confirmContinue()
            assertEquals(1,bases)
            if(stopFails) {
                assertTrue(session.closed && !e.stopConfirmed)
                assertEquals(1,releases)
                continue
            }
            assertEquals(0,releases)
            assertFalse(session.closed)
            now=42000
            session.sample(TriggerEcgSample(now,now,70.0,null))
            assertEquals(1,bases)
            session.confirmContinue()
            assertEquals(2,bases)
            assertEquals(0,releases)
            session.stop()
            assertEquals(1,releases)
            assertEquals(1,events.count { it=="SESSION_END" })
        }
    }

    @Test fun warmupDoesNotPauseButBaselineSourceFaultStopsOnClock() {
        val e=HeartRateLoop(HeartRateLoopConfig(continuousBase=true,initialWindowBaseline=true,
            baselineSeconds=30,metricWindowSeconds=30,qualityGraceSeconds=10))
        e.start(0); e.baseConfirmed(0)
        for(i in 1..24) {
            val t=i*1000L
            assertTrue(e.sample(TriggerEcgSample(i.toLong(),t,null,null,
                sourceQualityIssue=if(i>=15) "artifact" else null),t).isEmpty())
        }
        assertTrue(e.tick(24999).isEmpty())
        assertEquals(listOf(HeartRateLoopAction.STOP),e.tick(25000))
        e.stopped(25100)
        e.sample(TriggerEcgSample(25,26000,70.0,null,postArtifactSamples=4200),26000)
        assertFalse(e.canContinue(26000))
        e.sample(TriggerEcgSample(26,27000,70.0,null),27000)
        assertEquals(listOf(HeartRateLoopAction.BASE),e.continueAfterQuality(27000))
        e.baseConfirmed(27100)
        assertEquals(HeartRateLoopPhase.BASELINE,e.phase)
        assertNull(e.baseline)
    }

    @Test fun rejectedFeedbackDuringResumeStopsAndFreezesUntilAnotherManualConfirmation() {
        val e = running()
        for (i in 36..46) bad(e,i)
        e.stopped(46500)
        val remaining = e.remainingSeconds(46500)
        e.sample(TriggerEcgSample(60,60000,70.0,null),60000)
        assertEquals(listOf(HeartRateLoopAction.BASE),e.continueAfterQuality(60000))
        assertEquals(listOf(HeartRateLoopAction.STOP),bad(e,61))
        assertEquals(HeartRateLoopPhase.STOPPING,e.phase)
        e.stopped(61800)
        assertEquals(HeartRateLoopPhase.QUALITY_PAUSED,e.phase)
        assertEquals(remaining,e.remainingSeconds(62000))
        assertTrue(e.continueAfterQuality(62000).isEmpty())
        e.sample(TriggerEcgSample(63,63000,70.0,null),63000)
        assertEquals(listOf(HeartRateLoopAction.BASE),e.continueAfterQuality(63000))
        e.baseConfirmed(63500)
        assertEquals(1,e.triggerCount)
        assertEquals(remaining,e.remainingSeconds(63500))
    }

    @Test fun confirmedTriggerSurvivesQualityPauseAndManualResume() {
        val e=running()
        assertEquals(1,e.triggerCount)
        for (i in 36..46) bad(e,i)
        e.stopped(46500)
        assertEquals(HeartRateLoopPhase.QUALITY_PAUSED,e.phase)
        assertEquals(1,e.triggerCount)
        e.sample(TriggerEcgSample(47,47000,70.0,null),47000)
        assertEquals(listOf(HeartRateLoopAction.BASE),e.continueAfterQuality(47000))
        e.baseConfirmed(47500)
        assertEquals(1,e.triggerCount)
        assertEquals(1,e.successfulTriggers)
    }
}
