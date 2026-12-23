package com.example.platform.ecg

import com.example.platform.logic.heartrate.FeedbackMetric

/** UI only. Never publish this analyzer's samples into the feedback flow. */
internal class FilteredPreview {
    // Worker-local observation only. The device session never reads this frame.
    var comparison: com.example.platform.logic.heartrate.TriggerEcgSample? = null
        private set
    val spectralSeconds get() = spectrum.size / 200
    private val analyzer = TriggerEcgAnalyzer(independentRmssd=true)
    private val residual = WristEcgIntegrity()
    private val recent = java.util.ArrayDeque<Double>()
    private val spectrum = java.util.ArrayDeque<Double>()
    private val estimates = mutableMapOf<FeedbackMetric,Pair<Long,Double>>()
    private var lastMains = -1L
    private fun clearSpectrum() { spectrum.clear(); estimates.clear(); lastMains = -1L }
    private val frames = kotlinx.coroutines.flow.MutableStateFlow(-1L to emptyMap<FeedbackMetric, Double>())

    @Synchronized fun reset() {
        analyzer.reset()
        comparison = null
        recent.clear()
        clearSpectrum()
        residual.reset()
        frames.value = -1L to emptyMap()
    }

    @Synchronized fun accept(notched250: DoubleArray, filtered200: DoubleArray,
                             at: Long, mainsOnly: Boolean, issue: String?, compare: Boolean = false) {
        comparison = null
        // A clean one-second block after the notch can be evaluated for preview.
        // Still reject dominant residual mains, frozen input and non-finite samples.
        val residualIssue = residual.accept(notched250).takeUnless { residual.mainsRecoveryOnly }
        val hardFault = issue != null && !mainsOnly
        if (hardFault || residualIssue != null) {
            frames.value = -1L to emptyMap()
            recent.clear()
            clearSpectrum()
        } else for (v in filtered200) {
            recent.addLast(v)
            if (recent.size > 1000) recent.removeFirst()
            spectrum.addLast(v)
            if (spectrum.size > 200 * maxOf(FeedbackMetric.NUHF.warmupSeconds,FeedbackMetric.LF_HF.warmupSeconds))
                spectrum.removeFirst()
        }
        val frame = analyzer.accept(filtered200, at, if (hardFault) issue else residualIssue) ?: return
        if (compare) comparison = frame
        if (hardFault || residualIssue != null) {
            frames.value = at to emptyMap()
            return
        }
        val fresh = mutableMapOf<FeedbackMetric, Double>()
        if (frame.qualityIssue != null || frame.heartRate == null) {
            // Display only: a change in rate may still be pending temporal confirmation.
            val data = recent.toDoubleArray()
            val peaks = TriggerRPeakDetector.detect(data).takeLast(4)
            if (mainsOnly && peaks.size == 4 && data.lastIndex-peaks.last() <= 250 &&
                data.maxOrNull()!! - data.minOrNull()!! in 0.005..50.0) {
                val rr = peaks.zipWithNext { a,b -> (b-a)*5.0 }.sorted()
                if (rr.all { it in 300.0..2000.0 && kotlin.math.abs(it-rr[1]) <= rr[1]*0.20 })
                    fresh[FeedbackMetric.HEART_RATE] = 60000.0/rr[1]
            }
            if (!compare) {
                frames.value = at to fresh
                return
            }
        }
        if (mainsOnly) for (metric in listOf(FeedbackMetric.HEART_RATE, FeedbackMetric.RMSSD)) {
            if (metric.displayIssue(frame) == null && at - metric.updatedAt(frame) in 0 until metric.intervalSeconds * 1000L)
                metric.value(frame)?.let { fresh[metric] = it }
        }
        // Separate reference windows never populate the repository's control metrics.
        if (mainsOnly) lastMains = at
        if (compare || lastMains >= 0) {
            val results = mutableMapOf<Int,Pair<Double,Double>>()
            for (metric in listOf(FeedbackMetric.NUHF,FeedbackMetric.LF_HF)) {
                val n = 200*metric.warmupSeconds
                if (!compare && at-lastMains > metric.warmupSeconds*1000L) continue
                if (spectrum.size < n) continue
                val old = estimates[metric]
                if (old == null || at-old.first >= metric.intervalSeconds*1000L) {
                    val (lf,hf) = results.getOrPut(n) {
                        val iter = spectrum.descendingIterator()
                        val data = DoubleArray(n)
                        for (i in data.indices.reversed()) data[i] = iter.next()
                        val powers = EcgProcessor.calculateHrvFrequencyMetrics(data)
                        powers.lf to powers.hf
                    }
                    val value = if(metric==FeedbackMetric.NUHF) 100*hf/(lf+hf) else lf/hf
                    estimates[metric] = at to if(lf>=0 && hf>0 && value.isFinite()) value else Double.NaN
                }
                estimates[metric]?.second?.takeIf { it.isFinite() }?.let { fresh[metric]=it }
            }
        }
        if (compare) {
            val nu = FeedbackMetric.NUHF
            val ratio = FeedbackMetric.LF_HF
            comparison = frame.copy(nuHf=fresh[nu],lfHf=fresh[ratio],
                frequencyUpdatedAtMs=estimates[nu]?.first ?: 0L,lfHfUpdatedAtMs=estimates[ratio]?.first ?: 0L)
            for (metric in listOf(nu,ratio)) {
                if (lastMains<0 || at-lastMains>metric.warmupSeconds*1000L) fresh.remove(metric)
            }
        }
        frames.value = at to fresh
    }

    fun value(metric: FeedbackMetric, receivedAt: Long): Double? =
        frames.value.let { if (receivedAt == it.first) it.second[metric] else null }

    fun pending(at: Long) = frames.value.first < at
}
