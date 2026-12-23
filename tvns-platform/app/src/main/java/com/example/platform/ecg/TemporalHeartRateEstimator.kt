package com.example.platform.ecg

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.round

/** Causal HR tracking. Missing/rejected input never becomes a fresh held HR. */
internal class TemporalHeartRateEstimator {
    data class Result(val heartRate: Double?, val status: String?)
    private var value: Double? = null
    private var reference: Double? = null
    private var lastCall: Long? = null
    private var lastCandidateAt: Long? = null
    private var lastOutputAt: Long? = null
    private var lastBeat: Long? = null
    private val recent = ArrayDeque<Pair<Long, Double>>()
    private val pending = mutableListOf<Double>()

    fun reset() {
        value = null; reference = null; lastCall = null; lastCandidateAt = null; lastOutputAt = null; lastBeat = null
        recent.clear(); pending.clear()
    }

    // Seed just one observation of an empty tracker. Never publish it or
    // replace a running reference. accept() still requires a distinct new beat.
    fun primeRecovery(rate: Double?, at: Long, beat: Long?) {
        if (value!=null || pending.isNotEmpty() || lastCall!=at || beat==null ||
            rate==null || rate !in 30.0..200.0 || lastBeat!=null) return
        pending.add(rate)
        lastBeat=beat
        lastCandidateAt=at
    }

    fun accept(candidate: Double?, at: Long, beatSample: Long?): Result {
        if (lastCall?.let { at <= it } == true) return Result(null, "等待新的心率结果")
        if (lastCandidateAt?.let { at - it > 5000 } == true) reset()
        lastCall = at
        if (candidate == null || !candidate.isFinite() || candidate !in 30.0..200.0 || beatSample == null) {
            pending.clear()
            return Result(null, "信号波动 · 正在更新心率")
        }
        lastCandidateAt = at
        // Overlapping windows often contain the same last beat. They cannot
        // independently confirm a large jump merely by repeating that beat.
        val freshBeat = lastBeat?.let { beatSample - it >= 56 } ?: true
        lastBeat = maxOf(lastBeat ?: beatSample, beatSample)
        val previous = value
        val anchor = reference ?: previous
        val jump = anchor == null || abs(candidate - anchor) > max(18.0, anchor * 0.25)
        var target = candidate
        if (jump) {
            if (pending.isNotEmpty() && abs(candidate - median(pending)) > max(8.0, median(pending) * 0.12)) pending.clear()
            if (freshBeat) pending += candidate
            val required = if (previous == null) 2 else 3
            if (pending.size < required) return Result(null,
                if (previous == null) "正在建立心率估计 ${pending.size}/$required" else "正在确认心率变化 ${pending.size}/$required")
            target = median(pending)
            recent.clear(); pending.clear()
        } else pending.clear()
        while (recent.isNotEmpty() && at - recent.first().first > 4000) recent.removeFirst()
        recent.addLast(at to target)
        while (recent.size > 3) recent.removeFirst()
        val middle = median(recent.map { it.second })
        val dt = lastOutputAt?.let { (at - it).coerceIn(1, 1500) / 1000.0 } ?: 1.0
        val result = if (previous == null) middle else previous + (1.0 - exp(-dt / 2.0)) * (middle - previous)
        reference = middle
        value = result; lastOutputAt = at
        // The plotted value, numeric label and threshold comparison share the
        // same 0.1 bpm resolution, including at a displayed threshold boundary.
        return Result(round(result * 10.0) / 10.0, if (jump && previous != null) "心率变化已确认" else "心率连续估计")
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted(); val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }
}
