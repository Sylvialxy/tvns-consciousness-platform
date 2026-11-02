package com.example.platform.plan

import com.example.platform.sj01.Sj01ModeValidation
import com.example.platform.sj01.StimulationRole
import java.util.UUID
import kotlin.math.ceil

enum class StudyGroup(val label: String, val studyLabel: String) {
    MEDIAN_TRIGEMINAL("正中＋三叉组", "正式实验"), MEDIAN_ONLY("正中组", "正式实验"),
    CONTROL("对照组", "正式实验"), VAGUS_EXPLORATORY("迷走单靶点探索", "独立探索"),
    CUSTOM("自定义方案", "研发调试")
}
enum class StageKind(val label: String) { STIMULATION("刺激"), REST("休息"), BASELINE("基线监测") }
enum class ControlCondition(val label: String) { UNCONFIRMED("待确定"), RECORD_ONLY("仅记录 不下发设备刺激") }

data class StageStimulus(
    val role: StimulationRole = StimulationRole.MEDIAN,
    val modeId: Int = 0, val level: Int = -1, val waveform: Int = 0,
    val frequencyHz: Double = 0.0, val pulseWidthUs: Int = 0,
    val burstCycles: Int = 0, val burstFrequencyHz: Double = 0.0,
    val onSeconds: Double = 0.0, val offSeconds: Double = 0.0
) {
    fun parameters() = mapOf("type" to waveform.toDouble(), "freq" to frequencyHz,
        "pw" to pulseWidthUs.toDouble(), "bn" to if (waveform == 1) burstCycles.toDouble() else 0.0,
        "bfreq" to if (waveform == 1) burstFrequencyHz else 0.0,
        "on" to kotlin.math.round(onSeconds * 1000000.0), "off" to kotlin.math.round(offSeconds * 1000000.0))
}

/** Editable research starting points; clinician/research lead must confirm them. */
object StimulationDefaults {
    data class Reference(
        val durationMinutes: Int, val level: Int, val frequencyHz: Double,
        val pulseWidthUs: Int, val waveform: Int = 0, val burstCycles: Int = 0,
        val burstFrequencyHz: Double = 0.0, val onSeconds: Double = 0.0,
        val offSeconds: Double = 0.0
    )

    // Common research starting points; verify against the approved protocol and
    // each device's available mode table before execution.
    fun forRole(role: StimulationRole): Reference = when (role) {
        StimulationRole.MEDIAN -> Reference(30, 1, 20.0, 300)
        StimulationRole.TRIGEMINAL -> Reference(20, 1, 25.0, 200)
        StimulationRole.VAGUS -> Reference(30, 1, 25.0, 250, onSeconds = 30.0, offSeconds = 30.0)
    }

    fun stimulus(role: StimulationRole): StageStimulus {
        val value = forRole(role)
        return StageStimulus(role = role, level = value.level, waveform = value.waveform,
            frequencyHz = value.frequencyHz, pulseWidthUs = value.pulseWidthUs,
            burstCycles = value.burstCycles, burstFrequencyHz = value.burstFrequencyHz,
            onSeconds = value.onSeconds, offSeconds = value.offSeconds)
    }

    fun stage(role: StimulationRole): PlanStage = PlanStage(
        durationSeconds = forRole(role).durationMinutes * 60, stimulus = stimulus(role)
    )
}

data class PlanStage(val id: String = UUID.randomUUID().toString(), val name: String = "",
    val kind: StageKind = StageKind.STIMULATION, val durationSeconds: Int = 0,
    val stimulus: StageStimulus? = null) {
    val deviceDurationMinutes: Int get() = ceil(durationSeconds / 60.0).toInt()
    val label: String get() = if (kind == StageKind.STIMULATION) stimulus?.role?.label ?: "未选择靶点" else kind.label
}
data class StimulationPlan(val id: String = UUID.randomUUID().toString(), val revision: Int = 1,
    val name: String, val group: StudyGroup, val stages: List<PlanStage>,
    val controlCondition: ControlCondition = ControlCondition.UNCONFIRMED,
    val controlDescription: String = "", val requireEcg: Boolean = false, val requireEeg: Boolean = false,
    val notes: String = "", val updatedAtMs: Long = System.currentTimeMillis()) {
    val totalSeconds: Long get() = stages.sumOf { it.durationSeconds.toLong() }
    val stimulationSeconds: Long get() = stages.filter { it.kind == StageKind.STIMULATION }.sumOf { it.durationSeconds.toLong() }
    val requiredRoles: Set<StimulationRole> get() = stages.filter { it.kind == StageKind.STIMULATION }.mapNotNull { it.stimulus?.role }.toSet()
}

object PlanRules {
    fun errors(plan: StimulationPlan): List<String> = buildList {
        if (plan.name.isBlank()) add("请填写方案名称")
        if (plan.id.isBlank() || plan.revision < 1) add("方案标识或版本无效")
        if (plan.stages.isEmpty() || plan.stages.size > 50) add("方案应包含1～50个阶段")
        if (plan.stages.map { it.id }.toSet().size != plan.stages.size || plan.stages.any { it.id.isBlank() }) add("阶段标识重复或无效")
        if (plan.totalSeconds > 86400) add("总流程超过软件单次24小时上限")
        plan.stages.forEachIndexed { index, stage ->
            val prefix = "第${index + 1}阶段"
            if (stage.durationSeconds !in 1..86400) add("$prefix：请设置有效时长")
            if (stage.kind == StageKind.STIMULATION) {
                val value = stage.stimulus
                if (value == null) add("$prefix：缺少刺激配置")
                else {
                    if (stage.durationSeconds > 5940) add("$prefix：单个刺激阶段最长99分钟，可拆分阶段")
                    if (value.modeId !in 1..8) add("$prefix：请从设备读取并选择模式")
                    if (value.level !in 0..20) add("$prefix：请明确填写0～20档，0档仅计时不输出")
                    if (listOf(value.onSeconds, value.offSeconds).any { !it.isFinite() || kotlin.math.abs(it * 1000000 - kotlin.math.round(it * 1000000)) > 0.0001 }) add("$prefix：ON/OFF精度不能小于1微秒")
                    // Validate the waveform independently when the draft duration is not filled in.
                    // The explicit duration checks above still prevent execution of such a draft.
                    try { Sj01ModeValidation.validate(value.parameters(), stage.deviceDurationMinutes.coerceIn(1, 99)) }
                    catch (_: IllegalArgumentException) { add("$prefix：波形参数范围或组合时序无效") }
                }
            } else if (stage.stimulus != null) add("$prefix：非刺激阶段不能携带刺激命令")
        }
        val roles = plan.requiredRoles
        when (plan.group) {
            StudyGroup.MEDIAN_TRIGEMINAL -> if (roles != setOf(StimulationRole.MEDIAN, StimulationRole.TRIGEMINAL)) add("正中＋三叉方案应包含这两个靶点，不包含迷走")
            StudyGroup.MEDIAN_ONLY -> if (roles != setOf(StimulationRole.MEDIAN)) add("正中组仅配置正中神经刺激")
            StudyGroup.VAGUS_EXPLORATORY -> if (roles != setOf(StimulationRole.VAGUS)) add("迷走探索仅配置迷走神经刺激")
            StudyGroup.CONTROL -> {
                if (plan.stages.any { it.kind == StageKind.STIMULATION }) add("对照方案不能包含设备刺激阶段")
                if (plan.controlCondition != ControlCondition.RECORD_ONLY || plan.controlDescription.isBlank()) add("对照条件未确认，请补充仅记录条件说明后执行")
            }
            StudyGroup.CUSTOM -> Unit
        }
    }
    fun template(group: StudyGroup): StimulationPlan {
        fun stage(role: StimulationRole) = StimulationDefaults.stage(role)
        val stages = when (group) {
            StudyGroup.MEDIAN_TRIGEMINAL -> listOf(stage(StimulationRole.MEDIAN), stage(StimulationRole.TRIGEMINAL))
            StudyGroup.MEDIAN_ONLY -> listOf(stage(StimulationRole.MEDIAN))
            StudyGroup.VAGUS_EXPLORATORY -> listOf(stage(StimulationRole.VAGUS))
            StudyGroup.CONTROL -> listOf(PlanStage(kind = StageKind.BASELINE))
            StudyGroup.CUSTOM -> emptyList()
        }
        // Placement remains editable; defaults are editable research starting points.
        return StimulationPlan(name = group.label, group = group, stages = stages)
    }
}
