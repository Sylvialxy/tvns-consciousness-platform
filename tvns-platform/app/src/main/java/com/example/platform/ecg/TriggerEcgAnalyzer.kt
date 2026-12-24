package com.example.platform.ecg

import com.example.platform.logic.heartrate.TriggerEcgSample
import com.example.platform.logic.heartrate.FeedbackMetric
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sqrt

/** Receives the existing 200 Hz filtered/resampled wrist ECG stream in packet order. */
class TriggerEcgAnalyzer(private val independentRmssd: Boolean = false) {
    private val rmssdTiming get() = FeedbackMetric.RMSSD
    private val hrTiming get() = FeedbackMetric.HEART_RATE
    private val buffer = ArrayDeque<Double>()
    private val invalidSource = ArrayDeque<Boolean>()
    private var sampleCount = 0
    private var sequence = 0L
    private var cachedRmssd: Double? = null
    private var rmssdRejection: String? = null
    private var rmssdCounter = 0
    private var rmssdUpdatedAtMs = 0L
    private var totalSamples = 0L
    private var lastArtifactEnd = -1L
    internal val artifactAtFrame get() = lastArtifactEnd == totalSamples
    private var lastSegmentFrame = -1L
    private var artifactStart = -1L
    private var priorArtifactEnd = -1L
    private var previousCheck = 0L
    private var publishedHr: Double? = null
    private var hrUpdatedAtMs=0L
    private val heartRateEstimator = TemporalHeartRateEstimator()

    private val residual = WristEcgIntegrity()
    internal val residualFraction get() = residual.lastPowerFraction
    internal var stableRecoveryRr = 0
        private set
    // Number of contiguous 200 Hz samples accepted on this release frame only.
    internal var verifiedTailSamples = 0
        private set
    private var cleanFilteredSamples = 0
    private var reviewMains = false
    private var lastReviewedPeak = -1L
    private var provisional = 0
    private var pendingBeat: Long? = null
    private var pendingRate: Double? = null
    private var pendingAt = 0L

    @Synchronized fun reset() {
        residual.reset()
        cleanFilteredSamples=0; reviewMains=false; lastReviewedPeak = -1L
        rmssdRejection = null
        verifiedTailSamples = 0
        provisional=0; pendingBeat=null; pendingRate=null; stableRecoveryRr=0
        buffer.clear(); invalidSource.clear(); sampleCount = 0; cachedRmssd = null; rmssdCounter = 0
        publishedHr=null;hrUpdatedAtMs=0
        lastSegmentFrame = -1L
        artifactStart = -1L; priorArtifactEnd = -1L
        previousCheck = 0L; lastArtifactEnd = -1L
        totalSamples = 0; rmssdUpdatedAtMs = 0; heartRateEstimator.reset()
        // Sequence remains monotonic across collection gaps and resets.
    }
    @Synchronized fun accept(samples: DoubleArray, receivedAtMs: Long, sourceIssue: String? = null): TriggerEcgSample? {
        return analyze(samples,receivedAtMs,sourceIssue,false)
    }

    // Only genuine post-hit samples may be staged. A new hit, packet gap or
    // residual fault cancels the whole run. The native gate remains authoritative.
    @Synchronized internal fun acceptControl(samples: DoubleArray, receivedAtMs: Long,
        sourceIssue: String?, notched250: DoubleArray, recoveryOnly: Boolean, native: WristEcgIntegrity? = null): TriggerEcgSample? {
        verifiedTailSamples = 0
        val clean = residual.accept(notched250)==null && residualFraction.isFinite() &&
            residualFraction < 0.05 && samples.all { it.isFinite() }
        // Repeated native hits still block output. Track actual post-notch quality separately.
        val mains = native?.mainsOnly == true
        cleanFilteredSamples = if (clean && (sourceIssue == null || mains))
            minOf(1200,cleanFilteredSamples+samples.size) else 0
        reviewMains = mains && recoveryOnly && native?.mainsRecoveryOnly==true &&
            sourceIssue!=null && cleanFilteredSamples>=1000 && native.lastPowerFraction < 0.95
        if (!clean || (sourceIssue != null && !recoveryOnly)) {
            provisional=0; pendingBeat=null; pendingRate=null
        } else if (sourceIssue!=null || provisional>0) {
            provisional = minOf(200*5,provisional+samples.size)
        }
        return analyze(samples,receivedAtMs,sourceIssue,clean && provisional>0)
    }

    private fun analyze(samples: DoubleArray, receivedAtMs: Long, sourceIssue: String?, review: Boolean): TriggerEcgSample? {
        samples.forEach { buffer.addLast(it); invalidSource.addLast(sourceIssue != null || !it.isFinite()) }
        while (buffer.size > 200 * maxOf(rmssdTiming.warmupSeconds,hrTiming.warmupSeconds+6)) { buffer.removeFirst(); invalidSource.removeFirst() }
        sampleCount += samples.size
        totalSamples += samples.size
        if (sampleCount < 200) return null
        sampleCount %= 200
        sequence++
        // Check newly acquired samples with overlap, including packet/block boundaries.
        val latest = tail((totalSamples-previousCheck).toInt()+200)
        previousCheck = totalSamples
        val hard = latest.any { !it.isFinite() } || latest.maxOrNull()!!-latest.minOrNull()!! > 50.0
        if (hard) {
            cleanFilteredSamples=0; reviewMains=false; lastReviewedPeak = -1L
            val start = totalSamples - latest.size
            if (lastArtifactEnd < 0 || start > lastArtifactEnd) {
                priorArtifactEnd = lastArtifactEnd
                artifactStart = start
            }
            lastArtifactEnd = totalSamples
            cachedRmssd = null
            publishedHr = null
            heartRateEstimator.reset()
            provisional = 0
            pendingBeat = null
            pendingRate = null
        }
        val hardIssue = if (hard) "ECG 非有限值或极大幅扰动" else null
        val full = hrTiming.warmupSeconds * 200
        val sinceArtifact = if (lastArtifactEnd < 0) Int.MAX_VALUE else
            (totalSamples-lastArtifactEnd).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (buffer.size < full) {
            val wait = sourceIssue ?: hardIssue ?: if (sinceArtifact < full)
                "大幅扰动后重建心电窗口 ${sinceArtifact/200}/${hrTiming.warmupSeconds}秒"
                else "等待 ${hrTiming.warmupSeconds} 秒连续 ECG"
            return TriggerEcgSample(sequence,receivedAtMs,null,null,wait,wait,
                sourceQualityIssue=sourceIssue ?: hardIssue,individualQualityAvailable=true,
                postArtifactSamples=sinceArtifact)
        }
        // Recovery only: never build an initial baseline from a shortened window.
        val rebuilding = sinceArtifact < full
        val minimum = maxOf(1000, (full*2+2)/3)
        if (sinceArtifact < minimum) {
            if (!independentRmssd && sourceIssue == null && !hard)
                segmentedRmssd(sinceArtifact, receivedAtMs)?.let { return it }
            val wait = hardIssue ?: "扰动后连续心电 ${sinceArtifact/200}/${(minimum+199)/200}秒"
            return TriggerEcgSample(sequence,receivedAtMs,null,null,sourceIssue ?: wait,wait,
                sourceQualityIssue=sourceIssue ?: hardIssue,individualQualityAvailable=true,postArtifactSamples=sinceArtifact)
        }
        val context = tail(minOf(sinceArtifact, full+200))
        val offset = (context.size-full).coerceAtLeast(0)
        val short = context.copyOfRange(offset,context.size)
        // Long windows can span very different QRS amplitudes. Use local
        // thresholds, as RMSSD does, without inserting any missing beats.
        val detected = if (context.size > 2000) TriggerRPeakDetector.detectLocally(context)
            else TriggerRPeakDetector.detect(context)
        val peaksShort = detected.filter { it >= offset }
        val rr = peaksShort.zipWithNext { a, b -> (b - a) * 5.0 }
        val normal = rr.filter { it in 300.0..2000.0 }
        val finite = short.all { it.isFinite() }
        val span = if (finite) short.maxOrNull()!! - short.minOrNull()!! else Double.NaN
        val median = middle(normal)
        val consistent = normal.count { abs(it - median) <= median * 0.30 }
        val signalIssue = when {
            // Baseline movement alone must not reject otherwise consistent beats.
            !finite || span !in 0.005..50.0 -> "ECG 非有限值、近乎平线或极大幅扰动"
            rr.size < 2 -> "近期窗口仅检出 ${rr.size} 个RR，至少需要2个"
            rebuilding && (invalidSource.asSequence().drop(invalidSource.size-short.size).any { it } ||
                stableSuffix(peaksShort, median)<3 || context.lastIndex-peaksShort.last()>250) ->
                "扰动后等待连续稳定心搏"
            normal.size.toDouble() / rr.size < 0.60 -> "有效RR不足60%"
            // Estimate only from a majority cluster of actually observed intervals.
            // One missed/extra beat should not invalidate all remaining good beats.
            consistent < 2 || consistent.toDouble() / rr.size < 0.50 -> "可信RR不足：${consistent}/${rr.size}（至少2个且占50%，中位数±30%），暂停触发"
            else -> null
        }
        // Only release a recovery hold after agreement on the same five real peaks
        // in the rolling detector and a separate short-context pass.
        val reviewedPeak = peaksShort.lastOrNull()?.let { totalSamples-context.size+it }
        val verifiedMains = reviewedPeak!=null && reviewedPeak-lastReviewedPeak>=56 &&
            reviewMains && review && signalIssue==null && !rebuilding &&
            peaksShort.size>=5 && context.lastIndex-peaksShort.last()<=200 &&
            stableSuffix(peaksShort,median)>=4 && run {
                val local = tail(1000)
                val recent = TriggerRPeakDetector.detect(local)
                recent.size>=5 && recent.takeLast(5).zip(peaksShort.takeLast(5)).all { (a,b) ->
                    abs(a + context.size-local.size-b)<=3
                }
            }
        if (verifiedMains) {
            lastReviewedPeak = requireNotNull(reviewedPeak)
            // Mark only the four concordant intervals; never bridge to an older peak.
            val end = context.lastIndex-peaksShort.last()
            val n = context.size-peaksShort[peaksShort.size-5]
            val trailing = BooleanArray(end) { invalidSource.removeLast() }
            repeat(n-end) { invalidSource.removeLast() }
            repeat(n-end) { invalidSource.addLast(false) }
            for (i in trailing.indices.reversed()) invalidSource.addLast(trailing[i])
        }
        val effectiveSource = if (verifiedMains) null else sourceIssue
        val issue = effectiveSource ?: signalIssue
        stableRecoveryRr = 0
        if (review && signalIssue==null) {
            val start = context.size - provisional
            val peaks = peaksShort.filter { it >= start }
            if (peaks.size >= 4 && context.lastIndex-peaks.last() <= 250) {
                val count = stableSuffix(peaks, median)
                if (count >= 3) {
                    stableRecoveryRr = count
                    // Never include an outlying RR or bridge over it.
                    if (count < peaks.lastIndex) provisional = context.size - peaks[peaks.lastIndex-count]
                }
            }
        }
        if (sourceIssue==null && provisional>0) {
            if (stableRecoveryRr>=3) {
                // Only restore the verified tail, never a preceding hit or a hard fault.
                val n = minOf(provisional,invalidSource.size)
                verifiedTailSamples = n
                repeat(n) { invalidSource.removeLast() }
                repeat(n) { invalidSource.addLast(false) }
            }
            provisional=0
        }
        rmssdCounter++
        val rmssdEligible = issue == null || (independentRmssd && sourceIssue == null && finite && span in 0.005..50.0)
        // A rejected window cannot donate its cached result to the first clean frame.
        if (!rmssdEligible && !independentRmssd) cachedRmssd = null
        if (rmssdEligible && buffer.size >= 200 * rmssdTiming.warmupSeconds && (cachedRmssd == null || rmssdCounter >= rmssdTiming.intervalSeconds)) {
            rmssdCounter = 0
            rmssdUpdatedAtMs = receivedAtMs
            val windowData = tail(minOf(sinceArtifact,200 * rmssdTiming.warmupSeconds))
            val peaks = TriggerRPeakDetector.detectLocally(windowData)
            val (differences, failures) = assessPairs(peaks, windowData.size)
            rmssdRejection = failures.takeIf { it.isNotEmpty() }?.joinToString(" · ")
            cachedRmssd = if (rmssdRejection == null) sqrt(differences.map { it * it }.average()) else null
        }
        val trusted = normal.filter { abs(it - median) <= median * 0.30 }.sorted()
        val measuredMedian = middle(trusted).takeIf { trusted.isNotEmpty() }
        val rawHeartRate = measuredMedian?.let { 60000.0 / it }
        val latestPeak = peaksShort.lastOrNull()
        val latestBeat = latestPeak?.let { totalSamples - context.size + it }
        // Do not repeatedly present a window's old beats as current input.
        val beatFresh = latestPeak != null && (context.lastIndex - latestPeak) * 5.0 <=
            ((measuredMedian ?: 1000.0) * 1.6 + 500).coerceIn(1500.0, 3500.0)
        if (issue==null && beatFresh && stableRecoveryRr>=3 && pendingBeat!=null &&
            latestBeat!=null && latestBeat-pendingBeat!! >= 56 && receivedAtMs-pendingAt in 1..1500) {
            heartRateEstimator.primeRecovery(pendingRate,pendingAt,pendingBeat)
        }
        pendingRate=null; pendingBeat=null
        if (effectiveSource!=null && stableRecoveryRr>=3 && beatFresh) {
            pendingRate=rawHeartRate; pendingBeat=latestBeat; pendingAt=receivedAtMs
        }
        val tracked = heartRateEstimator.accept(if (issue == null && beatFresh) rawHeartRate else null, receivedAtMs, latestBeat)
        val outputIssue = issue ?: if (!beatFresh) "等待新的心搏" else if (tracked.heartRate == null) tracked.status else null
        val rmssdStatus = when {
            buffer.size < 200 * rmssdTiming.warmupSeconds -> "等待 ${rmssdTiming.warmupSeconds} 秒 ECG 窗口"
            !rmssdEligible -> "当前 ECG 质控未通过"
            cachedRmssd == null -> rmssdRejection ?: "等待有效RR"
            else -> null
        }
        if(outputIssue!=null) publishedHr=null
        else if(publishedHr==null || receivedAtMs-hrUpdatedAtMs>=hrTiming.intervalSeconds*1000L) {
            publishedHr=tracked.heartRate;hrUpdatedAtMs=receivedAtMs
        }
        return TriggerEcgSample(sequence, receivedAtMs,
            publishedHr, if (rmssdEligible) cachedRmssd else null, outputIssue, rmssdStatus,
            rawHeartRate, rr, tracked.status, latestBeat,
            recoveredMains=verifiedMains,postArtifactSamples=sinceArtifact,
            hrEstimatorPending=issue==null && beatFresh && tracked.heartRate==null, rmssdUpdatedAtMs=rmssdUpdatedAtMs, heartRateUpdatedAtMs=hrUpdatedAtMs,
            sourceQualityIssue=effectiveSource ?: if(!finite || span !in 0.005..50.0) "ECG 非有限值、近乎平线或极大幅扰动" else null,
            individualQualityAvailable=true)
    }

    // One isolated gap only. Both detectors see real samples in separate segments.
    private fun segmentedRmssd(since: Int, now: Long): TriggerEcgSample? {
        val size = 200 * rmssdTiming.warmupSeconds
        val start = totalSamples - size
        if (lastSegmentFrame >= 0 && sequence-lastSegmentFrame < rmssdTiming.intervalSeconds) return null
        if (since < 1000 || buffer.size < size || priorArtifactEnd > start ||
            artifactStart - start < 1000 || invalidSource.asSequence().drop(buffer.size-size).any { it }) return null
        val data = tail(size)
        val before = data.copyOfRange(0, (artifactStart-start).toInt())
        val after = data.copyOfRange(size-since, size)
        if (listOf(before, after).any { it.maxOrNull()!! - it.minOrNull()!! !in 0.005..50.0 }) return null
        val left = TriggerRPeakDetector.detectLocally(before)
        val right = TriggerRPeakDetector.detectLocally(after)
        if (left.size < 3 || right.size < 5 || after.lastIndex-right.last() > 200) return null
        val local = TriggerRPeakDetector.detect(tail(1000))
        if (local.size < 5 || local.takeLast(5).zip(right.takeLast(5)).any { (a,b) ->
                abs(a + since - 1000 - b) > 3 }) return null
        val rr = right.zipWithNext { a,b -> (b-a)*5.0 }
        if (stableSuffix(right, middle(rr)) < 4) return null
        val peaks = left + right.map { it + size - since }
        val (pairs, failures) = assessPairs(peaks, size, left.lastIndex)
        if (failures.isNotEmpty()) return null
        lastSegmentFrame = sequence
        val value = sqrt(pairs.map { it*it }.average())
        return TriggerEcgSample(sequence, now, null, value, "心率窗口重建中",
            observedRrMs=rr, rmssdUpdatedAtMs=now, individualQualityAvailable=true,
            postArtifactSamples=since, segmentedRmssdPairs=pairs.size)
    }

    private fun assessPairs(peaks: List<Int>, size: Int, gap: Int = -1): Pair<List<Double>, List<String>> {
        val longRR = peaks.zipWithNext { a, b -> (b - a) * 5.0 }
        val badPrefix = IntArray(size + 1)
        val flags = invalidSource.iterator()
        repeat(invalidSource.size - size) { flags.next() }
        for (i in 0 until size) badPrefix[i+1] = badPrefix[i] + if (flags.next()) 1 else 0
        // Compare each interval with neighbouring observed intervals, not
        // one minute-wide median that labels a gradual HR change as artifact.
        val clean = BooleanArray(longRR.size) { i ->
            i != gap && badPrefix[peaks[i+1]+1] == badPrefix[peaks[i]]
        }
        val valid = longRR.mapIndexed { index, interval ->
            if (!clean[index]) return@mapIndexed false
            val nearby = ((index-5).coerceAtLeast(0)..(index+5).coerceAtMost(longRR.lastIndex))
                .filter { clean[it] && (gap < 0 || (it < gap) == (index < gap)) }.map { longRR[it] }.filter { it in 300.0..2000.0 }.sorted()
            val middle = nearby.getOrNull(nearby.size / 2) ?: 0.0
            // RMSSD is more sensitive to isolated timing errors than median HR.
            nearby.size >= 3 && interval in 300.0..2000.0 && abs(interval - middle) <= middle * 0.20
        }
        val differences = longRR.zipWithNext().mapIndexedNotNull { i, pair ->
            if (valid[i] && valid[i + 1]) (pair.second - pair.first) else null
        }
        val first = valid.indexOfFirst { it }
        val last = valid.indexOfLast { it }
        val coverage = if (gap >= 0) valid.indices.sumOf { if (valid[it]) peaks[it+1]-peaks[it] else 0 }
            else if (first < 0) 0 else peaks[last + 1] - peaks[first]
        val requiredCoverage = rmssdTiming.warmupSeconds * 2 / 3
        val validCount = valid.count { it }
        val failures = buildList {
            if (gap >= 0 && (valid.size-gap-1 < 4 || !valid.takeLast(4).all { it }))
                add("扰动后等待连续合格RR")
            if (valid.isEmpty() || validCount.toDouble() / valid.size < 0.70)
                add("合格RR $validCount/${valid.size}（需70%）")
            if (differences.size < 20) add("相邻RR对 ${differences.size}/20")
            if (coverage < 200 * requiredCoverage)
                add("RR覆盖 ${coverage / 200.0}/${requiredCoverage}秒")
        }
        return differences to failures
    }

    internal fun stableSuffix(peaks: List<Int>, median: Double): Int {
        var count = 0
        for (i in peaks.lastIndex downTo 1) {
            val rr = (peaks[i]-peaks[i-1])*5.0
            if (rr !in 300.0..2000.0 || abs(rr-median)>median*0.20) break
            count++
        }
        return count
    }

    private fun tail(n: Int): DoubleArray {
        val result = DoubleArray(minOf(n, buffer.size))
        val values = buffer.descendingIterator()
        for (i in result.indices.reversed()) result[i] = values.next()
        return result
    }

    private fun middle(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted(); val index = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[index - 1] + sorted[index]) / 2 else sorted[index]
    }
}
