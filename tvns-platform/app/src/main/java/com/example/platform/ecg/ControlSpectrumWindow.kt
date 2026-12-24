package com.example.platform.ecg

import com.example.platform.logic.heartrate.FeedbackMetric
import java.util.ArrayDeque

/** Control worker only. Never publish while the source gate is closed. */
internal class ControlSpectrumWindow {
    data class Batch(val targets: List<FeedbackMetric>, val samples: DoubleArray)
    private val metrics = listOf(FeedbackMetric.NUHF, FeedbackMetric.LF_HF)
    private val buffer = ArrayDeque<Double>()
    private val counters = mutableMapOf<FeedbackMetric,Int>()

    private var staged = 0
    private val retry = mutableSetOf<FeedbackMetric>()

    // A failed estimate has no new vote. Recheck at the next full second;
    // a successful result restores the configured publication interval.
    fun completed(metric: FeedbackMetric, valid: Boolean) {
        if (valid) retry.remove(metric) else retry.add(metric)
    }

    // On release, wait for the first analyzer frame. Keep all post-release
    // samples and only the verified suffix of the preceding hold.
    fun acceptControl(samples: DoubleArray, issue: String?, recoveryOnly: Boolean,
                      analyzerFrame: Boolean, verifiedTailSamples: Int, artifact: Boolean = false): List<Batch> {
        // An amplitude fault invalidates the overlapping spectral history, not future packets.
        if (artifact) {
            reset()
            return emptyList()
        }
        if (issue != null || samples.any { !it.isFinite() }) {
            val result = accept(samples, issue, recoveryOnly)
            staged = buffer.size
            return result
        }
        if (staged > 0 && analyzerFrame) {
            val released = buffer.size - staged + samples.size
            val keep = (verifiedTailSamples - released).coerceIn(0, staged)
            repeat(staged - keep) { buffer.removeFirst() }
            staged = 0
        }
        return accept(samples, issue, recoveryOnly)
    }

    fun reset() {
        staged = 0
        buffer.clear()
        counters.clear()
        retry.clear()
    }

    fun accept(samples: DoubleArray, issue: String?, recoveryOnly: Boolean): List<Batch> {
        // Every fresh hit or hard fault erases the provisional history. Start
        // accumulating only after the first complete clean native second.
        if ((issue != null && !recoveryOnly) || samples.any { !it.isFinite() }) {
            reset()
            return emptyList()
        }
        samples.forEach { buffer.addLast(it) }
        while (buffer.size > 200 * 300) buffer.removeFirst()
        if (issue != null || staged > 0) return emptyList()
        val due = metrics.filter { metric ->
            val count = (counters[metric] ?: 0) + samples.size
            val interval = if (metric in retry) 1 else metric.intervalSeconds
            val ready = buffer.size >= 200 * metric.warmupSeconds && count >= 200 * interval
            if (ready) retry.remove(metric)
            counters[metric] = if (ready) 0 else count
            ready
        }
        return due.groupBy { it.warmupSeconds }.map { (seconds, targets) ->
            val snapshot = DoubleArray(200 * seconds)
            val iterator = buffer.descendingIterator()
            for (i in snapshot.indices.reversed()) snapshot[i] = iterator.next()
            Batch(targets, snapshot)
        }
    }
}
