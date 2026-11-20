package com.example.platform.sj01

import com.example.platform.ecg.EcgDisplayFilter
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class EcgDisplayFilterTest {
    @Test fun constantElectrodeOffsetDoesNotProduceStartupSpike() {
        val filter = EcgDisplayFilter(250)
        repeat(2500) { assertEquals(0.0, filter.process(72.0), 1e-10) }
    }
    @Test fun suppressesMainsWhileRetainingQrsBandAtSupportedRates() {
        for (rate in listOf(200,250)) {
            fun gain(frequency: Double): Double {
                val filter = EcgDisplayFilter(rate)
                var energy=0.0
                repeat(rate*12) { i ->
                    val y=filter.process(sin(2*PI*frequency*i/rate))
                    if (i>=rate*6) energy+=y*y
                }
                return sqrt(energy/(rate*6)*2)
            }
            assertTrue("10 Hz should remain visible",gain(10.0) in .9..1.1)
            assertTrue("50 Hz should be attenuated",gain(50.0)<.001)
        }
    }
    @Test fun resetRecoversFromInvalidInputAndNewDcLevel() {
        val filter=EcgDisplayFilter(250)
        repeat(300) { filter.process(sin(it.toDouble())) }
        assertTrue(filter.process(Double.NaN).isNaN())
        repeat(300) { assertEquals(0.0,filter.process(-100.0),1e-10) }
    }
}
