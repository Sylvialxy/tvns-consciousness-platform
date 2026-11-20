package com.example.platform.ecg

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Display only: matches the delivered wrist app's six cascaded sections.
 * Raw recording and RR/HRV analysis must never consume this output.
 */
class EcgDisplayFilter(sampleRateHz: Int) {
    private class Section(kind: String, frequency: Double, rate: Int, q: Double) {
        private val w = 2 * PI * frequency / rate
        private val c = cos(w)
        private val alpha = sin(w) / (2 * q)
        private val a1 = -2 * c / (1 + alpha)
        private val a2 = (1 - alpha) / (1 + alpha)
        private val b = when (kind) {
            "hp" -> doubleArrayOf((1+c)/2, -(1+c), (1+c)/2)
            "lp" -> doubleArrayOf((1-c)/2, 1-c, (1-c)/2)
            else -> doubleArrayOf(1.0, -2*c, 1.0)
        }.map { it / (1 + alpha) }
        private var z1 = 0.0
        private var z2 = 0.0
        fun process(x: Double): Double {
            val y = b[0]*x + z1
            z1 = b[1]*x - a1*y + z2
            z2 = b[2]*x - a2*y
            return y
        }
        fun reset() { z1=0.0; z2=0.0 }
    }
    init { require(sampleRateHz > 100) }
    private val sections = listOf(
        Section("hp", .5, sampleRateHz, .5411961),
        Section("hp", .5, sampleRateHz, 1.30656296),
        Section("notch", 50.0, sampleRateHz, 20.0),
        Section("notch", 50.0, sampleRateHz, 20.0),
        Section("lp", 45.0, sampleRateHz, .5411961),
        Section("lp", 45.0, sampleRateHz, 1.30656296)
    )
    private var reference: Double? = null
    @Synchronized fun process(value: Double): Double {
        if (!value.isFinite()) { reset(); return Double.NaN }
        // Remove a fixed initial DC reference to avoid a large startup transient.
        // No per-packet mean removal, interpolation or sample deletion.
        if (reference == null) reference = value
        var output = value - reference!!
        sections.forEach { output = it.process(output) }
        return output
    }
    @Synchronized fun reset() { reference=null; sections.forEach { it.reset() } }
}
