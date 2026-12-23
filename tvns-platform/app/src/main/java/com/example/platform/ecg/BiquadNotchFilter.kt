package com.example.platform.ecg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Stateful second-order IIR notch filter for streaming ECG packets. */
class BiquadNotchFilter(
    sampleRateHz: Int,
    notchFrequencyHz: Double = 50.0,
    qualityFactor: Double = 30.0
) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double

    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    init {
        require(sampleRateHz > 0) { "采样率必须大于 0" }
        require(notchFrequencyHz > 0.0 && notchFrequencyHz < sampleRateHz / 2.0)
        require(qualityFactor > 0.0)
        val w0 = 2.0 * PI * notchFrequencyHz / sampleRateHz
        val alpha = sin(w0) / (2.0 * qualityFactor)
        val a0 = 1.0 + alpha
        b0 = 1.0 / a0
        b1 = -2.0 * cos(w0) / a0
        b2 = 1.0 / a0
        a1 = -2.0 * cos(w0) / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(sample: Double): Double {
        val output = b0 * sample + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = sample
        y2 = y1
        y1 = output
        return output
    }

    fun process(input: DoubleArray): DoubleArray = DoubleArray(input.size) { process(input[it]) }

    fun reset() {
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }
}

/** Independent causal stages for the 250 Hz wrist analysis stream. */
internal class WristControlNotch {
    private val first = BiquadNotchFilter(250, 50.0, 10.0)
    private val second = BiquadNotchFilter(250, 50.0, 10.0)

    fun process(input: DoubleArray) = DoubleArray(input.size) { i ->
        val sample = input[i]
        if (!sample.isFinite()) {
            reset()
            sample
        } else second.process(first.process(sample))
    }

    fun reset() {
        first.reset()
        second.reset()
    }
}
