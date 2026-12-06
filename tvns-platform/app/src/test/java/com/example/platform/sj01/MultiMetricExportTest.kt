package com.example.platform.sj01

import com.example.platform.ecg.EcgMetricsState
import com.example.platform.wristband.UniformEcgExport
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MultiMetricExportTest {
    @Test fun slowRatioFeedbackCanBuildBaselineAndTrigger() {
        val config=com.example.platform.logic.heartrate.HeartRateLoopConfig(
            baselineSeconds=30,riseBpm=0.2,recoveryBpm=0.1,sustainSeconds=3,
            metricFeedback=true,metricWarmupSeconds=300,windowVoting=false)
        val engine=com.example.platform.logic.heartrate.HeartRateLoop(config)
        engine.start(0)
        for(t in 0L..30000L step 5000L) engine.sample(
            com.example.platform.logic.heartrate.TriggerEcgSample(t,t,0.5,null),t)
        assertEquals(com.example.platform.logic.heartrate.HeartRateLoopPhase.ARMED,engine.phase)
        engine.sample(com.example.platform.logic.heartrate.TriggerEcgSample(35000,35000,0.8,null),35000)
        val actions=engine.sample(com.example.platform.logic.heartrate.TriggerEcgSample(40000,40000,0.8,null),40000)
        assertTrue(actions.contains(com.example.platform.logic.heartrate.HeartRateLoopAction.START))
    }
    @Test fun normalizedHfRejectsMissingPower() {
        assertNull(EcgMetricsState().nuHf)
        assertEquals(75.0, EcgMetricsState(lf=1.0,hf=3.0).nuHf!!, 0.0001)
    }
    @Test fun allExportRatesUseUniformTimeAndKeepSource() {
        val input=File.createTempFile("ecg-input", ".csv")
        val output=File.createTempFile("ecg-output", ".csv")
        try {
            input.writeText("session_id,sample_index,time,received,packet,index,raw,mv\n"+
                (0..500).joinToString("\n") { "s,$it,0,0,0,0,0,1.0" })
            val original=input.readText()
            for(rate in UniformEcgExport.rates) {
                UniformEcgExport.convert(input,output,rate)
                val rows=output.readLines().drop(1)
                assertEquals(2*rate+1,rows.size)
                rows.forEachIndexed { i,line ->
                    val cells=line.split(',')
                    assertEquals(i.toDouble()/rate,cells[2].toDouble(),1e-8)
                    assertEquals(rate,cells[5].toInt())
                }
                assertEquals(original,input.readText())
            }
        } finally { input.delete();output.delete() }
    }
}
