package com.example.platform.wristband

import com.example.platform.ecg.StreamingEcgResampler
import java.io.File
import java.util.Locale

/** Original capture is retained; this file contains derived samples, never invented raw ADC values. */
object UniformEcgExport {
    val rates = listOf(125, 500, 1000)
    fun convert(source: File, destination: File, targetHz: Int) {
        require(targetHz in rates)
        val resampler = StreamingEcgResampler(250, targetHz)
        source.bufferedReader().use { reader ->
            destination.bufferedWriter().use { writer ->
                reader.readLine()
                writer.write("session_id,sample_index,relative_time_seconds,ecg_mv,source_rate_hz,export_rate_hz,processing\n")
                var index = 0L
                reader.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    val row = line.split(',')
                    require(row.size >= 8) { "原始ECG记录格式无效" }
                    val value = row[7].toDouble()
                    require(value.isFinite())
                    for (sample in resampler.process(doubleArrayOf(value))) {
                        writer.write(String.format(Locale.US, "%s,%d,%.9f,%.9f,250,%d,FIR_linear_resampled\n", row[0], index, index.toDouble()/targetHz, sample, targetHz))
                        index++
                    }
                }
            }
        }
    }
}
