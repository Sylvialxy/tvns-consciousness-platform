package com.example.platform.plan

import com.example.platform.sj01.*
import org.junit.Assert.*
import org.junit.Test

class PlanPreparationTest {
    private fun device(role: StimulationRole, modeId: Int = 1, level: Int = 0, ready: Boolean = true,
        state: TherapyState = TherapyState.IDLE, flags: Int = 0) = Sj01DeviceState(role,
        "test-${role.name}", modeId, 0, ready, "test", Sj01Status(state, modeId, level, 0, 60, 80, false),
        listOf(Sj01Mode(modeId, 0, flags, 1, mapOf("freq" to 20.0, "pw" to 200.0, "on" to 500000.0, "off" to 250000.0))), "test", 185)
    private fun configured(roles: List<StimulationRole>) = StimulationPlan(name = "unit-test", group = StudyGroup.CUSTOM,
        stages = roles.map { PlanStage(durationSeconds = 1, stimulus = StageStimulus(it, 1, 0, frequencyHz = 20.0, pulseWidthUs = 200)) })

    @Test fun trigeminalAndVagusCannotBeMistakenForMedianAndTrigeminal() {
        val plan = configured(listOf(StimulationRole.MEDIAN, StimulationRole.TRIGEMINAL)).copy(group = StudyGroup.MEDIAN_TRIGEMINAL)
        val report = PlanPreparationCheck.check(plan, listOf(device(StimulationRole.TRIGEMINAL), device(StimulationRole.VAGUS)))
        assertFalse(report.ready)
        assertTrue(report.devices.any { it.contains("缺少正中神经") })
        assertTrue(report.acquisition.isEmpty())
    }
    @Test fun twoMatchedDevicesCanRunWithoutAnyAcquisitionWhenNotRequired() {
        val roles = listOf(StimulationRole.TRIGEMINAL, StimulationRole.VAGUS)
        assertTrue(PlanPreparationCheck.check(configured(roles), roles.map { device(it) }, false, false).ready)
    }
    @Test fun explicitlyRequiredAcquisitionStillBlocksAndIsNotSilentlyDisabled() {
        val p = configured(listOf(StimulationRole.TRIGEMINAL)).copy(requireEcg = true, requireEeg = true)
        val report = PlanPreparationCheck.check(p, listOf(device(StimulationRole.TRIGEMINAL)))
        assertFalse(report.ready)
        assertEquals(2, report.acquisition.size)
        assertTrue(PlanPreparationCheck.check(p, listOf(device(StimulationRole.TRIGEMINAL)), true, true).ready)
    }
    @Test fun deviceDraftImportsEachOwnCurrentModeAndLevelButRequiresExplicitDuration() {
        val p = DeviceTestDraft.create(listOf(device(StimulationRole.TRIGEMINAL, 3, 3), device(StimulationRole.VAGUS, 1, 1)))
        assertEquals(StudyGroup.CUSTOM, p.group)
        assertFalse(p.requireEcg); assertFalse(p.requireEeg)
        assertEquals(listOf(3, 1), p.stages.map { it.stimulus!!.modeId })
        assertEquals(listOf(3, 1), p.stages.map { it.stimulus!!.level })
        assertTrue(p.stages.all { it.durationSeconds == 0 })
        assertEquals(0.5, p.stages[0].stimulus!!.onSeconds, 0.0)
        assertEquals(0.25, p.stages[0].stimulus!!.offSeconds, 0.0)
        assertFalse(PlanRules.errors(p).isEmpty())
        assertFalse(PlanRules.errors(p).any { it.contains("波形参数范围或组合时序无效") })
    }
    @Test fun draftDoesNotChooseAnArbitraryModeWhenCurrentModeIsUnknown() {
        val d = device(StimulationRole.TRIGEMINAL).copy(modes = emptyList())
        val value = DeviceTestDraft.create(listOf(d)).stages.single().stimulus!!
        assertEquals(0, value.modeId); assertEquals(-1, value.level)
    }
    @Test fun activeOrUnknownDevicesAreNeverIncludedAsReadyTestStages() {
        val a = device(StimulationRole.TRIGEMINAL)
        val b = device(StimulationRole.VAGUS, state = TherapyState.RUNNING)
        val c = device(StimulationRole.MEDIAN, ready = false)
        assertEquals(setOf(StimulationRole.TRIGEMINAL), DeviceTestDraft.create(listOf(a, b, c)).requiredRoles)
        val report = PlanPreparationCheck.check(configured(listOf(StimulationRole.TRIGEMINAL)), listOf(a, b, c))
        assertFalse(report.ready)
        assertTrue(report.devices.any { it.contains("迷走神经尚未待机") })
        assertTrue(report.devices.any { it.contains("正中神经状态未知") })
    }
    @Test fun savedModeMustExistAndFormalShamRemainsRejected() {
        val p = configured(listOf(StimulationRole.MEDIAN)).copy(group = StudyGroup.MEDIAN_ONLY)
        assertFalse(PlanPreparationCheck.check(p, listOf(device(StimulationRole.MEDIAN).copy(modes = emptyList()))).ready)
        assertFalse(PlanPreparationCheck.check(p, listOf(device(StimulationRole.MEDIAN, flags = 1))).ready)
        val custom = p.copy(group = StudyGroup.CUSTOM)
        assertFalse(PlanPreparationCheck.check(custom, listOf(device(StimulationRole.MEDIAN, flags = 1))).ready)
        val valid = custom.copy(stages = custom.stages.map { it.copy(stimulus = it.stimulus!!.copy(onSeconds = 0.5, offSeconds = 0.25)) })
        assertTrue(PlanPreparationCheck.check(valid, listOf(device(StimulationRole.MEDIAN, flags = 1))).ready)
    }
    @Test fun preparationIgnoresUnwrittenDeviceMetadataLikeActualExecutionDoes() {
        val d = device(StimulationRole.TRIGEMINAL)
        val withMetadata = d.copy(modes = d.modes.map { it.copy(parameters = it.parameters + ("firmwareMetadata" to 123.0)) })
        assertTrue(PlanPreparationCheck.check(configured(listOf(d.role)), listOf(withMetadata)).ready)
    }
    @Test fun noDeviceDraftCanBeCreatedFromAnEmptyOrUnreadyList() {
        for (devices in listOf(emptyList(), listOf(device(StimulationRole.VAGUS, ready = false)))) {
            try { DeviceTestDraft.create(devices); fail("must require a ready idle device") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun deviceStateCanBeAdoptedDuringInitialConfiguration() {
        val plan = configured(listOf(StimulationRole.TRIGEMINAL))
        val actual = device(StimulationRole.TRIGEMINAL, modeId = 3, level = 4).copy(
            modes = listOf(Sj01Mode(3, 1, 0, 2, mapOf("freq" to 25.0, "pw" to 250.0, "on" to 0.0, "off" to 0.0))))
        val conflicts = PlanDeviceSync.conflicts(plan, listOf(actual))
        assertEquals(1, conflicts.size)
        val synced = PlanDeviceSync.adoptDeviceState(plan, listOf(actual)).stages.single().stimulus!!
        assertEquals(3, synced.modeId); assertEquals(4, synced.level)
        assertEquals(25.0, synced.frequencyHz, 0.0); assertEquals(250, synced.pulseWidthUs)
    }
}
