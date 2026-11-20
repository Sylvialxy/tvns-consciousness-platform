package com.example.platform.sj01

import com.example.platform.logic.heartrate.*
import org.junit.Assert.*
import org.junit.Test

class HeartRateLoopTest {
    private class Scenario {
        val loop = HeartRateLoop(HeartRateLoopConfig(baselineSeconds = 30, cooldownSeconds = 5))
        var now = 0L
        var seq = 0L
        val actions = mutableListOf<HeartRateLoopAction>()
        init { loop.start(now) }
        fun feed(hr: Double? = 70.0, issue: String? = null, dt: Long = 1000) {
            now += dt
            actions += loop.sample(TriggerEcgSample(++seq, now, hr, null, issue), now)
            actions += loop.tick(now)
        }
        fun baseline() {
            repeat(31) { feed() }
            assertEquals(HeartRateLoopPhase.ARMED, loop.phase)
        }
        fun trigger() {
            baseline()
            repeat(4) { feed(85.0) }
            assertEquals(HeartRateLoopPhase.STARTING, loop.phase)
        }
    }
    @Test fun baselinePausesOnBadSignalWithoutCountingRejectedTime() {
        val s = Scenario()
        repeat(20) { s.feed() }
        s.feed(null, "接触噪声")
        assertEquals(19, s.loop.baselineProgressSeconds)
        repeat(10) { s.feed(null, "接触噪声") }
        assertEquals(19, s.loop.baselineProgressSeconds)
        repeat(11) { s.feed() }
        assertEquals(29, s.loop.baselineProgressSeconds)
        assertEquals(HeartRateLoopPhase.BASELINE, s.loop.phase)
        s.feed()
        assertEquals(HeartRateLoopPhase.ARMED, s.loop.phase)
        assertEquals(70.0, s.loop.baseline!!, 0.001)
    }
    @Test fun transientRiseAndRepeatedOldSamplesNeverTrigger() {
        val s = Scenario(); s.baseline()
        repeat(3) { s.feed(85.0) }
        s.feed(70.0)
        repeat(20) {
            s.now += 100
            s.actions += s.loop.sample(TriggerEcgSample(s.seq, s.now, 90.0, null), s.now)
        }
        assertEquals(0, s.loop.triggerCount)
        assertTrue(s.actions.isEmpty())
    }
    @Test fun threeSecondsSustainedRiseProducesExactlyOneStartUntilRecovery() {
        val s = Scenario(); s.trigger()
        assertEquals(listOf(HeartRateLoopAction.START), s.actions)
        s.loop.started(s.now)
        repeat(5) { s.feed(85.0) }
        assertEquals(HeartRateLoopPhase.STOPPING, s.loop.phase)
        assertEquals(1, s.actions.count { it == HeartRateLoopAction.STOP })
        s.loop.stopped(s.now)
        repeat(20) { s.feed(85.0) }
        assertEquals(HeartRateLoopPhase.RECOVERY, s.loop.phase)
        assertEquals(1, s.loop.triggerCount)
        repeat(6) { s.feed(72.0) }
        assertEquals(HeartRateLoopPhase.ARMED, s.loop.phase)
        repeat(4) { s.feed(85.0) }
        assertEquals(2, s.loop.triggerCount)
    }
    @Test fun timerStartsOnlyAfterDeviceAcknowledges() {
        val s = Scenario(); s.trigger()
        repeat(2) { s.feed(85.0) }
        assertEquals(HeartRateLoopPhase.STARTING, s.loop.phase)
        s.loop.started(s.now)
        repeat(4) { s.feed(85.0) }
        assertEquals(HeartRateLoopPhase.STIMULATING, s.loop.phase)
        s.feed(85.0)
        assertEquals(HeartRateLoopPhase.STOPPING, s.loop.phase)
    }
    @Test fun badSignalDuringStimulationStopsAndCannotAutoResume() {
        val s = Scenario(); s.trigger(); s.loop.started(s.now)
        s.feed(null, "RR 间期异常")
        assertEquals(HeartRateLoopPhase.STOPPING, s.loop.phase)
        s.loop.stopped(s.now)
        assertEquals(HeartRateLoopPhase.ERROR, s.loop.phase)
        repeat(10) { s.feed(90.0) }
        assertEquals(1, s.loop.triggerCount)
    }
    @Test fun streamLossUsesFullStopConfirmationTimeout() {
        val s = Scenario(); s.baseline()
        s.now += 4000
        assertEquals(listOf(HeartRateLoopAction.STOP), s.loop.tick(s.now))
        assertEquals(s.now + 15000, s.loop.deadlineMs)
        s.loop.tick(s.now + 14999)
        assertEquals(HeartRateLoopPhase.STOPPING, s.loop.phase)
        s.loop.tick(s.now + 15000)
        assertEquals(HeartRateLoopPhase.ERROR, s.loop.phase)
        assertTrue(s.loop.detail.contains("未知"))
    }
    @Test fun staleAndNonFiniteHeartRatesCannotTrigger() {
        val s = Scenario(); s.baseline()
        repeat(10) {
            s.now += 1000
            s.actions += s.loop.sample(TriggerEcgSample(++s.seq, s.now - 2000, 150.0, null), s.now)
        }
        s.feed(Double.NaN)
        assertEquals(0, s.loop.triggerCount)
    }
    @Test fun userStopCannotBeUndoneByLateStartAcknowledgement() {
        val s = Scenario(); s.trigger()
        assertEquals(listOf(HeartRateLoopAction.STOP), s.loop.stop(s.now))
        s.loop.started(s.now + 10)
        assertEquals(HeartRateLoopPhase.STOPPING, s.loop.phase)
        s.loop.stopped(s.now + 20)
        assertEquals(HeartRateLoopPhase.STOPPED, s.loop.phase)
    }
    @Test fun rejectsRecoveryThresholdWithoutHysteresis() {
        assertThrows(IllegalArgumentException::class.java) {
            HeartRateLoopConfig(recoveryBpm = 10.0)
        }
    }
}
