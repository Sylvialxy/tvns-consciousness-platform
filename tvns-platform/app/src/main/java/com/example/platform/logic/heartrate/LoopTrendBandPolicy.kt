package com.example.platform.logic.heartrate

/** Display only: the tracked parameter can lag hardware readback during a mode switch. */
internal object LoopTrendBandPolicy {
    fun triggerRunning(
        phase: HeartRateLoopPhase?, triggerModeId: Int?, trackedModeId: Int?,
        actualModeId: Int?, actualRunning: Boolean
    ): Boolean = triggerModeId != null && actualRunning &&
        phase in setOf(HeartRateLoopPhase.STIMULATING, HeartRateLoopPhase.RETURNING) &&
        trackedModeId == triggerModeId && actualModeId == triggerModeId
}
