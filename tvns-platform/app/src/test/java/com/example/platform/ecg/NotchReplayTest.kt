package com.example.platform.ecg

import com.example.platform.logic.heartrate.*
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

import kotlin.math.*

class NotchReplayTest {
    @Test fun compare() {
        assumeTrue(System.getenv("NOTCH_DIR")!=null)
        val dest=File(System.getenv("NOTCH_DIR")).apply { mkdirs() }
        val metrics=FeedbackMetric.values()
        val old=metrics.associateWith { it.warmupSeconds to it.intervalSeconds }
        try {
            metrics.forEach { it.warmupSeconds=30; it.intervalSeconds=if(it==FeedbackMetric.HEART_RATE) 1 else 5 }
            val id="20261222_222157_693"
            val dir=File(System.getenv("ROOT_CSV"),"$id/250Hz")
            val start=File(dir,"session_"+id+"_events_original_250Hz.csv").useLines { lines ->
                lines.first { it.contains("BASE_A_ACK") }.split(',')[1].toLong()
            }
            val raw=File(dir,"session_"+id+"_ecg_original_250Hz.csv").useLines { lines ->
                lines.drop(1).chunked(64).map { block ->
                    val row=block.first().split(',')
                    check(block.size==64)
                    Triple(row[3].toLong(),row[4].toInt(),block.map { it.split(',')[7].toDouble() }.toDoubleArray())
                }.filter { it.first>=start }.toList()
            }
            check(raw.zipWithNext().all { (a,b) -> (a.second+1)%256==b.second })
            File(dest,"frames.csv").bufferedWriter().use { out ->
                out.appendLine("case,filter,second,time_s,source,raw_fraction,residual_fraction,rms50_mv,stable_rr,"+
                    metrics.joinToString(",") { "$it,"+it+"_eligible,"+it+"_fresh" })
                for ((name,qs) in linkedMapOf("Q30" to listOf(30), "Q20" to listOf(20), "Q15" to listOf(15),
                    "Q10" to listOf(10), "Q5" to listOf(5), "Q30x2" to listOf(30,30), "Q15x2" to listOf(15,15),
                    "Q10x2" to listOf(10,10), "none" to emptyList<Int>())) {
                    for(test in listOf("original","clean_after_hit","clean_tail")) {
                        val cut=if(test=="clean_after_hit") 415 else 438
                        val packets=if(test=="original") raw else raw.take(cut)+raw.take(195).map {
                            it.copy(first=it.first-raw.first().first+raw[cut-1].first+256)
                        }
                        val filters=qs.map { BiquadNotchFilter(250,50.0,it.toDouble()) }
                        val qc=WristEcgIntegrity()
                        val rs=StreamingEcgResampler(250,200)
                        val channel=MainsRecoveryReplayTest.Channel(true)
                        val last=mutableMapOf<FeedbackMetric,Long>()
                        val y=mutableListOf<Double>()
                        val samples=mutableListOf<Double>()
                        var sec=0
                        for((t,_,x) in packets) {
                            val issue=qc.accept(x)
                            val notched=filters.fold(x){ arr,filter -> filter.process(arr) }
                            val data=rs.process(notched)
                            y.addAll(notched.toList())
                            samples.addAll(data.toList())
                            val f=channel.process(data,t,issue,qc.mainsRecoveryOnly,notched) ?: continue
                            var re=0.0
                            var im=0.0
                            for(i in 0 until 250) {
                                val a=2*PI*50*i/250
                                re+=y[250*sec+i]*cos(a)
                                im+=y[250*sec+i]*sin(a)
                            }
                            sec++
                            val source=when {
                                issue==null -> "clear"
                                qc.mainsRecoveryOnly -> "hold"
                                qc.mainsOnly -> "hit"
                                else -> "hard"
                            }
                            val fields=metrics.flatMap { m ->
                                val at=m.updatedAt(f)
                                val ok=f.qualityIssue==null && m.value(f)!=null && t-at in 0..(m.intervalSeconds*2000L+1500)
                                val fresh=ok && at>(last[m] ?: 0L)
                                if(fresh) last[m]=at
                                if(issue!=null) check(!ok)
                                listOf(m.value(f) ?: "",ok,fresh)
                            }
                            out.appendLine((listOf(test,name,sec,(t-start)/1000.0,source,qc.lastPowerFraction,
                                channel.analyzer.residualFraction,sqrt(2*(re*re+im*im))/250,channel.analyzer.stableRecoveryRr)+fields).joinToString(","))
                        }
                        if(test=="original") {
                            check(sec==144)
                            File(dest,"peaks_"+name+".txt").writeText(TriggerRPeakDetector.detectLocally(samples.toDoubleArray()).joinToString(","))
                            if(name=="none") File(dest,"raw.txt").writeText(y.joinToString(","))
                        }
                    }
                }
            }
        } finally { old.forEach { (m,v) -> m.warmupSeconds=v.first; m.intervalSeconds=v.second } }
    }
}
