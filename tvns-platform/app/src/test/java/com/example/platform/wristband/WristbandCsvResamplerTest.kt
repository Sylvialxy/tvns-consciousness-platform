package com.example.platform.wristband

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter

class WristbandCsvResamplerTest {
    @Test fun nativeExportKeepsValuesAndAddsOnlyOutputRate() {
        val source="session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv\ns,0,1000,1001,1,0,42,0.250000000\ns,1,1004,1005,1,1,43,0.260000000\n"
        val writer=StringWriter()
        WristbandCsvResampler.copyOriginal(StringReader(source),writer)
        val lines=writer.toString().trim().lines()
        assertEquals(9,lines.first().split(',').size)
        assertEquals("s,0,1000,1001,1,0,42,0.250000000,250",lines[1])
        assertEquals("s,1,1004,1005,1,1,43,0.260000000,250",lines[2])
    }
    @Test fun outputUsesSelectedClockAndPreservesDuration() {
        val source = "session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv\n" +
            (0..250).joinToString("\n") { "test,$it,${1000 + it * 4},2000,1,$it,100,1.0" }
        for (rate in listOf(125, 500, 1000)) {
            val writer = StringWriter()
            WristbandCsvResampler.convert(StringReader(source), writer, rate)
            val rows = writer.toString().trim().lines().drop(1).map { it.split(',') }
            assertEquals(rate + 1, rows.size)
            assertEquals(1000.0, rows.first()[2].toDouble(), 0.001)
            assertEquals(2000.0, rows.last()[2].toDouble(), 0.001)
            rows.zipWithNext().forEach { (a,b) -> assertEquals(1000.0 / rate, b[2].toDouble() - a[2].toDouble(), 0.001) }
            assertTrue(rows.all { it.size == 9 && it[8] == rate.toString() })
            assertFalse(writer.toString().lineSequence().first().contains("source_rate_hz"))
            assertFalse(writer.toString().lineSequence().first().contains("resampled"))
            assertEquals(1.0, rows.last()[7].toDouble(), 0.000001)
        }
    }
    @Test fun preservesTenHzWaveformWithDocumentedFirDelay() {
        val header="session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv\n"
        val source=header+(0..2500).joinToString("\n") { i ->
            val v=kotlin.math.sin(2*Math.PI*10*i/250)
            "test,$i,${i*4},2000,1,0,${v*100},$v"
        }
        for(rate in listOf(125,500,1000)) {
            val output=StringWriter()
            WristbandCsvResampler.convert(StringReader(source),output,rate)
            val rows=output.toString().trim().lines().drop(1)
            assertEquals(10*rate+1,rows.size)
            rows.drop(rate).forEach { row ->
                val cells=row.split(',')
                val time=cells[2].toDouble()/1000
                // Existing 31-tap causal FIR delays the waveform by 15/250 seconds.
                val expected=kotlin.math.sin(2*Math.PI*10*(time-15.0/250))
                assertEquals(expected,cells[7].toDouble(),0.03)
                assertEquals(cells[7].toDouble()*100,cells[6].toDouble(),0.00001)
            }
        }
    }
}
