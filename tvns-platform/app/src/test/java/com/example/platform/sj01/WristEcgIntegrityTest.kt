package com.example.platform.sj01

import com.example.platform.ecg.WristEcgIntegrity
import com.example.platform.ecg.TriggerEcgAnalyzer
import org.junit.Assert.*
import org.junit.Test

class WristEcgIntegrityTest {
    @Test fun repeatedMainsRestartsObservationAndClearsAfterFiveCleanSeconds() {
        val integrity = WristEcgIntegrity()
        val noise = DoubleArray(250) { kotlin.math.sin(2 * Math.PI * 50 * it / 250) }
        val clean = DoubleArray(250) { kotlin.math.sin(2 * Math.PI * 8 * it / 250) }
        assertTrue(integrity.accept(noise)!!.contains("检出 1 次"))
        repeat(4) { assertTrue(integrity.accept(clean)!!.contains("还需 ${4-it} 秒")) }
        assertTrue(integrity.accept(noise)!!.contains("检出 2 次"))
        repeat(4) { assertNotNull(integrity.accept(clean)) }
        assertNull(integrity.accept(clean))
        assertTrue(integrity.accept(noise)!!.contains("检出 1 次"))
    }
    @Test fun dominantMainsAcrossPacketsIsRejectedAndCleanSignalRecovers() {
        val integrity = WristEcgIntegrity()
        val noise = DoubleArray(250) { 15.0 + 0.3 * kotlin.math.sin(2 * Math.PI * 50 * it / 250) }
        assertNull(integrity.accept(noise.take(100).toDoubleArray()))
        assertTrue(integrity.accept(noise.drop(100).toDoubleArray())!!.contains("工频"))
        val clean = DoubleArray(250 * 6) { 0.2 * kotlin.math.sin(2 * Math.PI * 8 * it / 250) }
        assertNull(integrity.accept(clean))
    }
    @Test fun smallMainsAndCleanPulsesAreNotRejectedAsDominantInterference() {
        val integrity = WristEcgIntegrity()
        assertNull(integrity.accept(DoubleArray(250 * 3) {
            0.2 * kotlin.math.sin(2 * Math.PI * 8 * it / 250) +
                0.01 * kotlin.math.sin(2 * Math.PI * 50 * it / 250)
        }))
    }
    @Test fun detectsFrozenSamplesAcrossPacketBoundariesAndRecovers() {
        val integrity = WristEcgIntegrity()
        assertNull(integrity.accept(DoubleArray(40) { 75.0 }))
        assertNotNull(integrity.accept(DoubleArray(30) { 75.0 }))
        assertNotNull(integrity.accept(DoubleArray(250) { it / 1000.0 }))
        assertNull(integrity.accept(DoubleArray(1250) { it / 1000.0 }))
    }
    @Test fun shortHoldsAreNotSilentlyTreatedAsLongFreezes() {
        val integrity = WristEcgIntegrity()
        assertNull(integrity.accept(DoubleArray(40) { 75.0 }))
        assertNull(integrity.accept(DoubleArray(250) { it / 1000.0 }))
        integrity.reset()
        assertNotNull(integrity.accept(doubleArrayOf(Double.NaN)))
    }
    @Test fun rawQualityFailureOverridesOtherwisePlausibleFilteredHeartRate() {
        val analyzer = TriggerEcgAnalyzer()
        repeat(10) { second ->
            val result = analyzer.accept(DoubleArray(200) { i ->
                val phase = ((second * 200 + i) % 160) - 50
                kotlin.math.exp(-phase * phase / 8.0)
            }, (second + 1) * 1000L, "原始采样停滞")!!
            assertNull(result.heartRate)
            assertNull(result.rmssd)
        }
    }
}
