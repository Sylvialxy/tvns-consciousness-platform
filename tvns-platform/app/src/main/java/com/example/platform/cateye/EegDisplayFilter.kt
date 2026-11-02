package com.example.platform.cateye

import com.example.platform.ecg.BiquadNotchFilter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Stateful EEG display processing at the protocol's approximate 256 Hz rate.
 * Never use this output for CSV, EEG metrics, or clinical interpretation.
 */
class EegDisplayFilter {
    private val sampleRate = 256.0
    private val highPassAlpha = 1.0 / (1.0 + 2.0 * PI * 0.3 / sampleRate)
    private var previousInput: Double? = null
    private var previousHighPass = 0.0
    private val notch = BiquadNotchFilter(sampleRateHz = 256)
    private val lowPassA = LowPass(30.0, sampleRate, 0.5411961)
    private val lowPassB = LowPass(30.0, sampleRate, 1.3065630)

    fun process(sample: Short): Double {
        val input = sample.toDouble()
        val last = previousInput
        previousInput = input
        val highPassed = if (last == null) 0.0 else highPassAlpha * (previousHighPass + input - last)
        previousHighPass = highPassed
        return lowPassB.process(lowPassA.process(notch.process(highPassed)))
    }

    fun reset() {
        previousInput = null
        previousHighPass = 0.0
        notch.reset()
        lowPassA.reset()
        lowPassB.reset()
    }

    private class LowPass(cutoff: Double, rate: Double, q: Double) {
        private val omega = 2.0 * PI * cutoff / rate
        private val alpha = sin(omega) / (2.0 * q)
        private val divisor = 1.0 + alpha
        private val b0 = (1.0 - cos(omega)) / (2.0 * divisor)
        private val b1 = (1.0 - cos(omega)) / divisor
        private val b2 = b0
        private val a1 = -2.0 * cos(omega) / divisor
        private val a2 = (1.0 - alpha) / divisor
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Double): Double {
            val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = output
            return output
        }

        fun reset() {
            x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
        }
    }
}
