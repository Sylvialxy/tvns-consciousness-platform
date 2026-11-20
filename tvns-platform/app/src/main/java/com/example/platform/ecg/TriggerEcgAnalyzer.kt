package com.example.platform.ecg

import com.example.platform.logic.heartrate.TriggerEcgSample
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sqrt

/** Receives the existing 200 Hz filtered/resampled wrist ECG stream in packet order. */
class TriggerEcgAnalyzer {
    private val buffer = ArrayDeque<Double>()
    private var sampleCount = 0
    private var sequence = 0L
    private var cachedRmssd: Double? = null
    private var rmssdCounter = 0
    private var sourceInvalidUntil = 0L

    @Synchronized fun reset() {
        buffer.clear(); sampleCount = 0; cachedRmssd = null; rmssdCounter = 0; sourceInvalidUntil = 0
        // Sequence remains monotonic across collection gaps and resets.
    }
    @Synchronized fun accept(samples: DoubleArray, receivedAtMs: Long, sourceIssue: String? = null): TriggerEcgSample? {
        if (sourceIssue != null) { sourceInvalidUntil = receivedAtMs + 60000; cachedRmssd = null }
        samples.forEach { buffer.addLast(it) }
        while (buffer.size > 200 * 60) buffer.removeFirst()
        sampleCount += samples.size
        if (sampleCount < 200) return null
        sampleCount %= 200
        sequence++
        if (buffer.size < 200 * 5) return TriggerEcgSample(sequence, receivedAtMs, null, null,
            "等待 5 秒连续 ECG", "等待 60 秒 ECG 窗口")
        val data = buffer.toDoubleArray()
        val short = data.takeLast(200 * 5).toDoubleArray()
        // Give the detector its one-second filter settling context outside the
        // measurement window instead of discarding 20% of every five-second window.
        val context = data.takeLast(200 * 6).toDoubleArray()
        val offset = (context.size - short.size).coerceAtLeast(0)
        val rr = TriggerRPeakDetector.detect(context).filter { it >= offset }
            .zipWithNext { a, b -> (b - a) * 5.0 }
        val normal = rr.filter { it in 300.0..2000.0 }
        val finite = short.all { it.isFinite() }
        val span = if (finite) short.maxOrNull()!! - short.minOrNull()!! else Double.NaN
        val median = normal.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        val consistent = normal.count { abs(it - median) <= median * 0.20 }
        val issue = when {
            sourceIssue != null -> sourceIssue
            !finite || span !in 0.01..10.0 -> "ECG 幅值无效、过小或存在大幅扰动"
            rr.size < 3 -> "5秒窗口仅检出 ${rr.size} 个RR，至少需要3个"
            normal.size.toDouble() / rr.size < 0.90 -> "RR 间期异常过多"
            // Estimate only from a majority cluster of actually observed intervals.
            // One missed/extra beat should not invalidate all remaining good beats.
            consistent < 3 || consistent.toDouble() / rr.size < 0.60 -> "可信RR不足：${consistent}/${rr.size}（需至少3个且占60%，偏离中位数不超过20%），暂停触发"
            else -> null
        }
        if (issue != null) cachedRmssd = null
        rmssdCounter++
        if (issue == null && receivedAtMs >= sourceInvalidUntil && buffer.size >= 200 * 60 && (cachedRmssd == null || rmssdCounter >= 5)) {
            rmssdCounter = 0
            val longRR = TriggerRPeakDetector.detectLocally(data).zipWithNext { a, b -> (b - a) * 5.0 }
            // Compare each interval with neighbouring observed intervals, not
            // one minute-wide median that labels a gradual HR change as artifact.
            val valid = longRR.mapIndexed { index, interval ->
                val nearby = longRR.subList((index - 5).coerceAtLeast(0), (index + 6).coerceAtMost(longRR.size))
                    .filter { it in 300.0..2000.0 }.sorted()
                val middle = nearby.getOrNull(nearby.size / 2) ?: 0.0
                nearby.size >= 3 && interval in 300.0..2000.0 && abs(interval - middle) <= middle * 0.20
            }
            val differences = longRR.zipWithNext().mapIndexedNotNull { i, pair ->
                if (valid[i] && valid[i + 1]) (pair.second - pair.first) else null
            }
            cachedRmssd = if (valid.isNotEmpty() && valid.count { it }.toDouble() / valid.size >= 0.90 &&
                differences.isNotEmpty()) sqrt(differences.map { it * it }.average()) else null
        }
        val trusted = normal.filter { abs(it - median) <= median * 0.20 }.sorted()
        val measuredMedian = trusted.getOrNull(trusted.size / 2)
        val rmssdStatus = when {
            data.size < 200 * 60 -> "等待 60 秒 ECG 窗口"
            issue != null -> "当前 ECG 质控未通过"
            receivedAtMs < sourceInvalidUntil -> "60 秒窗口内存在原始采样停滞或无效值"
            cachedRmssd == null -> "60 秒窗口内合格 RR 不足"
            else -> null
        }
        return TriggerEcgSample(sequence, receivedAtMs,
            if (issue == null && measuredMedian != null) 60000.0 / measuredMedian else null, cachedRmssd, issue, rmssdStatus)
    }
}
