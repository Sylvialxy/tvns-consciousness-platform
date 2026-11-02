package com.example.platform.plan

import com.example.platform.sj01.StimulationRole
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PlanEngineTest {
    private fun stage(role: StimulationRole, seconds: Int = 2) = PlanStage(durationSeconds = seconds,
        stimulus = StageStimulus(role, modeId = 1, level = 0, frequencyHz = 20.0, pulseWidthUs = 200))
    private class Port : PlanTransport {
        val commands = mutableListOf<String>()
        var stopCount = 0
        var failStopAt = -1
        var failStart = false
        var failVerify = false
        var onVerify: ((PlanStage) -> Unit)? = null
        var onStart: (() -> Unit)? = null
        var onStop: (() -> Unit)? = null
        var onPause: (() -> Unit)? = null
        override suspend fun preflight(plan: StimulationPlan) { commands += "CHECK" }
        override suspend fun start(stage: PlanStage): String {
            commands += "START:${stage.stimulus!!.role.name}"; onStart?.invoke()
            check(!failStart) { "start acknowledgement missing" }; return "actual snapshot"
        }
        override suspend fun stopAll(): Boolean { commands += "STOP"; stopCount++; onStop?.invoke(); return stopCount != failStopAt }
        override suspend fun pause(stage: PlanStage, paused: Boolean) { commands += if (paused) "PAUSE" else "RESUME"; if (paused) onPause?.invoke() }
        override fun verify(stage: PlanStage, paused: Boolean) { onVerify?.invoke(stage); check(!failVerify) { "device state unknown" } }
    }
    @Test fun sequenceFollowsConfiguredOrderWithConfirmedStopsAndNoHrvInput() = runBlocking {
        val port = Port(); var clock = 0L; val events = mutableListOf<PlanEvent>()
        val plan = StimulationPlan(name = "test", group = StudyGroup.CUSTOM, stages = listOf(
            stage(StimulationRole.TRIGEMINAL), PlanStage(kind = StageKind.REST, durationSeconds = 1),
            stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL)))
        val engine = PlanEngine(port, { clock }, { clock += 1000; yield() }, { events += it })
        engine.execute(plan)
        assertEquals(RunPhase.COMPLETED, engine.state.value.phase)
        assertEquals(7000L, engine.state.value.totalElapsedMs)
        assertEquals(listOf("START:TRIGEMINAL", "START:MEDIAN", "START:TRIGEMINAL"), port.commands.filter { it.startsWith("START") })
        assertTrue(port.commands.zipWithNext().none { it.first.startsWith("START") && it.second.startsWith("START") })
        assertEquals(4, events.count { it.type == "STAGE_END_CONFIRMED" })
    }
    @Test fun unknownOrFailedOriginalStopPreventsNextStart() = runBlocking {
        val port = Port().apply { failStopAt = 2 }; var clock = 0L
        val engine = PlanEngine(port, { clock }, { clock += 1000 }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.CUSTOM,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals(listOf("START:MEDIAN"), port.commands.filter { it.startsWith("START") })
    }
    @Test fun failedStartIsStoppedAndNeverReportedAsStarted() = runBlocking {
        val port = Port().apply { failStart = true }; val events = mutableListOf<PlanEvent>()
        val engine = PlanEngine(port, { 0 }, {}, { events += it })
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals(0, events.count { it.type == "STAGE_START" })
        assertTrue(port.commands.last() == "STOP")
    }
    @Test fun pauseFreezesTimeAndResumeDoesNotCreateAnotherSession() = runBlocking {
        val port = Port(); var clock = 0L; var ticks = 0; lateinit var engine: PlanEngine
        engine = PlanEngine(port, { clock }, {
            ticks++
            if (engine.state.value.phase == RunPhase.PAUSED) { clock += 100000; engine.requestPause(false) }
            else { clock += 1000; if (ticks == 1) engine.requestPause(true) }
        }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(2000L, engine.state.value.totalElapsedMs)
        assertEquals(1, port.commands.count { it.startsWith("START") })
        assertEquals(1, port.commands.count { it == "PAUSE" })
        assertEquals(1, port.commands.count { it == "RESUME" })
    }
    @Test fun stopDuringStartCannotAdvanceTheSequence() = runBlocking {
        val port = Port(); lateinit var engine: PlanEngine
        engine = PlanEngine(port, { 0 }, {}, {})
        port.onStart = { engine.requestStop("operator stop") }
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.CUSTOM,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))))
        assertEquals(RunPhase.ABORTED, engine.state.value.phase)
        assertEquals(1, port.commands.count { it.startsWith("START") })
        assertTrue(engine.state.value.stopConfirmed == true)
    }
    @Test fun recordFailureStopsTheDeviceAndMarksFault() = runBlocking {
        val port = Port(); var clock = 0L
        val engine = PlanEngine(port, { clock }, { clock += 1000 }, { if (it.type == "STAGE_START") error("disk full") })
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals("STOP", port.commands.last())
    }
    @Test fun controlNeverStartsOrAdjustsAnyStimulator() = runBlocking {
        val port = Port(); var clock = 0L
        val engine = PlanEngine(port, { clock }, { clock += 1000 }, {})
        engine.execute(StimulationPlan(name = "control", group = StudyGroup.CONTROL,
            stages = listOf(PlanStage(kind = StageKind.BASELINE, durationSeconds = 2)),
            controlCondition = ControlCondition.RECORD_ONLY, controlDescription = "explicit condition"))
        assertEquals(RunPhase.COMPLETED, engine.state.value.phase)
        assertFalse(port.commands.any { it.startsWith("START") || it == "PAUSE" || it == "RESUME" })
    }
    @Test fun externalStateChangeFaultsWithoutAutomaticRecovery() = runBlocking {
        val port = Port(); var clock = 0L
        val engine = PlanEngine(port, { clock }, { clock += 1000; port.failVerify = true }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.CUSTOM,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals(1, port.commands.count { it.startsWith("START") })
    }
    @Test fun unconfirmedFinalStopRemainsFaultEvenAfterAllTimingCompletes() = runBlocking {
        val port = object : PlanTransport {
            override suspend fun preflight(plan: StimulationPlan) {}
            override suspend fun start(stage: PlanStage) = ""
            var count = 0
            override suspend fun stopAll() = ++count == 1
            override suspend fun pause(stage: PlanStage, paused: Boolean) {}
            override fun verify(stage: PlanStage, paused: Boolean) {}
        }
        var clock = 0L
        val engine = PlanEngine(port, { clock }, { clock += 1000 }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals(false, engine.state.value.stopConfirmed)
    }
    @Test fun pendingStopBeforeExecutionDoesNotStartAnyDevice() = runBlocking {
        val port = Port(); val engine = PlanEngine(port, { 0 }, {}, {})
        engine.requestStop("stop before start")
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(RunPhase.ABORTED, engine.state.value.phase)
        assertFalse(port.commands.any { it.startsWith("START") })
    }
    @Test fun configurationAndAcknowledgementTimeIsNotCountedAsStageRuntime() = runBlocking {
        val port = Port(); var clock = 0L; port.onStart = { clock += 30000 }
        val engine = PlanEngine(port, { clock }, { clock += 1000 }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(2000L, engine.state.value.totalElapsedMs)
        assertEquals(32000L, clock)
    }
    @Test fun pauseAtStageBoundaryDoesNotStartNextDeviceBeforeResume() = runBlocking {
        val port = Port(); var clock = 0L; lateinit var engine: PlanEngine; var checked = false
        port.onStop = { if (port.stopCount == 2) engine.requestPause(true) }
        engine = PlanEngine(port, { clock }, {
            if (engine.state.value.phase == RunPhase.PAUSED) {
                assertEquals(1, port.commands.count { it.startsWith("START") })
                checked = true; clock += 100000; engine.requestPause(false)
            } else clock += 1000
        }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.CUSTOM,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))))
        assertTrue(checked)
        assertEquals(4000L, engine.state.value.totalElapsedMs)
        assertEquals(RunPhase.COMPLETED, engine.state.value.phase)
    }
    @Test fun elapsedStageIsNotResumedAfterLatePauseAcknowledgement() = runBlocking {
        val port = Port(); var clock = 0L; lateinit var engine: PlanEngine
        port.onPause = { clock += 1000 }
        engine = PlanEngine(port, { clock }, {
            if (engine.state.value.phase == RunPhase.PAUSED) engine.requestPause(false)
            else { clock += 1000; engine.requestPause(true) }
        }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(stage(StimulationRole.MEDIAN))))
        assertEquals(2000L, engine.state.value.totalElapsedMs)
        assertFalse(port.commands.contains("RESUME"))
    }
    @Test fun unexpectedOutputDuringBetweenStagePausePreventsNextStart() = runBlocking {
        val port = Port(); var clock = 0L; lateinit var engine: PlanEngine
        port.onStop = { if (port.stopCount == 2) engine.requestPause(true) }
        port.onVerify = { stage ->
            if (engine.state.value.phase == RunPhase.PAUSED) {
                assertEquals(StageKind.REST, stage.kind)
                assertNull(stage.stimulus)
                error("physical button started an idle device")
            }
        }
        engine = PlanEngine(port, { clock }, { clock += 1000 }, {})
        engine.execute(StimulationPlan(name = "test", group = StudyGroup.CUSTOM,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))))
        assertEquals(RunPhase.FAULTED, engine.state.value.phase)
        assertEquals(listOf("START:MEDIAN"), port.commands.filter { it.startsWith("START") })
        assertEquals("STOP", port.commands.last())
    }
}
