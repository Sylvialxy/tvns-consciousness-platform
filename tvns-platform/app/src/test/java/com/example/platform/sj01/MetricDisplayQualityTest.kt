package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class MetricDisplayQualityTest {
    @Test fun staleHistoryKeepsItsTimestampAndNewCollectionDropsIt() {
        val cache=MetricDisplayCache()
        val sample=TriggerEcgSample(1,1000,75.0,null)
        assertTrue(cache.present(FeedbackMetric.HEART_RATE,sample,1000,1).current)
        val history=cache.present(FeedbackMetric.HEART_RATE,sample.copy(receivedAtMs=2000,heartRate=null,qualityIssue="RR不足"),9000,1)
        assertFalse(history.current);assertEquals(75.0,history.value!!,0.0);assertEquals(8L,history.ageSeconds)
        assertNull(cache.present(FeedbackMetric.HEART_RATE,null,10_000,2).value)
    }
    @Test fun onlyTheAffectedMetricIsHiddenUnlessSourceIsFaulty() {
        val cache=MetricDisplayCache()
        val sample=TriggerEcgSample(1,10_000,null,30.0,qualityIssue="等待新心搏",rmssdUpdatedAtMs=10_000,
            nuHf=55.0,frequencyUpdatedAtMs=10_000,individualQualityAvailable=true)
        assertFalse(cache.present(FeedbackMetric.HEART_RATE,sample,10_000,1).current)
        assertTrue(cache.present(FeedbackMetric.RMSSD,sample,10_000,1).current)
        assertTrue(cache.present(FeedbackMetric.NUHF,sample,10_000,1).current)
        val bad=sample.copy(sourceQualityIssue="原始采样异常")
        assertFalse(cache.present(FeedbackMetric.RMSSD,bad,10_000,1).current)
        assertFalse(cache.present(FeedbackMetric.NUHF,bad,10_000,1).current)
    }
    @Test fun anExpiredFrequencyResultIsHistoryNotCurrent() {
        val cache=MetricDisplayCache()
        val sample=TriggerEcgSample(1,10_000,70.0,null,nuHf=55.0,frequencyUpdatedAtMs=10_000,individualQualityAvailable=true)
        assertTrue(cache.present(FeedbackMetric.NUHF,sample,10_000,1).current)
        val expiredAt=10_000+FeedbackMetric.NUHF.intervalSeconds*2000L+2000
        val held=cache.present(FeedbackMetric.NUHF,sample.copy(receivedAtMs=expiredAt),expiredAt,1)
        assertFalse(held.current);assertEquals((expiredAt-10_000)/1000,held.ageSeconds)
    }
    @Test fun displayIndependenceNeverBypassesTheControlQualityGate() {
        val loop=HeartRateLoop(HeartRateLoopConfig(metric=FeedbackMetric.NUHF,initialWindowBaseline=true))
        loop.start(0)
        val good=TriggerEcgSample(1,1000,70.0,null,nuHf=50.0,frequencyUpdatedAtMs=1000,individualQualityAvailable=true)
        loop.sample(good,1000)
        assertEquals(HeartRateLoopPhase.ARMED,loop.phase)
        val questionable=good.copy(sequence=2,receivedAtMs=2000,heartRate=null,qualityIssue="可信RR不足",nuHf=90.0,frequencyUpdatedAtMs=2000)
        assertTrue(loop.sample(questionable,2000).isEmpty())
        val shown=HeartRateThresholdPresentation.present(loop,questionable,2000,null)
        assertEquals(90.0,shown.heartRate!!,0.0)
        assertEquals("触发暂停 · 等待合格心搏",shown.status)
        assertEquals(0,loop.triggerCount)
    }
    @Test fun legacySamplesKeepTheirOriginalGlobalQualityRule() {
        val sample=TriggerEcgSample(1,1000,70.0,null,qualityIssue="质控失败",nuHf=50.0,frequencyUpdatedAtMs=1000)
        assertEquals("质控失败",FeedbackMetric.NUHF.displayIssue(sample))
    }
    @Test fun statisticsCountEpisodesAndDoNotCountEveryRefreshAsFailure() {
        val stats=MetricQualityStats();val hr=FeedbackMetric.HEART_RATE
        stats.observe(hr,1000,"可信RR不足：1/3");stats.observe(hr,2000,"可信RR不足：1/4");stats.observe(hr,3000,null)
        val result=stats.snapshot(hr,3000).getValue("心搏或RR质量不足")
        assertEquals(1,result.episodes);assertEquals(2000L,result.durationMs)
        assertEquals(result,stats.snapshot(hr,3000).getValue("心搏或RR质量不足"))
        stats.reset();assertTrue(stats.snapshot(hr,3000).isEmpty())
    }
    @Test fun statisticsIdentifyStreamLossInsteadOfExtendingPreviousNoise() {
        val stats=MetricQualityStats();val hr=FeedbackMetric.HEART_RATE
        stats.observe(hr,1000,null)
        val gap=stats.snapshot(hr,5000).getValue("采集更新中断")
        assertEquals(1,gap.episodes);assertEquals(2500L,gap.durationMs)
        stats.observe(hr,5000,null)
        assertEquals(gap,stats.snapshot(hr,5000).getValue("采集更新中断"))
    }
}
