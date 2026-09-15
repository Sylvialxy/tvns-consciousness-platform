package com.example.platform.ecg

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class WristbandEcgPipelineTest {
    @Test
    fun strong50HzNoiseDoesNotHalveHeartRate() {
        val inputRate = 250
        val durationSeconds = 30
        val expectedHeartRate = 96.0
        val rrSamples = inputRate * 60.0 / expectedHeartRate
        val input = DoubleArray(inputRate * durationSeconds) { index ->
            val phase = ((index % rrSamples) + rrSamples) % rrSamples
            val distance = minOf(phase, rrSamples - phase)
            val qrs = 3.5 * exp(-(distance * distance) / (2.0 * 2.2 * 2.2))
            val mains = 1.5 * sin(2.0 * PI * 50.0 * index / inputRate)
            16.0 + qrs + mains
        }

        val notch = BiquadNotchFilter(sampleRateHz = inputRate)
        val resampled = StreamingEcgResampler(inputRateHz = inputRate, outputRateHz = 200)
            .process(notch.process(input))
        val heartRate = EcgProcessor.calculateHeartRate(resampled)

        assertTrue("expected about 96 bpm, actual=$heartRate", heartRate in 90..102)
    }
}
