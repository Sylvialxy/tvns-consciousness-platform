package com.example.platform.sj01

import com.example.platform.ecg.*
import com.example.platform.logic.heartrate.*
import java.io.File
import org.junit.Test
import org.junit.Assume.assumeTrue

class ParallelShadowReplayTest {
    private fun config(n:Int) = HeartRateLoopConfig(metric=FeedbackMetric.RMSSD,
        baselineSeconds=30, riseBpm=10.0, falling=true, percentageChange=true,
        initialWindowBaseline=true, windowVoting=true, sustainSeconds=n,
        stimulationSeconds=30, cooldownSeconds=5, qualityGraceSeconds=10, continuousBase=true)

    @Test fun twoDistinctVotesOnlyInSimulation() {
        val cfg=config(2)
        val sim=ParallelShadow(cfg,0)
        val formal=HeartRateLoop(cfg).apply { start(0); baseConfirmed(0) }
        fun feed(t:Long,v:Double,at:Long=t) {
            val frame=TriggerEcgSample(t,t,70.0,v,rmssdUpdatedAtMs=at)
            check(formal.sample(frame,t).isEmpty())
            sim.accept(frame,null,60,60,false)
        }
        feed(60000,50.0)
        feed(65000,40.0)
        feed(69000,40.0,65000)
        check(sim.loops.values.all { it.triggers==0 })
        feed(70000,40.0)
        check(sim.loops.getValue(cfg.metric).triggers==1 && formal.triggerCount==0)
        check(sim.loops.filterKeys { it!=cfg.metric }.values.all { it.triggers==0 })
    }

    @Test fun replayBothSessions() {
        assumeTrue(System.getenv("ROOT_CSV")!=null && System.getenv("OUT_CSV")!=null)
        val root=File(System.getenv("ROOT_CSV"))
        val output=File(System.getenv("OUT_CSV"))
        val old=FeedbackMetric.values().associateWith { it.warmupSeconds to it.intervalSeconds }
        try {
            old.keys.forEach { it.warmupSeconds=30; it.intervalSeconds=if(it==FeedbackMetric.HEART_RATE) 1 else 5 }
            output.bufferedWriter().use { w ->
                w.appendLine("session,N,metric,packets,frames,fresh,baseline,threshold,baseline_s,crossed,triggers,trigger_times_s,final_phase,fault_s,fault_reason")
                for(id in listOf("20261222_215934_990","20261222_222157_693")) {
                    val dir=File(root,"$id/250Hz")
                    val events=File(dir,"session_"+id+"_events_original_250Hz.csv").readLines()
                    val start=events.first { it.contains("BASE_A_ACK") }.split(',')[1].toLong()
                    val expected=events.first { it.contains("METRIC_BASELINE") }.substringAfter(";baseline=").substringBefore(";").toDouble()
                    val notch=BiquadNotchFilter(250)
                    val rs=StreamingEcgResampler(250,200)
                    val integrity=WristEcgIntegrity()
                    val preview=FilteredPreview()
                    val frames=mutableListOf<TriggerEcgSample>()
                    var seq=-1
                    var packets=0
                    File(dir,"session_"+id+"_ecg_original_250Hz.csv").useLines { lines ->
                        lines.drop(1).chunked(64).forEach { block ->
                            val row=block.first().split(',')
                            val at=row[3].toLong()
                            if(at>=start) {
                                check(block.size==64 && (seq<0 || row[4].toInt()==(seq+1)%256))
                                seq=row[4].toInt()
                                packets++
                                val x=block.map { it.split(',')[7].toDouble() }.toDoubleArray()
                                val issue=integrity.accept(x)
                                val y=notch.process(x)
                                preview.accept(y,rs.process(y),at,integrity.mainsOnly,issue,true)
                                preview.comparison?.let { frames.add(it) }
                            }
                        }
                    }
                    for(n in 1..3) {
                        val sim=ParallelShadow(config(n),start)
                        val batches=frames.map { sim.accept(it,null,30,30,false) }
                        for((metric,loop) in sim.loops) {
                            val reports=batches.map { it.reports.getValue(metric) }
                            fun time(i:Int)=(frames[i].receivedAtMs-start)/1000.0
                            val times=reports.indices.filter { reports[it].event=="SHADOW_TRIGGER" }
                            check(times.all { reports[it].fresh && reports[it].crossed })
                            val first=reports.indexOfFirst { it.phase==HeartRateLoopPhase.ARMED }
                            val threshold=reports.last().details.substringAfter(";threshold=").substringBefore(";")
                            w.appendLine(listOf(id,n,metric,packets,loop.frames,reports.count { it.fresh },loop.baseline,
                                threshold,if(first<0) "" else time(first),loop.crossings,times.size,
                                times.joinToString("|") { time(it).toString() },reports.last().phase,
                                loop.faultAtMs?.div(1000.0) ?: "",loop.faultReason ?: "").joinToString(","))
                            check(reports.count { it.event=="SHADOW_FAULT" } == if(loop.faultAtMs==null) 0 else 1)
                            check(loop.frames==if(id.contains("215934")) 211 else 144)
                            if(metric==FeedbackMetric.RMSSD) {
                                check(kotlin.math.abs(loop.baseline!!-expected)<0.00001)
                                check(times.size==(if(id.contains("215934")) listOf(2,1,1) else listOf(1,1,0))[n-1])
                            }
                        }
                    }
                }
            }
        } finally {
            old.forEach { (m,v) -> m.warmupSeconds=v.first; m.intervalSeconds=v.second }
        }
    }
}
