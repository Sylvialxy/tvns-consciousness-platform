package com.example.platform.sj01

import com.example.platform.wristband.WristbandRateGuard
import org.junit.Assert.*
import org.junit.Test

class WristbandRateGuardTest {
    @Test fun isolatedBleDelayDoesNotStopCollection() {
        val guard = WristbandRateGuard()
        assertFalse(guard.shouldPause(213.9))
        assertFalse(guard.shouldPause(280.0))
        assertFalse(guard.shouldPause(250.0))
        assertFalse(guard.shouldPause(213.9))
    }
    @Test fun persistentMismatchPausesAndResetStartsFresh() {
        val guard = WristbandRateGuard()
        assertFalse(guard.shouldPause(125.0))
        assertFalse(guard.shouldPause(125.0))
        assertTrue(guard.shouldPause(125.0))
        guard.reset()
        assertFalse(guard.shouldPause(125.0))
    }
}
