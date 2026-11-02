package com.example.platform.plan

import com.example.platform.sj01.StimulationRole
import org.junit.Assert.*
import org.junit.Test

class PlanRulesTest {
    private fun stage(role: StimulationRole) = PlanStage(durationSeconds = 60,
        stimulus = StageStimulus(role, modeId = 1, level = 0, frequencyHz = 20.0, pulseWidthUs = 200))
    @Test fun templatesRemainIncompleteUntilOperatorConfiguresThem() {
        StudyGroup.values().forEach { assertFalse(PlanRules.errors(PlanRules.template(it)).isEmpty()) }
    }
    @Test fun stimulationTemplatesProvideTargetSpecificResearchStartingPoints() {
        val median = PlanRules.template(StudyGroup.MEDIAN_ONLY).stages.single()
        val vagus = PlanRules.template(StudyGroup.VAGUS_EXPLORATORY).stages.single()
        assertEquals(30 * 60, median.durationSeconds)
        assertEquals(20.0, median.stimulus!!.frequencyHz, 0.0)
        assertEquals(300, median.stimulus.pulseWidthUs)
        assertEquals(20 * 60, PlanRules.template(StudyGroup.MEDIAN_TRIGEMINAL).stages[1].durationSeconds)
        assertEquals(30 * 60, vagus.durationSeconds)
        assertEquals(30.0, vagus.stimulus!!.onSeconds, 0.0)
        assertEquals(30.0, vagus.stimulus.offSeconds, 0.0)
        assertEquals(1, vagus.stimulus.level)
    }
    @Test fun combinedPlanAcceptsEitherOrderAndRepeatedTargets() {
        val a = stage(StimulationRole.TRIGEMINAL); val b = stage(StimulationRole.MEDIAN)
        val plan = StimulationPlan(name = "test", group = StudyGroup.MEDIAN_TRIGEMINAL,
            stages = listOf(a, PlanStage(kind = StageKind.REST, durationSeconds = 10), b, stage(StimulationRole.TRIGEMINAL)))
        assertTrue(PlanRules.errors(plan).isEmpty())
        assertEquals(190L, plan.totalSeconds)
        assertEquals(180L, plan.stimulationSeconds)
    }
    @Test fun formalGroupsDoNotAcceptVagusStages() {
        val plan = StimulationPlan(name = "test", group = StudyGroup.MEDIAN_TRIGEMINAL,
            stages = listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL), stage(StimulationRole.VAGUS)))
        assertFalse(PlanRules.errors(plan).isEmpty())
    }
    @Test fun vagusExplorationIsSeparateFromFormalGroup() {
        val plan = StimulationPlan(name = "test", group = StudyGroup.VAGUS_EXPLORATORY, stages = listOf(stage(StimulationRole.VAGUS)))
        assertTrue(PlanRules.errors(plan).isEmpty())
        assertEquals("独立探索", plan.group.studyLabel)
    }
    @Test fun controlRequiresExplicitConditionAndCannotContainStimulation() {
        val draft = StimulationPlan(name = "control", group = StudyGroup.CONTROL,
            stages = listOf(PlanStage(kind = StageKind.BASELINE, durationSeconds = 60)))
        assertFalse(PlanRules.errors(draft).isEmpty())
        val confirmed = draft.copy(controlCondition = ControlCondition.RECORD_ONLY, controlDescription = "仅记录条件")
        assertTrue(PlanRules.errors(confirmed).isEmpty())
        assertFalse(PlanRules.errors(confirmed.copy(stages = listOf(stage(StimulationRole.MEDIAN)))).isEmpty())
    }
    @Test fun impossibleWaveformAndOutOfRangeLevelAreRejected() {
        val value = stage(StimulationRole.MEDIAN)
        val bad = value.copy(stimulus = value.stimulus!!.copy(frequencyHz = 9000.0, pulseWidthUs = 5000000, level = 21))
        assertFalse(PlanRules.errors(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(bad))).isEmpty())
    }
    @Test fun duplicateStageIdsAndInconsistentRestPayloadAreRejected() {
        val value = stage(StimulationRole.MEDIAN)
        assertFalse(PlanRules.errors(StimulationPlan(name = "test", group = StudyGroup.MEDIAN_ONLY, stages = listOf(value, value))).isEmpty())
        assertFalse(PlanRules.errors(StimulationPlan(name = "test", group = StudyGroup.CUSTOM, stages = listOf(value.copy(kind = StageKind.REST)))).isEmpty())
    }
    @Test fun codecPreservesDraftAndExecutionParametersWithoutMigratingOldAdaptiveConfig() {
        val draft = PlanRules.template(StudyGroup.MEDIAN_TRIGEMINAL)
        assertEquals(draft, PlanCodec.decode(PlanCodec.encode(draft)))
        val plan = StimulationPlan(name = "versioned", revision = 3, group = StudyGroup.MEDIAN_ONLY,
            stages = listOf(stage(StimulationRole.MEDIAN)), notes = "记录", requireEcg = true)
        assertEquals(plan, PlanCodec.decode(PlanCodec.encode(plan)))
        for (text in listOf("{}", "{\"schema\":99}", "{\"type\":\"Threshold\"}")) {
            try { PlanCodec.decode(text); fail("incompatible schema must not be migrated") } catch (_: Exception) { }
        }
    }
    @Test fun fractionalOnOffIsPreservedAndUnsetLevelRemainsDraft() {
        val value = stage(StimulationRole.MEDIAN).copy(stimulus = StageStimulus(StimulationRole.MEDIAN,
            modeId = 1, level = 0, frequencyHz = 20.0, pulseWidthUs = 200, onSeconds = 0.5, offSeconds = 0.25))
        val plan = StimulationPlan(name = "fractional", group = StudyGroup.MEDIAN_ONLY, stages = listOf(value))
        assertTrue(PlanRules.errors(plan).isEmpty())
        assertEquals(500000.0, value.stimulus!!.parameters().getValue("on"), 0.0)
        assertEquals(plan, PlanCodec.decode(PlanCodec.encode(plan)))
        assertFalse(PlanRules.errors(plan.copy(stages = listOf(value.copy(stimulus = value.stimulus.copy(level = -1))))).isEmpty())
    }
}
