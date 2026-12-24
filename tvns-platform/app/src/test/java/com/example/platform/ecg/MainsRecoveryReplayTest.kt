package com.example.platform.ecg

import com.example.platform.logic.heartrate.*
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

class MainsRecoveryReplayTest {
    @Test fun segmentedWindowNeverBridgesAnAmplitudeStep() {
        val a = TriggerEcgAnalyzer()
        val oldHr = FeedbackMetric.HEART_RATE.warmupSeconds
        val window = FeedbackMetric.RMSSD.warmupSeconds
        FeedbackMetric.HEART_RATE.warmupSeconds = window
            try {
            fun feed(i:Int, step:Boolean=false): TriggerEcgSample {
                val data = DoubleArray(200) {
                    val x = (i*200+it)%160-40.0
                    if (step && it==80) 100.0 else kotlin.math.exp(-x*x/10.0)
                }
                return a.accept(data,i*1000L)!!
            }
            for (i in 1..window) feed(i)
            check(feed(window+1,true).rmssd==null)
            val results = (2..10).map { feed(window+it) }
            check(results.take(5).all { it.rmssd == null })
            val rebuilt = results.first { it.segmentedRmssdPairs>=20 }
            check(rebuilt.rmssd == 0.0 && FeedbackMetric.RMSSD.controlIssue(rebuilt)==null)
            check(FeedbackMetric.HEART_RATE.controlIssue(rebuilt)!=null)
            check(FeedbackMetric.RMSSD.controlIssue(rebuilt.copy(sourceQualityIssue="hit"))!=null)
            check(feed(window+11,true).rmssd==null)
            check((12..20).all { feed(window+it).segmentedRmssdPairs==0 })
        } finally { FeedbackMetric.HEART_RATE.warmupSeconds = oldHr }
    }

    @Test fun renewedFaultDiscardsProvisionalSamples() {
        val window = ControlSpectrumWindow()
        repeat(4) { check(window.accept(DoubleArray(200){1.0},"hold",true).isEmpty()) }
        check(window.accept(DoubleArray(200),"fault",false).isEmpty())
        val n = minOf(FeedbackMetric.NUHF.warmupSeconds, FeedbackMetric.LF_HF.warmupSeconds)
        repeat(n-1) { check(window.accept(DoubleArray(200){2.0},null,false).isEmpty()) }
        check(window.accept(DoubleArray(200){2.0},null,false).first().samples.all { it==2.0 })
    }

    internal class Channel(val optimized: Boolean, val verifySpectrum: Boolean = false) {
        val analyzer = TriggerEcgAnalyzer()
        val windows = ControlSpectrumWindow()
        var nu: Double? = null
        var ratio: Double? = null
        var stamp = 0L
        fun process(data: DoubleArray, t: Long, issue: String?, recovery: Boolean, notched: DoubleArray, native: WristEcgIntegrity?=null): TriggerEcgSample? {
            if(issue!=null) { nu=null; ratio=null; stamp=0 }
            val result=analyzer.acceptControl(data,t,issue,notched,recovery,native)
            if(verifySpectrum && analyzer.artifactAtFrame) { nu=null; ratio=null; stamp=0 }
            val batches=if(verifySpectrum) windows.acceptControl(data,issue,recovery,result!=null,analyzer.verifiedTailSamples,analyzer.artifactAtFrame)
                else windows.accept(data,issue,recovery)
            check(issue==null || batches.isEmpty())
            for(batch in batches) {
                check(batch.targets.size==2)
                val m=if(verifySpectrum) EcgProcessor.controlSpectrum(batch.samples) { if(System.getenv("SPECTRUM_TRACE")=="1") println("FREQ $t $it") }
                    else EcgProcessor.calculateHrvFrequencyMetrics(batch.samples)
                val sum=m.lf+m.hf
                val valid=sum.isFinite() && m.hf>0 && m.lf>=0
                nu=if(valid) 100*(m.hf/sum) else null
                ratio=if(valid) m.lf/m.hf else null
                if(verifySpectrum) batch.targets.forEach { windows.completed(it,valid) }
                stamp=t
            }
            return result?.copy(nuHf=nu,lfHf=ratio,frequencyUpdatedAtMs=stamp,lfHfUpdatedAtMs=stamp)
        }
    }

    @Test fun recoveryRequiresFreshBeatAndCancelledByNewHit() {
        val tracker=TemporalHeartRateEstimator()
        tracker.accept(null,1000,null)
        tracker.primeRecovery(75.0,1000,160L)
        check(tracker.accept(75.0,2000,160L).heartRate==null)
        tracker.accept(null,3000,null)
        check(tracker.accept(75.0,4000,480L).heartRate==null)
        check(tracker.accept(75.0,5000,640L).heartRate==75.0)
    }

    @Test fun verifiedRecoveryDoesNotPublishDuringHold() {
        val a=TriggerEcgAnalyzer()
        fun feed(i:Int,issue:String?,hold:Boolean): TriggerEcgSample {
            fun beats(rate:Int)=DoubleArray(rate) {
                val x=(i*rate+it)%(rate*4/5)-rate*0.2
                kotlin.math.exp(-x*x/10.0) + 0.002*kotlin.math.sin(6.283185307*it/rate)
            }
            return a.acceptControl(beats(200),i*1000L,issue,beats(250),hold)!!
        }
        for(i in 1..40) feed(i,null,false)
        for(i in 41..50) check(feed(i,"hit",false).heartRate==null)
        for(i in 51..54) {
            val frame=feed(i,"hold",true)
            check(frame.heartRate==null && frame.rmssd==null && frame.qualityIssue!=null)
        }
        check(a.stableRecoveryRr>=3) { "rr="+a.stableRecoveryRr+" fraction="+a.residualFraction }
        check(feed(55,null,false).heartRate!=null)
        for(i in 56..65) feed(i,"hit",false)
        for(i in 66..69) feed(i,"hold",true)
        check(feed(70,"hit",false).heartRate==null && a.stableRecoveryRr==0)
        check(feed(71,null,false).heartRate==null)
    }

    @Test fun cascadeIsPacketInvariantAndResettable() {
        val input=DoubleArray(2500) { kotlin.math.sin(it*0.17)+kotlin.math.cos(it*0.4*Math.PI) }
        val expected=BiquadNotchFilter(250,50.0,10.0).process(BiquadNotchFilter(250,50.0,10.0).process(input))
        val filter=WristControlNotch()
        val actual=filter.process(input.copyOfRange(0,64))+filter.process(input.copyOfRange(64,input.size))
        check(actual.contentEquals(expected))
        filter.reset()
        check(filter.process(input).contentEquals(expected))
    }

    @Test fun onlyVerifiedSuffixSurvivesRelease() {
        for(keep in listOf(0,2,4)) {
            val window=ControlSpectrumWindow()
            val n=minOf(FeedbackMetric.NUHF.warmupSeconds,FeedbackMetric.LF_HF.warmupSeconds)
            repeat(4) { i ->
                check(window.acceptControl(DoubleArray(200){i.toDouble()},"hold",true,true,0).isEmpty())
            }
            check(window.acceptControl(DoubleArray(50){5.0},null,false,false,0).isEmpty())
            check(window.acceptControl(DoubleArray(150){5.0},null,false,true,if(keep==0) 0 else (keep+1)*200).isEmpty())
            repeat(n-keep-2) { check(window.acceptControl(DoubleArray(200){6.0},null,false,true,0).isEmpty()) }
            val snapshot=window.acceptControl(DoubleArray(200){7.0},null,false,true,0).first().samples
            check(snapshot.size==200*n && snapshot[keep*200]==5.0)
            if(keep>0) check(snapshot.first()==4.0-keep)
        }
    }

    @Test fun failedSpectrumRechecksWithoutAcceleratingSuccess() {
        val w=ControlSpectrumWindow()
        fun second()=w.accept(DoubleArray(200),null,false)
        val m=FeedbackMetric.NUHF
        repeat(m.warmupSeconds-1) { second() }
        check(second().any { m in it.targets })
        w.completed(m,false)
        check(second().any { m in it.targets })
        w.completed(m,true)
        repeat(m.intervalSeconds-1) { check(second().none { m in it.targets }) }
        check(second().any { m in it.targets })
    }

    @Test fun sparseBeatsCannotSetFrequencyBaseline() {
        val sparse=DoubleArray(6000) { if(it<1200 && it%160==0) 1.0 else 0.0 }
        check(EcgProcessor.controlSpectrum(sparse).hf==0.0)
    }

    @Test fun suffixStopsAtOutlier() {
        val a=TriggerEcgAnalyzer()
        check(a.stableSuffix(listOf(0,160,210,370,530,690),800.0)==3)
        check(a.stableSuffix(listOf(0,160,320,480,530),800.0)==0)
    }

    @Test fun onlyFreshIndependentHrvCanPassEstimatorWarmup() {
        val frame = TriggerEcgSample(1,2000,null,45.0,qualityIssue="estimator",
            hrEstimatorPending=true,individualQualityAvailable=true,rmssdUpdatedAtMs=2000)
        fun accepted(s:TriggerEcgSample):Boolean {
            val loop=HeartRateLoop(HeartRateLoopConfig(metric=FeedbackMetric.RMSSD,
                initialWindowBaseline=true,continuousBase=true))
            loop.start(1000); loop.baseConfirmed(1000); loop.sample(s,2000)
            return loop.baseline!=null
        }
        check(accepted(frame))
        check(!accepted(frame.copy(sourceQualityIssue="hard")))
        check(!accepted(frame.copy(rmssdStatus="invalid")))
        check(!accepted(frame.copy(rmssdUpdatedAtMs=1000)))
        check(!accepted(frame.copy(hrEstimatorPending=false)))
    }

    @Test fun initialDcOffsetDoesNotLookLikeAnArtifactButRealStepsDo() {
        val rs=StreamingEcgResampler(250,200)
        val a=TriggerEcgAnalyzer()
        repeat(2) {
            rs.reset()
            a.reset()
            val block=rs.process(DoubleArray(250){79.0})
            check(block.size==200 && block.all { kotlin.math.abs(it-79.0)<0.001 })
            a.accept(block,1000)
            check(!a.artifactAtFrame)
            a.accept(rs.process(DoubleArray(250){180.0}),2000)
            check(a.artifactAtFrame)
        }
    }

    @Test fun disturbanceDuringInitialWindow() {
        val analyzer = TriggerEcgAnalyzer()
        val n=FeedbackMetric.HEART_RATE.warmupSeconds
        val burst=analyzer.accept(DoubleArray(200){if(it%7==0) 160.0 else -120.0},1000)!!
        check(burst.sourceQualityIssue!=null && burst.disturbanceWarning(n)!=null)
        check(burst.postArtifactSamples==0 && burst.heartRate==null)
        val clean=DoubleArray(200){kotlin.math.sin(it*0.03)}
        analyzer.accept(clean,2000)
        val next=analyzer.accept(clean,3000)!!
        check(next.sourceQualityIssue==null && next.disturbanceWarning(n)!=null)
        check(next.postArtifactSamples==200)
        analyzer.reset()
        check(analyzer.accept(clean,4000)!!.disturbanceWarning(n)==null)
    }

    @Test fun recordedBaselineDisturbance() {
        val file=System.getenv("BURST_CSV") ?: return
        val start=1798030489188L
        val a=TriggerEcgAnalyzer()
        val rs=StreamingEcgResampler(250,200)
        val notch=WristControlNotch()
        val qc=WristEcgIntegrity()
        var hits=0
        var rebuilding=0
        File(file).useLines { lines ->
            lines.drop(1).chunked(64).forEach { rows ->
                val t=rows.first().split(',')[3].toLong()
                if(t>=start) {
                    val x=rows.map { it.split(',')[7].toDouble() }.toDoubleArray()
                    val filtered=notch.process(x)
                    val frame=a.acceptControl(rs.process(filtered),t,qc.accept(x),filtered,qc.mainsRecoveryOnly)
                    if(frame!=null) {
                        if(a.artifactAtFrame) {
                            check(frame.disturbanceWarning(30)!=null && frame.heartRate==null)
                            hits++
                        } else if(frame.postArtifactSamples<6000) {
                            check(frame.disturbanceWarning(30)!=null)
                            rebuilding++
                        }
                    }
                }
            }
        }
        println("BASELINE_BURST hits=$hits rebuilding=$rebuilding")
        check(hits>0 && rebuilding>0)
    }

    @Test fun twoSecondsOfMainsRecoverWithoutPausingHeartRate() {
        val gate=WristEcgIntegrity()
        val notch=WristControlNotch()
        val rs=StreamingEcgResampler(250,200)
        val analyzer=TriggerEcgAnalyzer()
        val engine=HeartRateLoop(HeartRateLoopConfig(continuousBase=true,qualityGraceSeconds=10,
            initialWindowBaseline=true,metricWindowSeconds=30,baselineSeconds=30))
        engine.start(0); engine.baseConfirmed(0)
        var blocked=0
        for(i in 1..65) {
            val t=i*1000L
            val x=DoubleArray(250) { j ->
                val d=((i-1)*250+j)%200-60.0
                kotlin.math.exp(-d*d/12.0) + (if(i in 45..46) 3.0 else 0.005)*kotlin.math.sin(j*0.4*Math.PI)
            }
            val filtered=notch.process(x)
            val f=analyzer.acceptControl(rs.process(filtered),t,gate.accept(x),filtered,gate.mainsRecoveryOnly)!!
            if(i>=45 && f.heartRate==null) blocked++
            check(engine.sample(f,t).isEmpty())
            check(engine.tick(t).isEmpty())
            if(i>=44) check(engine.phase==HeartRateLoopPhase.ARMED)
        }
        println("TWO_SECONDS_MAINS blocked=$blocked")
        check(blocked in 2..10 && engine.feedbackCountdown(65000)==null)
    }

    @Test fun mainsReviewRejectsResidualNoiseFlatlineAndNewHits() {
        for (kind in listOf("clean","residual","flat","repeat")) {
            val gate=WristEcgIntegrity()
            val a=TriggerEcgAnalyzer()
            val series=(1..40).map { i ->
                fun beats(rate:Int)=DoubleArray(rate) { j ->
                    val d=((i-1)*rate+j)%(rate*3/4)-rate*0.2
                    kotlin.math.exp(-d*d/12.0)+0.002*kotlin.math.sin(j*6.28/rate)
                }
                val filtered=beats(250)
                val contaminated=DoubleArray(250) { filtered[it]+4*kotlin.math.sin(it*0.4*Math.PI) }
                val raw=if(i==38 || (kind=="repeat" && i>38)) contaminated else filtered
                val issue=gate.accept(raw)
                val signal=if(kind=="flat" && i>=38) DoubleArray(200) else beats(200)
                a.acceptControl(signal,i*1000L,issue,if(kind=="residual" && i>=38) contaminated else filtered,
                    gate.mainsRecoveryOnly,gate)!!
            }
            check(series[37].heartRate==null)
            if(kind=="clean") check(series.last().recoveredMains)
            else check(series.takeLast(2).none { it.recoveredMains || it.heartRate!=null }) { kind }
        }
    }

    @Test fun replay() {
        assumeTrue(System.getenv("MAINS_OUT")!=null)
        val metrics=FeedbackMetric.values()
        val old=metrics.associateWith { it.warmupSeconds to it.intervalSeconds }
        try {
            metrics.forEach { it.warmupSeconds=30; it.intervalSeconds=if(it==FeedbackMetric.HEART_RATE) 1 else 5 }
            val id="20261222_222157_693"
            val dir=File(System.getenv("ROOT_CSV"),"$id/250Hz")
            val input=System.getenv("MAINS_INPUT")?.let { File(it) }
            val standing=System.getenv("STANDING_REPLAY")=="1"
            if (standing) {
                FeedbackMetric.NUHF.intervalSeconds=30
                FeedbackMetric.LF_HF.intervalSeconds=30
            }
            val start=if(standing) System.getenv("BASE_ACK_MS")?.toLong() ?: 1798032708578L else input?.useLines { it.drop(1).first().split(',')[3].toLong() } ?: File(dir,"session_"+id+"_events_original_250Hz.csv").useLines { lines ->
                lines.first { it.contains("BASE_A_ACK") }.split(',')[1].toLong()
            }
            val raw=(input ?: File(dir,"session_"+id+"_ecg_original_250Hz.csv")).useLines { lines ->
                lines.drop(1).chunked(64).map { block ->
                    val row=block.first().split(',')
                    check(block.size==64)
                    Triple(row[3].toLong(),row[4].toInt(),block.map { it.split(',')[7].toDouble() }.toDoubleArray())
                }.filter { it.first>=start }.toList()
            }
            check(raw.zipWithNext().all { (a,b) -> (a.second+1)%256==b.second })
            File(System.getenv("MAINS_OUT")).bufferedWriter(Charsets.UTF_8).use { out ->
                out.write("\uFEFF")
                out.appendLine("case,version,frame,elapsed_s,source,raw50_fraction,residual50_fraction,stable_rr,verified_samples,quality,rmssd_status,rr_count,tail_intervals_ms,segmented_pairs,mains_recovered,"+
                    metrics.joinToString(",") { "$it,"+it+"_eligible,"+it+"_fresh,"+it+"_start,"+it+"_phase,"+it+"_reason" })
                for(test in if(input!=null && System.getenv("PAUSE_EXTENSION")=="1") listOf("original","appended_recovery") else if(input!=null) listOf("original") else listOf("original","clean_tail","clean_after_hit")) {
                    val notch=BiquadNotchFilter(250)
                    val cascade=WristControlNotch()
                    val rs=List(2) { StreamingEcgResampler(250,200) }
                    val qc=WristEcgIntegrity()
                    val channels=listOf(Channel(false),Channel(true,true))
                    val engines=metrics.associateWith { m ->
                        HeartRateLoop(HeartRateLoopConfig(metric=m,baselineSeconds=30,initialWindowBaseline=true,
                            continuousBase=true,windowVoting=true,sustainSeconds=if(standing) 1 else 2,percentageChange=true,
                            riseBpm=10.0,falling=m==FeedbackMetric.RMSSD || m==FeedbackMetric.NUHF,
                            stimulationSeconds=30,cooldownSeconds=if(standing) 2 else 5,recoverySeconds=if(standing) 2 else 5,recoveryBpm=if(standing) 2.0 else 5.0,qualityGraceSeconds=10)).apply {
                                start(start); baseConfirmed(start)
                            }
                    }
                    val last=channels.associateWith { mutableMapOf<FeedbackMetric,Long>() }
                    var count=0
                    var rejects=0
                    var hits=0
                    // Counterfactual: after 112s append the first 50s of the same recording.
                    val cut=if(test=="appended_recovery") raw.size else if(test=="clean_after_hit") 415 else 438
                    val packets=if(test=="original") raw else raw.take(cut)+raw.take(195).map {
                        it.copy(first=it.first-raw.first().first+raw[cut-1].first+256)
                    }
                    val ready = mutableMapOf<FeedbackMetric,Long>()
                    val resumed = mutableSetOf<FeedbackMetric>()
                    for((t,_,x) in packets) {
                        val issue=qc.accept(x)
                        val pair=channels.mapIndexed { i,channel ->
                            val notched=if(channel.optimized) cascade.process(x) else notch.process(x)
                            channel.process(rs[i].process(notched),t,issue,qc.mainsRecoveryOnly,notched,if(channel.optimized) qc else null)
                        }
                        if(pair[0]==null) continue
                        count++
                        val source=when {
                            issue==null -> "clear"
                            qc.mainsRecoveryOnly -> "hold"
                            qc.mainsOnly -> "hit"
                            else -> "hard"
                        }
                        if(source=="hit") hits++
                        if(pair.first()!!.rmssdStatus=="当前 ECG 质控未通过") rejects++
                        for((i,c) in channels.withIndex()) {
                            val f=pair[i]!!
                            val fields=metrics.flatMap { m ->
                                val at=m.updatedAt(f)
                                val ok=m.controlIssue(f)==null && m.value(f)!=null && t-at in 0..(m.intervalSeconds*2000L+1500)
                                val fresh=ok && at>(last.getValue(c)[m] ?: 0L)
                                if(fresh) last.getValue(c)[m]=at
                                if(issue!=null && !qc.mainsRecoveryOnly) check(!ok)
                                val engine=engines.getValue(m)
                                var fire=false
                                if(c.optimized) {
                                    // Exercise the watchdog before a late result can clear the deadline.
                                    if (standing && engine.feedbackCountdown(t-1)==0L) {
                                        if (HeartRateLoopAction.STOP in engine.tick(t-1)) engine.stopped(t-1)
                                    }
                                    fire=HeartRateLoopAction.START in engine.sample(f,t)
                                    if(fire) {
                                        check(fresh && (issue==null || qc.mainsRecoveryOnly) && engine.isBeyond(m.value(f)!!,10.0))
                                        engine.started(t)
                                    }
                                    if(HeartRateLoopAction.BASE in engine.tick(t)) engine.baseConfirmed(t)
                                    if(engine.phase==HeartRateLoopPhase.STOPPING) engine.stopped(t)
                                    if(test=="appended_recovery" && t>raw.last().first && m !in resumed) {
                                        check(!fire && engine.phase==HeartRateLoopPhase.QUALITY_PAUSED)
                                        if(engine.canContinue(t)) {
                                            val first=ready.getOrPut(m) { t }
                                            if(t-first>=3000) {
                                                check(engine.continueAfterQuality(t)==listOf(HeartRateLoopAction.BASE))
                                                engine.baseConfirmed(t)
                                                check(engine.phase==HeartRateLoopPhase.COOLDOWN)
                                                resumed.add(m)
                                            }
                                        } else ready.remove(m)
                                    }
                                }
                                listOf(m.value(f) ?: "",ok,fresh,if(c.optimized) fire else "",if(c.optimized) engine.phase else "",if(c.optimized && engine.phase==HeartRateLoopPhase.ERROR) engine.stopReason else if(c.optimized && engine.phase==HeartRateLoopPhase.QUALITY_PAUSED) engine.detail.replace(',','，') else "")
                            }
                            check(fields[13]==fields[19] && fields[14]==fields[20])
                            out.appendLine((listOf(test,if(c.optimized)"after" else "before",count,(t-start)/1000.0,
                                source,qc.lastPowerFraction,c.analyzer.residualFraction,c.analyzer.stableRecoveryRr,c.analyzer.verifiedTailSamples,f.qualityIssue ?: "",f.rmssdStatus ?: "",f.observedRrMs.size,f.observedRrMs.takeLast(6).joinToString("/"),f.segmentedRmssdPairs,f.recoveredMains)+fields).joinToString(","))
                        }
                    }
                    if(test=="appended_recovery") check(resumed.size==4) { "resumed=$resumed" }
                    check(channels.all { last.getValue(it).size==4 })
                    if(input==null && test=="original") check(count==144 && rejects==63 && hits==43)
                }
            }
        } finally { old.forEach { (m,v) -> m.warmupSeconds=v.first; m.intervalSeconds=v.second } }
    }
}
