package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class HeartRateThresholdPresentationTest {
    @Test fun baselineShowsRemainingValidSecondsAndPausesDuringMissingData() {
        val engine=HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30))
        engine.start(0)
        for(i in 0..10) engine.sample(TriggerEcgSample(i.toLong(),i*1000L,70.0,null),i*1000L)
        val running=HeartRateThresholdPresentation.present(engine,TriggerEcgSample(10,10000,70.0,null),10000,null)
        assertEquals(10,running.baselineProgress!!.completedSeconds)
        assertEquals(20,running.baselineProgress.remainingSeconds)
        assertFalse(running.baselineProgress.paused)
        val missing=TriggerEcgSample(11,11000,null,null,"信号波动")
        engine.sample(missing,11000)
        val paused=HeartRateThresholdPresentation.present(engine,missing,19000,10000L to 70.0)
        assertTrue(paused.baselineProgress!!.paused)
        assertEquals(20,paused.baselineProgress.remainingSeconds) // Wall time cannot consume valid-data time.
        assertTrue(paused.status.contains("暂停"))
        engine.sample(TriggerEcgSample(20,20000,70.0,null),20000)
        val resumedSample=TriggerEcgSample(21,21000,70.0,null)
        engine.sample(resumedSample,21000)
        val resumed=HeartRateThresholdPresentation.present(engine,resumedSample,21000,null)
        assertFalse(resumed.baselineProgress!!.paused)
        assertEquals(19,resumed.baselineProgress.remainingSeconds)
    }

    @Test fun baselineProgressIsAbsentBeforeStartingAndAfterCompletion() {
        assertNull(HeartRateThresholdPresentation.present(null,null,0,null).baselineProgress)
        assertNull(HeartRateThresholdPresentation.present(armed(),TriggerEcgSample(31,31000,70.0,null),31000,null).baselineProgress)
    }
    private fun armed(): HeartRateLoop {
        val engine = HeartRateLoop(HeartRateLoopConfig(baselineSeconds=30,riseBpm=5.0,
            sustainSeconds=3,recoveryBpm=2.0,windowVoting=true))
        engine.start(0)
        for (i in 0..30) engine.sample(TriggerEcgSample(i.toLong(),i*1000L,70.0,null),i*1000L)
        assertEquals(HeartRateLoopPhase.ARMED,engine.phase)
        return engine
    }

    @Test fun belowThresholdShowsDistanceFromTheSameCurrentValue() {
        val engine=armed()
        val value=HeartRateThresholdPresentation.present(engine,TriggerEcgSample(31,31000,72.5,null),31000,null)
        assertEquals(72.5,value.heartRate!!,0.0)
        assertEquals(75.0,value.threshold!!,0.0)
        assertEquals("距触发阈值 2.5 bpm",value.status)
        assertFalse(value.updating)
    }

    @Test fun recentCachedValueAboveThresholdCannotClaimANewCrossing() {
        val engine=armed()
        val value=HeartRateThresholdPresentation.present(engine,
            TriggerEcgSample(32,32000,null,null,"更新中"),32000,31500L to 90.0)
        assertEquals(90.0,value.heartRate!!,0.0)
        assertTrue(value.updating)
        assertEquals("等待有效心率 · 更新中",value.status)
        assertEquals(0,engine.triggerCount)
    }

    @Test fun expiredMeasurementIsExplicitlyHistorical() {
        val engine=armed()
        val value=HeartRateThresholdPresentation.present(engine,
            TriggerEcgSample(31,31000,90.0,null),38000,31000L to 90.0)
        assertEquals(90.0,value.heartRate!!,0.0)
        assertEquals(7L,value.historyAgeSeconds)
        assertTrue(value.updating)
        assertEquals(0,engine.triggerCount)
        assertEquals("采集更新中断 · 等待新数据",value.status)
    }

    @Test fun progressReflectsActualWindowVotes() {
        val engine=armed()
        for(i in 31..32) engine.sample(TriggerEcgSample(i.toLong(),i*1000L,76.0,null),i*1000L)
        val value=HeartRateThresholdPresentation.present(engine,
            TriggerEcgSample(32,32000,76.0,null),32000,null)
        assertEquals("越阈 2/3 次 · 确认中",value.status)
        assertEquals(HeartRateLoopPhase.ARMED,engine.phase)
    }

    @Test fun startRequestIsNotShownAsHardwareConfirmedAndCooldownBlocksRetrigger() {
        val engine=armed()
        for(i in 31..34) engine.sample(TriggerEcgSample(i.toLong(),i*1000L,76.0,null),i*1000L)
        val sample=TriggerEcgSample(34,34000,76.0,null)
        assertEquals("已满足条件 · 正在写入 B 参数",HeartRateThresholdPresentation.present(engine,sample,34000,null).status)
        engine.started(34000)
        assertTrue(HeartRateThresholdPresentation.present(engine,sample,34000,null).status.startsWith("B 参数已回读"))
        engine.sample(TriggerEcgSample(39,39000,90.0,null),39000)
        engine.tick(39000); engine.stopped(39000)
        val value=HeartRateThresholdPresentation.present(engine,TriggerEcgSample(40,40000,90.0,null),40000,null)
        assertTrue(value.status.startsWith("再触发锁定中"))
        assertEquals(1,engine.triggerCount)
    }

    @Test fun collectingWithoutLoopDoesNotInventAThreshold() {
        val value=HeartRateThresholdPresentation.present(null,TriggerEcgSample(1,1000,80.0,null),1000,null)
        assertNull(value.threshold)
        assertEquals("开始闭环后建立触发阈值",value.status)
    }
}
