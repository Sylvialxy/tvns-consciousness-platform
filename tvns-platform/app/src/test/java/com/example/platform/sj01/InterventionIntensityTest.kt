package com.example.platform.sj01

import com.example.platform.logic.strategy.InterventionConfig
import com.example.platform.tvns.StimParam
import org.junit.Assert.*
import org.junit.Test

class InterventionIntensityTest {
    @Test fun feedbackSwitchKeepsOperatorLevelWithoutMutatingPreset() {
        val original = InterventionConfig.Threshold(StimParam(freq = 25), StimParam(freq = 50))
        val updated = original.withIntensity(7) as InterventionConfig.Threshold
        assertEquals(7, updated.enhancedParam.currentIntensity)
        assertEquals(7, updated.maintenanceParam.currentIntensity)
        assertEquals(0, original.enhancedParam.currentIntensity)
        assertEquals(50, updated.maintenanceParam.freq)
    }
    @Test fun everyLoopStepUsesSelectedLevel() {
        val original = InterventionConfig.Loop(listOf(StimParam(), StimParam(freq = 50)), 3)
        val updated = original.withIntensity(9) as InterventionConfig.Loop
        assertTrue(updated.params.all { it.currentIntensity == 9 })
        assertEquals(3, updated.interval)
        assertTrue(original.params.all { it.currentIntensity == 0 })
    }
}
