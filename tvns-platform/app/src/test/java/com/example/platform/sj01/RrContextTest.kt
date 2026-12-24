package com.example.platform.sj01

import com.example.platform.ecg.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class RrContextTest {
    @Test fun balancedBiphasicBeatsKeepOneConsistentAnchorInEitherOrientation() {
        // Invert the detector's two high-pass stages and low-pass stage to
        // exercise alternating lobe strength at the actual localization step.
        val hp = 1.0 / (1.0 + 2*PI*5/200)
        val lp = 1.0 - exp(-2*PI*20/200)
        var last = 0.0
        var lastHigh = 0.0
        var high = 0.0
        var sample = 0.0
        val data = DoubleArray(6000) { i ->
            val x = (i%140 - 50).toDouble()
            val sign = if (i/140%2 == 0) 1 else -1
            val y = (1+sign*0.03)*exp(-x*x/4) - (1-sign*0.03)*exp(-(x-5)*(x-5)/4)
            val high2 = (y-(1-lp)*last)/lp
            val previous = high
            high += high2/hp-lastHigh
            sample += high/hp-previous
            lastHigh = high2
            last = y
            sample
        }
        for (scale in listOf(1.0,-1.0)) {
            val peaks = TriggerRPeakDetector.detectLocally(DoubleArray(data.size) { data[it]*scale })
            assertEquals((190 until data.size step 140).toList(),peaks)
        }
    }
    @Test fun gradualRateChangeIsNotRejectedAgainstOneGlobalMinuteMedian() {
        var phase = 0.0
        val data = DoubleArray(75*200) { i ->
            val bpm = 60.0 + 60.0 * i / (75*200)
            phase = (phase + bpm / 60.0 / 200) % 1.0
            exp(-((phase - 0.3) / 0.02).pow(2))
        }
        val analyzer = TriggerEcgAnalyzer()
        val points = data.asList().chunked(200).mapIndexedNotNull { i, chunk -> analyzer.accept(chunk.toDoubleArray(), (i+1)*1000L) }
        assertTrue("Last features: ${points.takeLast(10)}; RR=${TriggerRPeakDetector.detectLocally(data.takeLast(12000).toDoubleArray()).zipWithNext { a,b -> (b-a)*5 }}",
            points.takeLast(10).count { it.rmssd != null } >= 8)
    }
    private fun signal(seconds: Int, bpm: Double, amplitude: Double = 1.0) = DoubleArray(seconds * 200) {
        val phase = (it / 200.0) % (60.0 / bpm)
        amplitude * exp(-((phase - 0.25) / 0.012).pow(2))
    }
    @Test fun fullFiveSecondWindowRetainsSlowObservedBeats() {
        val data = signal(30, 48.0)
        val analyzer = TriggerEcgAnalyzer()
        val points = data.asList().chunked(200).mapIndexedNotNull { i, chunk -> analyzer.accept(chunk.toDoubleArray(), (i+1)*1000L) }
        assertTrue(points.takeLast(15).all { it.heartRate != null && it.heartRate!! in 47.0..49.0 })
    }
    @Test fun localDetectionRetainsLowAmplitudeBeatsAfterAmplitudeChange() {
        val data = signal(30, 72.0, 0.05) + signal(30, 72.0, 2.0)
        val peaks = TriggerRPeakDetector.detectLocally(data)
        assertTrue("Low amplitude beats lost", peaks.count { it < 28*200 } >= 28)
        assertTrue(peaks.zipWithNext().count { (a,b) -> b-a in 160..174 } >= 60)
    }
    @Test fun regularCleanMinuteProducesRmssdWithoutSyntheticIntervals() {
        val analyzer = TriggerEcgAnalyzer()
        val points = signal(70, 75.0).asList().chunked(200).mapIndexedNotNull { i, chunk -> analyzer.accept(chunk.toDoubleArray(), (i+1)*1000L) }
        assertTrue(points.takeLast(5).all { it.rmssd != null && it.rmssd!! < 10.0 })
    }
}
