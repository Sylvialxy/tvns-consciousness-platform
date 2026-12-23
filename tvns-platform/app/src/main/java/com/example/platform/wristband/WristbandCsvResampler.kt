package com.example.platform.wristband

import com.example.platform.ecg.StreamingEcgResampler
import java.io.Reader
import java.io.Writer
import java.util.Locale
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Native files are preserved; exported copies use the selected sample clock. */
object WristbandCsvResampler {
    fun convert(input: Reader, output: Writer, rateHz: Int) {
        require(rateHz in setOf(125, 500, 1000))
        val rawResampler = StreamingEcgResampler(250, rateHz)
        val mvResampler = StreamingEcgResampler(250, rateHz)
        val reader = input.buffered()
        require(reader.readLine() == "session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv") { "不支持的ECG格式" }
        output.write("session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv,output_rate_hz\n")
        val symbols = DecimalFormatSymbols(Locale.US)
        val timeFormat = DecimalFormat("0.000", symbols).apply { isGroupingUsed=false }
        val rawFormat = DecimalFormat("0.000000", symbols).apply { isGroupingUsed=false }
        val mvFormat = DecimalFormat("0.000000000", symbols).apply { isGroupingUsed=false }
        var index = 0L
        var start: Double? = null
        reader.forEachLine { line ->
            if (line.isNotBlank()) {
                val cells = line.split(',')
                require(cells.size == 8) { "ECG行格式错误" }
                if (start == null) start = cells[2].toDouble()
                val raw = rawResampler.process(doubleArrayOf(cells[6].toDouble()))
                val mv = mvResampler.process(doubleArrayOf(cells[7].toDouble()))
                for (i in mv.indices) {
                    val time = start!! + index * 1000.0 / rateHz
                    output.write("${cells[0]},$index,${timeFormat.format(time)},${cells[3]},,,${rawFormat.format(raw[i])},${mvFormat.format(mv[i])},$rateHz\n")
                    index++
                }
            }
        }
        output.flush()
    }

    fun copyOriginal(input: Reader, output: Writer) {
        val reader = input.buffered()
        require(reader.readLine() == "session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv") { "不支持的ECG格式" }
        output.write("session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv,output_rate_hz\n")
        reader.forEachLine { if(it.isNotBlank()) output.write("$it,250\n") }
        output.flush()
    }
}
