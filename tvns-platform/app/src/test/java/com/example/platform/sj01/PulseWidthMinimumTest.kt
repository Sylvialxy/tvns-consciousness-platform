package com.example.platform.sj01

import org.junit.Test

class PulseWidthMinimumTest {
    private fun values(width: Double) = mapOf("type" to 0.0, "freq" to 20.0, "pw" to width)
    @Test fun accepts50Microseconds() { Sj01ModeValidation.validate(values(50.0), 30) }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsBelow50Microseconds() { Sj01ModeValidation.validate(values(49.0), 30) }
}
