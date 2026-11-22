package com.example.platform.sj01

import com.example.platform.ecg.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import com.example.platform.logic.heartrate.*

class RealWristbandReplayTest {
    @Test fun replayRecordedWristEcgThroughActualFiltersAndAnalyzer() {
        val path = System.getenv("ECG_REPLAY_CSV")
        assumeTrue("Set ECG_REPLAY_CSV to a local wrist CSV", path != null && File(path).isFile)
        val notch = BiquadNotchFilter(sampleRateHz = 250)
        val resampler = StreamingEcgResampler(inputRateHz = 250, outputRateHz = 200)
        val analyzer = TriggerEcgAnalyzer()
        val integrity = WristEcgIntegrity()
        val processed = mutableListOf<Double>()
        val points = mutableListOf<com.example.platform.logic.heartrate.TriggerEcgSample>()
        var previousSequence: Int? = null
        var packetSequence = -1
        val packet = mutableListOf<Double>()
        var receivedAt = 0L
        fun flush() {
            if (packet.size != 64) { packet.clear(); return }
            if (previousSequence != null && packetSequence != (previousSequence!! + 1) % 256) {
                analyzer.reset(); notch.reset(); resampler.reset(); integrity.reset()
            }
            val samples = resampler.process(notch.process(packet.toDoubleArray()))
            processed.addAll(samples.toList())
            analyzer.accept(samples, receivedAt, integrity.accept(packet.toDoubleArray()))?.let { points += it }
            previousSequence = packetSequence
            packet.clear()
        }
        File(path!!).useLines { lines ->
            lines.drop(1).forEach { line ->
                val cells = line.split(',')
                if (cells.size >= 8) {
                    val sequence = cells[4].toInt()
                    if (packet.isNotEmpty() && sequence != packetSequence) flush()
                    packetSequence = sequence
                    receivedAt = cells[3].toLong()
                    packet += cells[7].toDouble()
                }
            }
        }
        flush()
        val valid = points.filter { it.heartRate != null }
        println("REAL_REPLAY total=${points.size} valid=${valid.size} quality=${points.groupingBy { it.qualityIssue ?: "OK" }.eachCount()}")
        println("REAL_REPLAY HR=" + valid.map { String.format(java.util.Locale.US, "%.1f", it.heartRate) })
        // Other captures can be inspected without applying the visually checked
        // acceptance intervals that belong only to the original benchmark.
        if (System.getenv("ECG_REPLAY_DIAGNOSTIC") == "1") {
            val rmssdPoints = points.mapNotNull { it.rmssd }
            println("REAL_RMSSD valid=${rmssdPoints.size} status=${points.groupingBy { it.rmssdStatus ?: "OK" }.eachCount()}")
            println("REAL_HR_RANGE min=${valid.minOfOrNull { it.heartRate!! }} max=${valid.maxOfOrNull { it.heartRate!! }}")
            println("REAL_RMSSD_RANGE min=${rmssdPoints.minOrNull()} max=${rmssdPoints.maxOrNull()}")
            val steps = points.zipWithNext().mapNotNull { (a,b) ->
                if (a.heartRate != null && b.heartRate != null && b.receivedAtMs-a.receivedAtMs <= 1500)
                    kotlin.math.abs(b.heartRate!! - a.heartRate!!) else null
            }
            println("HR_CONTINUITY consecutive_steps=${steps.size} max_step=${steps.maxOrNull()} steps_over_20=${steps.count { it > 20 }}")
            System.getenv("ECG_REPLAY_FEATURES")?.let { output ->
                File(output).bufferedWriter().use { writer ->
                    writer.write("seconds_since_first_result,raw_hr_bpm,hr_bpm,quality,estimator_status,observed_rr_ms\n")
                    points.forEach { point ->
                        val row = listOf((point.receivedAtMs-points.first().receivedAtMs)/1000.0,
                            point.rawHeartRate, point.heartRate, point.qualityIssue, point.heartRateStatus,
                            point.observedRrMs.joinToString(";"))
                        writer.write(row.joinToString(",") { "\""+(it?.toString() ?: "").replace("\"","\"\"")+"\"" }+"\n")
                    }
                }
            }
            assertTrue(points.isNotEmpty())
            assertTrue(points.zipWithNext().all { it.second.sequence > it.first.sequence })
            return
        }
        if (System.getenv("ECG_REPLAY_DEBUG") == "1") {
            File(path + ".filtered.csv").bufferedWriter().use { writer ->
                writer.write("sample,mv,peak\n")
                val flags = mutableSetOf<Int>()
                for (start in 0 until processed.size - 2000 step 2000) {
                    TriggerRPeakDetector.detect(processed.subList(start, start + 2000).toDoubleArray())
                        .forEach { flags += start + it }
                }
                processed.forEachIndexed { i, value -> writer.write("$i,$value,${if (i in flags) 1 else 0}\n") }
            }
        }
        assertTrue(points.isNotEmpty())
        // Benchmark for the supplied 2026-11-18 capture, not an acceptance rule for arbitrary ECG.
        assertTrue("Recorded ECG should retain useful measured beats", valid.size > points.size * 0.65)
        val loop = HeartRateLoop(HeartRateLoopConfig())
        loop.start(points.first().receivedAtMs - 1000)
        var baselineAt: Long? = null
        for (point in points) {
            loop.sample(point, point.receivedAtMs)
            if (loop.phase == HeartRateLoopPhase.ARMED) { baselineAt = point.receivedAtMs; break }
        }
        assertNotNull("Real capture must be able to complete a quality-paused baseline", baselineAt)
        println("REAL_BASELINE seconds=" + ((baselineAt!! - points.first().receivedAtMs) / 1000.0) + " bpm=" + loop.baseline)
        // This interval was visually checked against the narrow positive ECG peaks.
        val checkedRR = EcgProcessor.triggerRRIntervals(processed.subList(80 * 200, 90 * 200).toDoubleArray()).sorted()
        assertTrue(checkedRR.isNotEmpty())
        val checkedHr = 60000.0 / checkedRR[checkedRR.size / 2]
        println("VISUALLY_CHECKED_80_90S bpm=$checkedHr")
        assertTrue("Clean interval should remain near the observed ~83 bpm, actual=$checkedHr", checkedHr in 77.0..89.0)
    }
}
