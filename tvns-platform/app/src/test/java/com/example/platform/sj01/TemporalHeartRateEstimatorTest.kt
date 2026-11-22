package com.example.platform.sj01

import com.example.platform.ecg.TemporalHeartRateEstimator
import org.junit.Assert.*
import org.junit.Test

class TemporalHeartRateEstimatorTest {
    private fun established() = TemporalHeartRateEstimator().apply {
        for (i in 0..4) accept(80.0, i * 1000L, i * 200L)
    }

    @Test fun isolatedDoubleAndHalfRateDoNotBecomeOutput() {
        val tracker = established()
        assertNull(tracker.accept(160.0, 5000, 1000).heartRate)
        assertEquals(80.0, tracker.accept(80.0, 6000, 1200).heartRate!!, 0.01)
        assertNull(tracker.accept(40.0, 7000, 1400).heartRate)
        assertEquals(80.0, tracker.accept(80.0, 8000, 1600).heartRate!!, 0.01)
    }

    @Test fun overlappingWindowsCannotConfirmJumpFromOneBeat() {
        val tracker = established()
        repeat(5) { i -> assertNull(tracker.accept(150.0, 5000 + i * 1000L, 1000).heartRate) }
        assertNotNull(tracker.accept(80.0, 10000, 2000).heartRate)
    }

    @Test fun sustainedLargeRiseIsConfirmedAndFollowedWithoutRepeatedPauses() {
        val tracker = established()
        val values = (5..16).map { tracker.accept(150.0, it * 1000L, it * 200L).heartRate }
        assertNull(values[0]); assertNull(values[1])
        assertTrue(values.drop(2).all { it != null })
        val measured = values.filterNotNull()
        assertTrue(measured.first() in 80.0..140.0)
        assertTrue(measured.last() > 147.0)
        assertTrue(measured.zipWithNext().all { (a,b) -> b >= a && b <= 150.0 })
    }

    @Test fun ordinaryRiseRemainsResponsiveAndDoesNotOvershoot() {
        val tracker = established()
        val values = (5..12).map { tracker.accept(90.0, it * 1000L, it * 200L).heartRate }
        assertTrue(values.all { it != null && it in 80.0..90.0 })
        assertTrue(values[3]!! > 85.0)
        assertTrue(values.last()!! > 89.0)
    }

    @Test fun displayedThresholdCanBeReachedWithoutAnInfiniteExponentialTail() {
        val tracker = established()
        val results = (5..24).map { tracker.accept(85.0, it * 1000L, it * 200L).heartRate }
        assertTrue(results.any { it == 85.0 })
        assertTrue(results.filterNotNull().all { it <= 85.0 })
    }

    @Test fun missingInputNeverReturnsAnOldRateAndLongGapReinitializes() {
        val tracker = established()
        assertNull(tracker.accept(null, 5000, null).heartRate)
        assertNull(tracker.accept(null, 10000, null).heartRate)
        assertNull(tracker.accept(100.0, 11000, 2200).heartRate)
        assertEquals(100.0, tracker.accept(100.0, 12000, 2400).heartRate!!, 0.01)
        assertNull(tracker.accept(100.0, 12000, 2400).heartRate)
    }

    @Test fun resetDoesNotCarryPriorHeartRateOrPendingJumpIntoNewCollection() {
        val tracker = established()
        tracker.accept(150.0, 5000, 1000)
        tracker.reset()
        assertNull(tracker.accept(65.0, 6000, 0).heartRate)
        assertEquals(65.0, tracker.accept(65.0, 7000, 200).heartRate!!, 0.01)
    }
}
