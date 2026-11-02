package com.example.platform.cateye

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class EegDisplayFilterTest {
    @Test fun preservesTenHertzButSuppressesFiftyHertzAndSlowDrift() {
        fun gain(frequency: Double): Double {
            val filter = EegDisplayFilter()
            val input = DoubleArray(256 * 8) { sin(2.0 * PI * frequency * it / 256.0) * 1000.0 }
            val output = input.map { filter.process(it.toInt().toShort()) }
            val start = 256 * 4
            val inputRms = sqrt(input.drop(start).map { it * it }.average())
            val outputRms = sqrt(output.drop(start).map { it * it }.average())
            return outputRms / inputRms
        }
        assertTrue("10 Hz EEG band should remain visible", gain(10.0) > 0.8)
        assertTrue("50 Hz mains interference should be attenuated", gain(50.0) < 0.05)
        assertTrue("0.1 Hz baseline drift should be attenuated", gain(0.1) < 0.45)
    }

    @Test fun resetRemovesPreviousDeviceState() {
        val reused = EegDisplayFilter()
        repeat(300) { reused.process(10_000) }
        reused.reset()
        val fresh = EegDisplayFilter()
        val sequence = shortArrayOf(-5000, -4800, -4500, -4100, -3900)
        sequence.forEach {
            assertTrue(abs(reused.process(it) - fresh.process(it)) < 0.000001)
        }
    }
}
