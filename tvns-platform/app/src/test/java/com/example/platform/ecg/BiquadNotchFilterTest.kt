package com.example.platform.ecg

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class BiquadNotchFilterTest {
    @Test
    fun stronglyAttenuates50HzWhilePreserving10Hz() {
        val sampleRate = 250
        val filter = BiquadNotchFilter(sampleRateHz = sampleRate)
        val output = DoubleArray(sampleRate * 10) { i ->
            val t = i.toDouble() / sampleRate
            filter.process(sin(2.0 * PI * 10.0 * t) + sin(2.0 * PI * 50.0 * t))
        }
        val start = sampleRate * 2
        fun amplitudeAt(frequency: Double): Double {
            var sinProjection = 0.0
            var cosProjection = 0.0
            val count = output.size - start
            for (i in start until output.size) {
                val angle = 2.0 * PI * frequency * i / sampleRate
                sinProjection += output[i] * sin(angle)
                cosProjection += output[i] * cos(angle)
            }
            return 2.0 * sqrt(sinProjection * sinProjection + cosProjection * cosProjection) / count
        }
        assertTrue("10 Hz should be preserved", amplitudeAt(10.0) > 0.95)
        assertTrue("50 Hz should be attenuated", amplitudeAt(50.0) < 0.05)
    }

    @Test
    fun resetReproducesTheSameOutput() {
        val input = DoubleArray(500) { sin(2.0 * PI * 50.0 * it / 250.0) }
        val filter = BiquadNotchFilter(sampleRateHz = 250)
        val first = filter.process(input)
        filter.reset()
        assertTrue(first.contentEquals(filter.process(input)))
    }
}
