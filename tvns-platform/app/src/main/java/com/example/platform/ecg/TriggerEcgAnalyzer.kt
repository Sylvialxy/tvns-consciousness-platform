package com.example.platform.ecg

import com.example.platform.logic.heartrate.TriggerEcgSample
import com.example.platform.logic.heartrate.FeedbackMetric
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sqrt

/** Receives the existing 200 Hz filtered/resampled wrist ECG stream in packet order. */
class TriggerEcgAnalyzer {
    private val rmssdTiming get() = FeedbackMetric.RMSSD
    private val hrTiming get() = FeedbackMetric.HEART_RATE
    private val buffer = ArrayDeque<Double>()
    private val invalidSource = ArrayDeque<Boolean>()
    private var sampleCount = 0
    private var sequence = 0L
    private var cachedRmssd: Double? = null
    private var rmssdCounter = 0
    private var rmssdUpdatedAtMs = 0L
    private var totalSamples = 0L
    private var publishedHr: Double? = null
    private var hrUpdatedAtMs=0L
    private val heartRateEstimator = TemporalHeartRateEstimator()

    @Synchronized fun reset() {
        buffer.clear(); invalidSource.clear(); sampleCount = 0; cachedRmssd = null; rmssdCounter = 0
        publishedHr=null;hrUpdatedAtMs=0
        totalSamples = 0; rmssdUpdatedAtMs = 0; heartRateEstimator.reset()
        // Sequence remains monotonic across collection gaps and resets.
    }
    @Synchronized fun accept(samples: DoubleArray, receivedAtMs: Long, sourceIssue: String? = null): TriggerEcgSample? {
        samples.forEach { buffer.addLast(it); invalidSource.addLast(sourceIssue != null || !it.isFinite()) }
        while (buffer.size > 200 * maxOf(rmssdTiming.warmupSeconds,hrTiming.warmupSeconds+6)) { buffer.removeFirst(); invalidSource.removeFirst() }
        sampleCount += samples.size
        totalSamples += samples.size
        if (sampleCount < 200) return null
        sampleCount %= 200
        sequence++
        if (buffer.size < 200 * hrTiming.warmupSeconds) return TriggerEcgSample(sequence, receivedAtMs, null, null,
            "等待 ${hrTiming.warmupSeconds} 秒连续 ECG", "等待 ${rmssdTiming.warmupSeconds} 秒 ECG 窗口")
        val data = buffer.toDoubleArray()
        val short = data.takeLast(200 * hrTiming.warmupSeconds).toDoubleArray()
        // Reuse up to ten seconds of observed beats so a brief noisy portion
        // need not erase the rate. Still refresh every second; do not synthesize RR.
        val context = data.takeLast(200 * (hrTiming.warmupSeconds + 1)).toDoubleArray()
        val offset = (context.size - 200 * (hrTiming.warmupSeconds)).coerceAtLeast(0)
        val peaksShort = TriggerRPeakDetector.detect(context).filter { it >= offset }
        val rr = peaksShort.zipWithNext { a, b -> (b - a) * 5.0 }
        val normal = rr.filter { it in 300.0..2000.0 }
        val finite = short.all { it.isFinite() }
        val span = if (finite) short.maxOrNull()!! - short.minOrNull()!! else Double.NaN
        val median = middle(normal)
        val consistent = normal.count { abs(it - median) <= median * 0.30 }
        val issue = when {
            sourceIssue != null -> sourceIssue
            // Baseline movement alone must not reject otherwise consistent beats.
            !finite || span !in 0.005..50.0 -> "ECG 非有限值、近乎平线或极大幅扰动"
            rr.size < 2 -> "近期窗口仅检出 ${rr.size} 个RR，至少需要2个"
            normal.size.toDouble() / rr.size < 0.60 -> "有效RR不足60%"
            // Estimate only from a majority cluster of actually observed intervals.
            // One missed/extra beat should not invalidate all remaining good beats.
            consistent < 2 || consistent.toDouble() / rr.size < 0.50 -> "可信RR不足：${consistent}/${rr.size}（至少2个且占50%，中位数±30%），暂停触发"
            else -> null
        }
        rmssdCounter++
        if (issue == null && buffer.size >= 200 * rmssdTiming.warmupSeconds && (cachedRmssd == null || rmssdCounter >= rmssdTiming.intervalSeconds)) {
            rmssdCounter = 0
            rmssdUpdatedAtMs = receivedAtMs
            val windowData = data.takeLast(200 * rmssdTiming.warmupSeconds).toDoubleArray()
            val peaks = TriggerRPeakDetector.detectLocally(windowData)
            val longRR = peaks.zipWithNext { a, b -> (b - a) * 5.0 }
            val badPrefix = IntArray(data.size + 1)
            invalidSource.toList().takeLast(windowData.size).forEachIndexed { i, bad -> badPrefix[i + 1] = badPrefix[i] + if (bad) 1 else 0 }
            // Compare each interval with neighbouring observed intervals, not
            // one minute-wide median that labels a gradual HR change as artifact.
            val valid = longRR.mapIndexed { index, interval ->
                val nearby = longRR.subList((index - 5).coerceAtLeast(0), (index + 6).coerceAtMost(longRR.size))
                    .filter { it in 300.0..2000.0 }.sorted()
                val middle = nearby.getOrNull(nearby.size / 2) ?: 0.0
                val cleanSource = badPrefix[peaks[index + 1] + 1] == badPrefix[peaks[index]]
                // RMSSD is more sensitive to isolated timing errors than median HR.
                cleanSource && nearby.size >= 3 && interval in 300.0..2000.0 && abs(interval - middle) <= middle * 0.20
            }
            val differences = longRR.zipWithNext().mapIndexedNotNull { i, pair ->
                if (valid[i] && valid[i + 1]) (pair.second - pair.first) else null
            }
            val first = valid.indexOfFirst { it }
            val last = valid.indexOfLast { it }
            val covered = first >= 0 && (peaks[last + 1] - peaks[first]) >= 200 * (rmssdTiming.warmupSeconds * 2 / 3)
            cachedRmssd = if (valid.isNotEmpty() && valid.count { it }.toDouble() / valid.size >= 0.70 &&
                covered && differences.size >= 20) sqrt(differences.map { it * it }.average()) else null
        }
        val trusted = normal.filter { abs(it - median) <= median * 0.30 }.sorted()
        val measuredMedian = middle(trusted).takeIf { trusted.isNotEmpty() }
        val rawHeartRate = measuredMedian?.let { 60000.0 / it }
        val latestPeak = peaksShort.lastOrNull()
        val latestBeat = latestPeak?.let { totalSamples - context.size + it }
        // Do not repeatedly present a window's old beats as current input.
        val beatFresh = latestPeak != null && (context.lastIndex - latestPeak) * 5.0 <=
            ((measuredMedian ?: 1000.0) * 1.6 + 500).coerceIn(1500.0, 3500.0)
        val tracked = heartRateEstimator.accept(if (issue == null && beatFresh) rawHeartRate else null, receivedAtMs, latestBeat)
        val outputIssue = issue ?: if (!beatFresh) "等待新的心搏" else if (tracked.heartRate == null) tracked.status else null
        val rmssdStatus = when {
            data.size < 200 * rmssdTiming.warmupSeconds -> "等待 ${rmssdTiming.warmupSeconds} 秒 ECG 窗口"
            issue != null -> "当前 ECG 质控未通过"
            cachedRmssd == null -> "${rmssdTiming.warmupSeconds}秒窗口内需70%合格RR、20对相邻RR，覆盖窗口的三分之二"
            else -> null
        }
        if(outputIssue!=null) publishedHr=null
        else if(publishedHr==null || receivedAtMs-hrUpdatedAtMs>=hrTiming.intervalSeconds*1000L) {
            publishedHr=tracked.heartRate;hrUpdatedAtMs=receivedAtMs
        }
        return TriggerEcgSample(sequence, receivedAtMs,
            publishedHr, if (issue == null) cachedRmssd else null, outputIssue, rmssdStatus,
            rawHeartRate, rr, tracked.status, latestBeat, rmssdUpdatedAtMs, heartRateUpdatedAtMs=hrUpdatedAtMs)
    }

    private fun middle(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted(); val index = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[index - 1] + sorted[index]) / 2 else sorted[index]
    }
}
