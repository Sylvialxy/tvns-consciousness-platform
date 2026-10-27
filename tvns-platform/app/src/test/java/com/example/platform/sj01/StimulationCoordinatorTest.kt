package com.example.platform.sj01

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class StimulationCoordinatorTest {
    private class Device(val name: String, val events: MutableList<String>) : StimulationEndpoint {
        override var ready = true
        var state = TherapyState.IDLE
        var mode = 1
        var level = 0
        var refuseStop = false
        var charging = false
        var onStart: (() -> Unit)? = null
        var stopGate: CompletableDeferred<Unit>? = null
        override suspend fun status(): Sj01Status {
            check(ready); events += "$name:read"
            return Sj01Status(state, mode, level, 1800, 1830, 80, charging)
        }
        override suspend fun stop() {
            events += "$name:stop"; stopGate?.await()
            if (!refuseStop) { state = TherapyState.IDLE; level = 0 }
        }
        override suspend fun selectMode(id: Int) { events += "$name:mode"; mode = id }
        override suspend fun start(id: Int) { events += "$name:start"; state = TherapyState.RUNNING; onStart?.invoke() }
        override suspend fun setIntensity(level: Int) { events += "$name:level=$level"; this.level = level }
        override suspend fun pause(paused: Boolean) { state = if (paused) TherapyState.PAUSED else TherapyState.RUNNING }
    }
    private class Rig {
        val events = mutableListOf<String>()
        val tri = Device("tri", events)
        val vagus = Device("vagus", events)
        val median = Device("median", events)
        var selected = StimulationRole.TRIGEMINAL
        val devices = mapOf(StimulationRole.TRIGEMINAL to tri, StimulationRole.VAGUS to vagus, StimulationRole.MEDIAN to median)
        val coordinator = StimulationCoordinator({ devices }, { 1 }, { if (it == StimulationRole.VAGUS) 3 else 0 }, { selected = it })
    }
    private suspend fun mustFail(block: suspend () -> Unit) {
        try { block(); fail("operation should fail") } catch (_: IllegalStateException) { }
    }
    @Test fun switchConfirmsOldStopBeforeStartingTargetAndUsesTargetLevel() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.RUNNING; rig.tri.level = 15
        rig.coordinator.activate(StimulationRole.VAGUS)
        assertTrue(rig.events.indexOf("tri:stop") < rig.events.indexOf("vagus:start"))
        assertTrue(rig.events.indexOf("vagus:level=0") < rig.events.indexOf("vagus:start"))
        assertEquals(3, rig.vagus.level)
        assertEquals(StimulationRole.VAGUS, rig.selected)
        assertEquals(TherapyState.IDLE, rig.tri.state)
    }
    @Test fun refusedStopPreventsAnyTargetStart() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.RUNNING; rig.tri.refuseStop = true
        mustFail { rig.coordinator.activate(StimulationRole.VAGUS) }
        assertFalse(rig.events.contains("vagus:start"))
        assertEquals(StimulationRole.TRIGEMINAL, rig.selected)
    }
    @Test fun unknownPeerBlocksSwitchEvenWhenTargetIsConnected() = runBlocking {
        val rig = Rig(); rig.tri.ready = false
        mustFail { rig.coordinator.activate(StimulationRole.VAGUS) }
        assertFalse(rig.events.any { it.endsWith(":start") })
    }
    @Test fun stopDuringStartCancelsTransactionAndStopsTarget() = runBlocking {
        val rig = Rig(); rig.vagus.onStart = { rig.coordinator.invalidate() }
        mustFail { rig.coordinator.activate(StimulationRole.VAGUS) }
        assertEquals(TherapyState.IDLE, rig.vagus.state)
        assertEquals(StimulationRole.TRIGEMINAL, rig.selected)
    }
    @Test fun stopAttemptsEveryDeviceWhenOneIsUnreachable() = runBlocking {
        val rig = Rig(); rig.tri.ready = false; rig.vagus.state = TherapyState.RUNNING
        mustFail { rig.coordinator.stopAll() }
        assertTrue(rig.events.contains("vagus:stop"))
        assertTrue(rig.events.contains("median:stop"))
        assertEquals(TherapyState.IDLE, rig.vagus.state)
    }
    @Test fun pausedPeerIsStoppedBeforeSwitch() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.PAUSED
        rig.coordinator.activate(StimulationRole.MEDIAN)
        assertTrue(rig.events.indexOf("tri:stop") < rig.events.indexOf("median:start"))
    }
    @Test fun chargeRefusalDoesNotStopOriginalDevice() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.RUNNING; rig.vagus.charging = true
        mustFail { rig.coordinator.activate(StimulationRole.VAGUS) }
        assertFalse(rig.events.contains("tri:stop"))
    }
    @Test fun selectingRoleDoesNotSilentlySwitchAnActiveSession() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.RUNNING
        mustFail { rig.coordinator.select(StimulationRole.VAGUS) }
        assertEquals(StimulationRole.TRIGEMINAL, rig.selected)
    }
    @Test fun pauseAndResumeHaveDistinctStateTransitions() = runBlocking {
        val rig = Rig(); rig.tri.state = TherapyState.RUNNING
        rig.coordinator.pause(StimulationRole.TRIGEMINAL, true)
        assertEquals(TherapyState.PAUSED, rig.tri.state)
        rig.coordinator.pause(StimulationRole.TRIGEMINAL, false)
        assertEquals(TherapyState.RUNNING, rig.tri.state)
    }
    @Test fun userMayChooseAnyOrderIncludingReturningToPreviousTarget() = runBlocking {
        val rig = Rig()
        val choices = listOf(StimulationRole.MEDIAN, StimulationRole.TRIGEMINAL,
            StimulationRole.MEDIAN, StimulationRole.VAGUS, StimulationRole.TRIGEMINAL)
        choices.forEach { role ->
            rig.coordinator.activate(role)
            assertEquals(role, rig.selected)
            assertEquals(1, rig.devices.values.count { it.state == TherapyState.RUNNING })
            assertEquals(TherapyState.RUNNING, rig.devices.getValue(role).state)
        }
    }
    @Test fun slowPeerDoesNotDelayStopOnOtherConnections() = runBlocking {
        val rig = Rig(); val gate = CompletableDeferred<Unit>(); rig.tri.stopGate = gate
        rig.vagus.state = TherapyState.RUNNING
        val task = async { rig.coordinator.stopAll() }
        repeat(3) { yield() }
        assertTrue(rig.events.contains("vagus:stop"))
        assertEquals(TherapyState.IDLE, rig.vagus.state)
        gate.complete(Unit); task.await()
    }
}
