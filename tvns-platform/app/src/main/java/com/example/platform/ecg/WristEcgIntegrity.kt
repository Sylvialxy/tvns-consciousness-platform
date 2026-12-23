package com.example.platform.ecg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Check native samples before filtering can hide a frozen ADC run. */
internal class WristEcgIntegrity(private val rate: Int = 250) {
    private var previous: Double? = null
    private var repeated = 0
    private var contaminated = 0
    private val window = DoubleArray(rate)
    private var windowCount = 0
    private var mainsContaminated = 0
    private var mainsHits = 0
    private var mainsPercent = 0
    var lastPowerFraction = Double.NaN
        private set
    val mainsOnly: Boolean get() = contaminated == 0 && mainsContaminated > 0
    // Allows provisional spectrum buffering only. Control still observes the full hold.
    val mainsRecoveryOnly: Boolean get() = mainsOnly && mainsContaminated <= rate * 4

    fun reset() {
        previous = null; repeated = 0; contaminated = 0
        windowCount = 0; mainsContaminated = 0
        mainsHits = 0; mainsPercent = 0; lastPowerFraction = Double.NaN
    }

    fun accept(samples: DoubleArray): String? {
        for (value in samples) {
            contaminated = (contaminated - 1).coerceAtLeast(0)
            mainsContaminated = (mainsContaminated - 1).coerceAtLeast(0)
            repeated = if (value == previous) repeated + 1 else 1
            previous = value
            if (!value.isFinite() || repeated >= (rate + 3) / 4) contaminated = rate * 5
            window[windowCount++] = value
            if (windowCount == rate) {
                windowCount = 0
                // A dominant 50 Hz component in native samples must not become
                // apparently valid heartbeats after downstream filtering.
                val mean = window.average()
                var energy = 0.0
                var real = 0.0
                var imaginary = 0.0
                window.forEachIndexed { i, sample ->
                    val centered = sample - mean
                    energy += centered * centered
                    val angle = 2.0 * PI * 50.0 * i / rate
                    real += centered * cos(angle)
                    imaginary += centered * sin(angle)
                }
                val mainsEnergy = 2.0 * (real * real + imaginary * imaginary) / rate
                lastPowerFraction = if (energy > 0) mainsEnergy / energy else Double.NaN
                // Mixed ECG + mains can remain usable after the notch. Reject
                // only near-pure mains; ordinary interference is left to RR QC.
                if (energy.isFinite() && energy / rate >= 0.02 * 0.02 && mainsEnergy > energy * 0.95) {
                    mainsHits++
                    mainsPercent = (100 * mainsEnergy / energy).toInt().coerceIn(0, 100)
                    mainsContaminated = rate * 5
                } else if (mainsContaminated == 0) {
                    mainsHits = 0
                }
            }
        }
        return when {
            contaminated > 0 -> "原始采样非有限值或连续不变达 250ms，等待新的 5 秒合格窗口"
            mainsContaminated > rate * 4 -> "原始工频占比 ${mainsPercent}% · 本轮检出 ${mainsHits} 次，触发暂停"
            mainsContaminated > 0 -> "工频已回落 · 触发复核还需 ${(mainsContaminated + rate - 1) / rate} 秒，本轮检出 ${mainsHits} 次"
            else -> null
        }
    }
}
