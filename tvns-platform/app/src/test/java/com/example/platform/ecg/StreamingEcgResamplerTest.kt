package com.example.platform.ecg

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class StreamingEcgResamplerTest {
    @Test
    fun convertsFiveSecondsFrom250HzTo200Hz() {
        val input = DoubleArray(250 * 5) { sin(2.0 * PI * 10.0 * it / 250.0) }
        val output = StreamingEcgResampler(250, 200).process(input)
        assertEquals(1000, output.size)
        assertTrue(output.all { it.isFinite() })
    }

    @Test
    fun packetBoundariesDoNotChangeOutput() {
        val input = DoubleArray(2500) { sin(2.0 * PI * 7.0 * it / 250.0) }
        val complete = StreamingEcgResampler(250, 200).process(input)

        val packetedResampler = StreamingEcgResampler(250, 200)
        val packeted = ArrayList<Double>()
        input.toList().chunked(64).forEach { chunk ->
            packeted.addAll(packetedResampler.process(chunk.toDoubleArray()).toList())
        }
        assertArrayEquals(complete, packeted.toDoubleArray(), 1e-12)
    }
}
