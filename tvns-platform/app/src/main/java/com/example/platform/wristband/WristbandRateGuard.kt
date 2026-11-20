package com.example.platform.wristband

/** Arrival throughput is not the ADC clock; isolated BLE stalls are not a mode change. */
internal class WristbandRateGuard {
    private var consecutiveOutside = 0
    fun reset() { consecutiveOutside = 0 }
    fun shouldPause(rate: Double): Boolean {
        consecutiveOutside = if (!rate.isFinite() || rate !in 225.0..275.0) consecutiveOutside + 1 else 0
        return consecutiveOutside >= 3
    }
}
