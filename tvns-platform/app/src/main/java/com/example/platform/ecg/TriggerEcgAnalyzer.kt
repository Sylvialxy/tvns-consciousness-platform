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
    private var provisional = 0
    private var pendingBeat: Long? = null
    private var pendingRate: Double? = null
    private var pendingAt = 0L

    @Synchronized fun reset() {
        residual.reset()
        rmssdRejection = null
        verifiedTailSamples = 0
        provisional=0; pendingBeat=null; pendingRate=null; stableRecoveryRr=0
        buffer.clear(); invalidSource.clear(); sampleCount = 0; cachedRmssd = null; rmssdCounter = 0
        publishedHr=null;hrUpdatedAtMs=0
        totalSamples = 0; rmssdUpdatedAtMs = 0; heartRateEstimator.reset()
        // Sequence remains monotonic across collection gaps and resets.
    }
    @Synchronized fun accept(samples: DoubleArray, receivedAtMs: Long, sourceIssue: String? = null): TriggerEcgSample? {
        return analyze(samples,receivedAtMs,sourceIssue,false)
    }

    // Only genuine post-hit samples may be staged. A new hit, packet gap or
    // residual fault cancels the whole run. The native gate remains authoritative.
    @Synchronized internal fun acceptControl(samples: DoubleArray, receivedAtMs: Long,
        sourceIssue: String?, notched250: DoubleArray, recoveryOnly: Boolean): TriggerEcgSample? {
        verifiedTailSamples = 0
        val clean = residual.accept(notched250)==null && residualFraction.isFinite() &&
            residualFraction < 0.05 && samples.all { it.isFinite() }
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
        if (buffer.size < 200 * hrTiming.warmupSeconds) return TriggerEcgSample(sequence, receivedAtMs, null, null,
            "等待 ${hrTiming.warmupSeconds} 秒连续 ECG", "等待 ${rmssdTiming.warmupSeconds} 秒 ECG 窗口",
            sourceQualityIssue=sourceIssue,individualQualityAvailable=true)
        // Copy only the detector context on ordinary ticks, even with a 300s RMSSD window.
        val context = tail(200 * (hrTiming.warmupSeconds + 1))
        val short = context.copyOfRange(context.size - 200 * hrTiming.warmupSeconds, context.size)
        val offset = (context.size - 200 * (hrTiming.warmupSeconds)).coerceAtLeast(0)
        val peaksShort = TriggerRPeakDetector.detect(context).filter { it >= offset }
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
            normal.size.toDouble() / rr.size < 0.60 -> "有效RR不足60%"
            // Estimate only from a majority cluster of actually observed intervals.
            // One missed/extra beat should not invalidate all remaining good beats.
            consistent < 2 || consistent.toDouble() / rr.size < 0.50 -> "可信RR不足：${consistent}/${rr.size}（至少2个且占50%，中位数±30%），暂停触发"
            else -> null
        }
        val issue = sourceIssue ?: signalIssue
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
            val windowData = tail(200 * rmssdTiming.warmupSeconds)
            val peaks = TriggerRPeakDetector.detectLocally(windowData)
            val longRR = peaks.zipWithNext { a, b -> (b - a) * 5.0 }
            val badPrefix = IntArray(windowData.size + 1)
            val flags = invalidSource.iterator()
            repeat(invalidSource.size - windowData.size) { flags.next() }
            for (i in windowData.indices) badPrefix[i+1] = badPrefix[i] + if (flags.next()) 1 else 0
            // Compare each interval with neighbouring observed intervals, not
            // one minute-wide median that labels a gradual HR change as artifact.
            val clean = BooleanArray(longRR.size) { i ->
                badPrefix[peaks[i+1]+1] == badPrefix[peaks[i]]
            }
            val valid = longRR.mapIndexed { index, interval ->
                if (!clean[index]) return@mapIndexed false
                val nearby = ((index-5).coerceAtLeast(0)..(index+5).coerceAtMost(longRR.lastIndex))
                    .filter { clean[it] }.map { longRR[it] }.filter { it in 300.0..2000.0 }.sorted()
                val middle = nearby.getOrNull(nearby.size / 2) ?: 0.0
                // RMSSD is more sensitive to isolated timing errors than median HR.
                nearby.size >= 3 && interval in 300.0..2000.0 && abs(interval - middle) <= middle * 0.20
            }
            val differences = longRR.zipWithNext().mapIndexedNotNull { i, pair ->
                if (valid[i] && valid[i + 1]) (pair.second - pair.first) else null
            }
            val first = valid.indexOfFirst { it }
            val last = valid.indexOfLast { it }
            val coverage = if (first < 0) 0 else peaks[last + 1] - peaks[first]
            val requiredCoverage = rmssdTiming.warmupSeconds * 2 / 3
            val validCount = valid.count { it }
            val failures = buildList {
                if (valid.isEmpty() || validCount.toDouble() / valid.size < 0.70)
                    add("合格RR $validCount/${valid.size}（需70%）")
                if (differences.size < 20) add("相邻RR对 ${differences.size}/20")
                if (coverage < 200 * requiredCoverage)
                    add("RR覆盖 ${coverage / 200.0}/${requiredCoverage}秒")
            }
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
        if (sourceIssue!=null && stableRecoveryRr>=3 && beatFresh) {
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
            rawHeartRate, rr, tracked.status, latestBeat, rmssdUpdatedAtMs, heartRateUpdatedAtMs=hrUpdatedAtMs,
            sourceQualityIssue=sourceIssue ?: if(!finite || span !in 0.005..50.0) "ECG 非有限值、近乎平线或极大幅扰动" else null,
            individualQualityAvailable=true)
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
