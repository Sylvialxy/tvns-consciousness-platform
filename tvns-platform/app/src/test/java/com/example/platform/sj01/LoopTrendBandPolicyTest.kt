package com.example.platform.sj01

import com.example.platform.logic.heartrate.HeartRateLoopPhase
import com.example.platform.logic.heartrate.LoopTrendBandPolicy
import org.junit.Assert.*
import org.junit.Test

class LoopTrendBandPolicyTest {
    @Test fun returnToAReadbackCannotCreateAnotherPurpleBand() {
        // B is still selected logically while the awaited switch already reports A running.
        val observations=listOf(
            Triple(HeartRateLoopPhase.STIMULATING,2,true),
            Triple(HeartRateLoopPhase.RETURNING,2,true),
            Triple(HeartRateLoopPhase.RETURNING,2,false),
            Triple(HeartRateLoopPhase.RETURNING,1,true),
            Triple(HeartRateLoopPhase.COOLDOWN,1,true)
        )
        assertEquals(listOf(true,true,false,false,false),observations.map { (phase,actual,running) ->
            LoopTrendBandPolicy.triggerRunning(phase,2,2,actual,running)
        })
    }

    @Test fun unconfirmedOrUnknownModesNeverShowBRunning() {
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.STARTING,2,2,2,true))
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.RETURNING,2,2,null,true))
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.RETURNING,null,null,null,true))
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.STIMULATING,2,1,2,true))
    }

    @Test fun confirmedBStopsItsBandWhenHardwareStopsOrSelectsA() {
        assertTrue(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.STIMULATING,2,2,2,true))
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.STIMULATING,2,2,2,false))
        assertFalse(LoopTrendBandPolicy.triggerRunning(HeartRateLoopPhase.STIMULATING,2,2,1,true))
    }
}
