package com.example.platform.sj01

import com.example.platform.ecg.TriggerEcgAnalyzer
import com.example.platform.ecg.BiquadNotchFilter
import com.example.platform.ecg.StreamingEcgResampler
import com.example.platform.logic.heartrate.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.PI

class TriggerEcgPipelineTest {
    @Test fun consistentBeatsRemainUsableDespiteLargeSlowBaselineMovement() {
        val analyzer = TriggerEcgAnalyzer()
        val values = signal(25,72.0).mapIndexed { i, v -> v + 12.0 * sin(2 * PI * 0.25 * i / 200) }
        val results = values.chunked(200).mapIndexedNotNull { i, chunk ->
            analyzer.accept(chunk.toDoubleArray(),(i+1)*1000L)
        }
        assertTrue(results.takeLast(10).count { it.heartRate != null && it.heartRate!! in 68.0..76.0 } >= 8)
    }

    @Test fun twoMeasuredIntervalsCanSupportSlowHeartRateWithoutInventedBeats() {
        val analyzer = TriggerEcgAnalyzer()
        val results = signal(25,36.0).asList().chunked(200).mapIndexedNotNull { i, chunk ->
            analyzer.accept(chunk.toDoubleArray(),(i+1)*1000L)
        }
        assertTrue(results.takeLast(10).count { it.heartRate != null && it.heartRate!! in 34.0..38.0 } >= 7)
    }
    @Test fun localSourceIssueDoesNotSuppressRmssdForAnEntireMinute() {
        val analyzer = TriggerEcgAnalyzer()
        val results = signal(85, 72.0).asList().chunked(200).mapIndexedNotNull { i, chunk ->
            analyzer.accept(chunk.toDoubleArray(), (i + 1) * 1000L,
                if(i in 64..65) "原始采样异常" else null)
        }
        assertTrue(results.filter { it.receivedAtMs in 60000L..64000L }.any { it.rmssd != null })
        assertTrue(results.filter { it.receivedAtMs in 65000L..66000L }.all { it.heartRate == null && it.rmssd == null })
        assertTrue("Short local issue must not impose a whole-minute blackout",results.takeLast(10).all { it.rmssd != null })
    }

    @Test fun prolongedSourceFailureCannotPassRelaxedRmssdCoverage() {
        val analyzer = TriggerEcgAnalyzer()
        val results = signal(90,72.0).asList().chunked(200).mapIndexedNotNull { i, chunk ->
            analyzer.accept(chunk.toDoubleArray(), (i+1)*1000L, if(i in 45..74) "输入异常" else null)
        }
        assertTrue(results.takeLast(10).all { it.heartRate != null && it.rmssd == null })
    }
    @Test fun invertedLeadStillMeasuresObservedHeartRate() {
        val analyzer = TriggerEcgAnalyzer()
        val results = signal(20, 72.0).map { -it }.chunked(200).mapIndexedNotNull { i, values ->
            analyzer.accept(values.toDoubleArray(), (i + 1) * 1000L)
        }
        val valid = results.filter { it.heartRate != null }
        assertTrue(valid.size >= 10)
        assertTrue(valid.takeLast(5).all { it.heartRate!! in 69.0..75.0 })
    }
    @Test fun powerLineNoiseWithoutHeartbeatsCannotCreateHeartRate() {
        val analyzer = TriggerEcgAnalyzer()
        val notch = BiquadNotchFilter(sampleRateHz = 250)
        val resampler = StreamingEcgResampler(250, 200)
        val raw = DoubleArray(250 * 20) { 75.0 + 1.5 * sin(2 * PI * 50 * it / 250) }
        val result = raw.asList().chunked(64).mapIndexedNotNull { i, values ->
            analyzer.accept(resampler.process(notch.process(values.toDoubleArray())), (i + 1) * 256L)
        }
        assertTrue(result.takeLast(10).all { it.heartRate == null })
    }
    @Test fun changingMainsNoiseAndBriefSampleHoldsDoNotDoubleHeartRate() {
        val analyzer = TriggerEcgAnalyzer()
        val notch = BiquadNotchFilter(sampleRateHz = 250)
        val resampler = StreamingEcgResampler(250, 200)
        var previous = 75.0
        val raw = DoubleArray(250 * 85) { i ->
            val t = i / 250.0
            val phase = t % (60.0 / 72.0)
            val value = 75 + 0.8 * exp(-((phase - 0.25) / 0.012).let { it * it }) +
                0.4 * sin(2 * PI * 0.2 * t) +
                if (t < 65) (1.0 + 0.4 * sin(2 * PI * 0.1 * t)) * sin(2 * PI * 50 * t) else 0.0
            if (i >= 65 * 250 || i % 1000 !in 500..539) previous = value
            previous
        }
        val results = raw.asList().chunked(64).mapIndexedNotNull { i, chunk ->
            analyzer.accept(resampler.process(notch.process(chunk.toDoubleArray())), (i + 1) * 256L)
        }
        val values = results.filter { it.heartRate != null }
        // Artifact-contaminated windows may be rejected. Accepted rates must stay
        // correct, and the analyzer must recover when the interference ends.
        assertTrue(values.isNotEmpty())
        assertTrue("Noise created incorrect rates: ${values.map { it.heartRate }}",
            values.count { it.heartRate!! in 68.0..76.0 }.toDouble() / values.size >= 0.90)
        assertTrue(results.takeLast(10).count { it.heartRate != null && it.heartRate!! in 68.0..76.0 } >= 8)
    }
    private fun signal(seconds: Int, bpm: Double, start: Int = 0): DoubleArray =
        DoubleArray(seconds * 200) { index ->
            val t = (index + start) / 200.0
            val phase = t % (60.0 / bpm)
            val peakTime = 0.25
            0.8 * exp(-((phase - peakTime) / 0.012).let { it * it }) +
                0.02 * sin(2 * PI * 0.2 * t)
        }

    @Test fun fiveSecondWindowPreservesSlowHeartRateWithoutDoublingFallback() {
        val analyzer = TriggerEcgAnalyzer()
        val data = signal(20, 48.0)
        val results = data.asList().chunked(200).mapIndexedNotNull { i, values ->
            analyzer.accept(values.toDoubleArray(), (i + 1) * 1000L)
        }.filter { it.heartRate != null }
        assertTrue(results.isNotEmpty())
        assertTrue(results.takeLast(5).all { it.heartRate!! in 45.0..51.0 })
    }
    @Test fun gapAndFlatlineRequireFreshWindowAndNeverProduceHeartRate() {
        val analyzer = TriggerEcgAnalyzer()
        signal(10, 72.0).asList().chunked(200).forEachIndexed { i, values ->
            analyzer.accept(values.toDoubleArray(), (i + 1) * 1000L)
        }
        analyzer.reset()
        val first = analyzer.accept(signal(1, 72.0), 11000)!!
        assertNull(first.heartRate)
        repeat(7) {
            val flat = analyzer.accept(DoubleArray(200), 12000 + it * 1000L)!!
            if (it >= 4) assertNull(flat.heartRate)
        }
    }
    @Test fun ecgReplayDrivesOneConfirmedStimulusAndStop() = runBlocking {
        var now = 0L
        var starts = 0
        var stops = 0
        val analyzer = TriggerEcgAnalyzer()
        val endpoint = object : HeartRateLoopEndpoint {
            override suspend fun startConfirmed() { starts++ }
            override fun cancelPendingStart() {}
            override suspend fun stopConfirmed() { stops++ }
            override fun release() {}
        }
        val session = HeartRateLoopSession(
            HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30, cooldownSeconds = 5)),
            endpoint, this, { now }, { _, _, _ -> }, {})
        session.start()
        val data = signal(40, 70.0) + signal(15, 90.0)
        data.asList().chunked(200).forEachIndexed { i, values ->
            now = (i + 1) * 1000L
            analyzer.accept(values.toDoubleArray(), now)?.let { session.sample(it) }
            session.tick()
        }
        assertEquals("phase=${session.engine.phase}, detail=${session.engine.detail}", 1, starts)
        assertEquals(1, stops)
        assertEquals(1, session.engine.triggerCount)
        session.stop()
    }
}
