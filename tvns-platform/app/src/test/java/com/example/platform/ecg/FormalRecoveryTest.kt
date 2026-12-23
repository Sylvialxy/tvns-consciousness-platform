package com.example.platform.ecg

import com.example.platform.logic.heartrate.FeedbackMetric
import kotlin.math.exp
import org.junit.Test

class FormalRecoveryTest {
    @Test fun recoveryRecomputesRmssdWithoutReusingPreFaultValue() {
        val analyzer = TriggerEcgAnalyzer()
        val end = FeedbackMetric.RMSSD.warmupSeconds
        fun feed(second: Int, issue: String? = null) = analyzer.accept(DoubleArray(200) {
            val x = ((second - 1) * 200 + it) % 160 - 60.0
            exp(-x*x/8)
        }, second * 1000L, issue)!!
        for (i in 1 until end) feed(i)
        val before = feed(end)
        check(before.heartRate != null && before.rmssd != null)
        val blocked = feed(end+1, "fault")
        check(blocked.qualityIssue=="fault" && blocked.heartRate==null && blocked.rmssd==null)
        val recovered = feed(end+2)
        check(recovered.qualityIssue==null && recovered.heartRate != null)
        check(recovered.rmssd != null && recovered.rmssdUpdatedAtMs == recovered.receivedAtMs)
        check(feed(end+3).rmssdUpdatedAtMs == recovered.rmssdUpdatedAtMs)
        analyzer.reset()
        val restart = feed(end+4)
        check(restart.heartRate==null && restart.rmssd==null)
    }
}
