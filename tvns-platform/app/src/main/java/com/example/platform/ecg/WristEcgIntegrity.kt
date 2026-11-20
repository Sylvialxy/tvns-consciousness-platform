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

    fun reset() {
        previous = null; repeated = 0; contaminated = 0
        windowCount = 0; mainsContaminated = 0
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
                // Mixed ECG + mains can remain usable after the notch. Reject
                // only near-pure mains; ordinary interference is left to RR QC.
                if (energy.isFinite() && energy / rate >= 0.02 * 0.02 && mainsEnergy > energy * 0.95) {
                    mainsContaminated = rate * 5
                }
            }
        }
        return when {
            contaminated > 0 -> "原始采样非有限值或连续不变达 250ms，等待新的 5 秒合格窗口"
            mainsContaminated > 0 -> "原始 ECG 工频干扰占优，请检查电极、导联及周围电源；暂停指标与触发"
            else -> null
        }
    }
}
