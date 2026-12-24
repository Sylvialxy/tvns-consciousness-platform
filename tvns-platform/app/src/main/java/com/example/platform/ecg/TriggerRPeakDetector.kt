package com.example.platform.ecg

import kotlin.math.*

/** QRS detection for feedback. Does not insert beats or divide measured RR intervals. */
internal object TriggerRPeakDetector {
    private const val RATE = 200
    /** Local thresholds prevent a noisy portion from setting the threshold for a whole minute. */
    fun detectLocally(data: DoubleArray): List<Int> {
        val peaks = mutableListOf<Int>()
        val block = RATE * 10
        for (start in data.indices step block) {
            val contextStart = (start - RATE).coerceAtLeast(0)
            val end = (start + block).coerceAtMost(data.size)
            detect(data.copyOfRange(contextStart, (end + RATE).coerceAtMost(data.size))).map { it + contextStart }
                .filter { it >= start && it < end }.forEach { peak ->
                    if (peaks.isEmpty() || peak - peaks.last() >= RATE * 0.28) peaks += peak
                }
        }
        return peaks
    }
    fun detect(data: DoubleArray): List<Int> {
        if (data.size < RATE * 2 || data.any { !it.isFinite() }) return emptyList()
        val mean = data.average()
        val high = DoubleArray(data.size)
        val highSecond = DoubleArray(data.size)
        val filtered = DoubleArray(data.size)
        val hp = 1.0 / (1.0 + 2.0 * PI * 5.0 / RATE)
        val lp = 1.0 - exp(-2.0 * PI * 20.0 / RATE)
        high[0] = 0.0
        for (i in 1 until data.size) {
            high[i] = hp * (high[i - 1] + (data[i] - mean) - (data[i - 1] - mean))
            // Strong slow drift can exceed the QRS amplitude even though the
            // beats are usable. A second high-pass stage suppresses that drift
            // before the energy threshold; it does not alter exported ECG.
            highSecond[i] = hp * (highSecond[i - 1] + high[i] - high[i - 1])
            filtered[i] = lp * highSecond[i] + (1 - lp) * filtered[i - 1]
        }
        val energy = DoubleArray(data.size)
        val integration = 16 // 80 ms, retains narrow QRS rather than a single noisy derivative.
        var sum = 0.0
        for (i in data.indices) {
            sum += filtered[i] * filtered[i]
            if (i >= integration) sum -= filtered[i - integration] * filtered[i - integration]
            energy[i] = max(0.0, sum / integration)
        }
        val stable = energy.drop(RATE).sorted()
        if (stable.isEmpty() || stable.last() < 1e-12) return emptyList()
        val median = stable[stable.size / 2]
        val mad = stable.map { abs(it - median) }.sorted()[stable.size / 2]
        // A local motion spike must not set the threshold for all other heartbeats.
        val threshold = max(median + 6 * mad, stable[(stable.size * 0.95).toInt()] * 0.20)
        val candidates = mutableListOf<Int>()
        for (i in RATE until energy.size - 1) {
            if (energy[i] > threshold && energy[i] > energy[i - 1] && energy[i] >= energy[i + 1]) {
                candidates += i
            }
        }
        val localized = candidates.map { candidate ->
            val start = max(RATE / 2, candidate - 24)
            val end = min(data.lastIndex, candidate + 4)
            (start..end).maxByOrNull { abs(filtered[it]) }!!
        }.distinct()
        val strongest = localized.sortedByDescending { abs(filtered[it]) }
        val accepted = mutableListOf<Int>()
        for (peak in strongest) {
            // Retain the strongest candidate, not the first candidate in the refractory period.
            if (accepted.any { abs(it - peak) < RATE * 0.28 }) continue
            val half = abs(filtered[peak]) * 0.5
            var left = peak
            var right = peak
            while (left > 0 && abs(filtered[left - 1]) >= half) left--
            while (right < filtered.lastIndex && abs(filtered[right + 1]) >= half) right++
            if (right - left !in 1..24) continue
            accepted += peak
        }
        biphasicAnchors(filtered, accepted)?.let { return it }
        // Use the prevailing QRS polarity. Isolated opposite-polarity motion edges
        // must not become extra beats; an inverted lead still works symmetrically.
        val positive = accepted.count { filtered[it] >= 0 }
        val negative = accepted.size - positive
        val dominant = max(positive, negative)
        val coherent = if (dominant >= 3 && dominant.toDouble() / accepted.size >= 0.60)
            accepted.filter { (filtered[it] >= 0) == (positive >= negative) }
        else if (dominant >= 2) {
            // In an even split, opposite-polarity secondary waves must not
            // double the rate. Prefer the polarity with stronger typical QRS.
            fun strength(positivePolarity: Boolean): Double {
                val amplitudes = accepted.filter { (filtered[it] >= 0) == positivePolarity }
                    .map { abs(filtered[it]) }.sorted()
                return amplitudes.getOrNull(amplitudes.size / 2) ?: 0.0
            }
            val positivePolarity = strength(true) >= strength(false)
            accepted.filter { (filtered[it] >= 0) == positivePolarity }
        }
        else accepted
        return coherent.sorted()
    }

    // A narrow biphasic complex can alternate its strongest lobe from beat to
    // beat. Use the first extremum only when the whole block agrees on shape.
    private fun biphasicAnchors(signal: DoubleArray, candidates: List<Int>): List<Int>? {
        if (candidates.size < 5) return null
        val anchors = mutableListOf<Int>()
        var direction = 0
        var separation = 0
        for (peak in candidates.sorted()) {
            if (peak < 10 || peak + 10 > signal.lastIndex) return null
            val range = peak-10..peak+10
            val pos = range.maxByOrNull { signal[it] }!!
            val neg = range.minByOrNull { signal[it] }!!
            val gap = abs(pos-neg)
            if (gap !in 3..8 || peak != pos && peak != neg) return null
            if (min(signal[pos], -signal[neg]) < 0.8 * max(signal[pos], -signal[neg])) return null
            val order = if (pos < neg) 1 else -1
            if (direction == 0) {
                direction = order
                separation = gap
            }
            if (direction != order || abs(gap-separation) > 1) return null
            anchors += min(pos, neg)
        }
        val intervals = anchors.zipWithNext { a,b -> b-a }.sorted()
        val typical = intervals[intervals.size/2]
        if (intervals.any { it !in 60..400 || abs(it-typical) > typical*0.20 }) return null
        return anchors
    }
}
