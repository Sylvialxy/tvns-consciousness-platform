package com.example.platform.plan

import com.example.platform.sj01.Sj01DeviceState
import com.example.platform.sj01.Sj01ModeValidation
import com.example.platform.sj01.StimulationRole
import com.example.platform.sj01.TherapyState

data class PlanPreparation(val configuration: List<String>, val devices: List<String>, val acquisition: List<String>) {
    val issues: List<String> get() = devices + configuration + acquisition
    val ready: Boolean get() = issues.isEmpty()
}

data class DevicePlanConflict(
    val role: StimulationRole, val planMode: Int, val deviceMode: Int,
    val planLevel: Int, val deviceLevel: Int
)

/** Explicit two-way synchronization at the execution boundary. */
object PlanDeviceSync {
    fun conflicts(plan: StimulationPlan, devices: List<Sj01DeviceState>): List<DevicePlanConflict> =
        plan.stages.mapNotNull { stage ->
            val value = stage.stimulus ?: return@mapNotNull null
            val device = devices.firstOrNull { it.role == value.role } ?: return@mapNotNull null
            val actual = device.status ?: return@mapNotNull null
            if (value.modeId != actual.modeId || value.level != actual.intensity)
                DevicePlanConflict(value.role, value.modeId, actual.modeId, value.level, actual.intensity)
            else null
        }.distinctBy { it.role }

    fun adoptDeviceState(plan: StimulationPlan, devices: List<Sj01DeviceState>): StimulationPlan =
        plan.copy(stages = plan.stages.map { stage ->
            val value = stage.stimulus ?: return@map stage
            val device = devices.firstOrNull { it.role == value.role }
            val actual = device?.status
            val mode = actual?.let { status -> device.modes.firstOrNull { it.id == status.modeId } }
            if (actual == null || mode == null) stage else stage.copy(stimulus = value.copy(
                modeId = actual.modeId, level = actual.intensity, waveform = mode.type,
                frequencyHz = mode.parameters["freq"] ?: value.frequencyHz,
                pulseWidthUs = (mode.parameters["pw"] ?: value.pulseWidthUs.toDouble()).toInt(),
                burstCycles = (mode.parameters["bn"] ?: value.burstCycles.toDouble()).toInt(),
                burstFrequencyHz = mode.parameters["bfreq"] ?: value.burstFrequencyHz,
                onSeconds = (mode.parameters["on"] ?: value.onSeconds * 1000000.0) / 1000000.0,
                offSeconds = (mode.parameters["off"] ?: value.offSeconds * 1000000.0) / 1000000.0
            ))
        })
}

/** Read-only preparation summary. Execution still performs fresh device readback before output. */
object PlanPreparationCheck {
    fun check(plan: StimulationPlan, devices: List<Sj01DeviceState>, ecgValid: Boolean = false, eegValid: Boolean = false): PlanPreparation {
        val deviceIssues = buildList {
            plan.requiredRoles.forEach { role ->
                val device = devices.firstOrNull { it.role == role }
                when {
                    device?.address == null -> add("缺少${role.label}设备：请连接对应设备，或改用与当前设备匹配的联调方案")
                    !device.ready || device.status == null -> add("${role.label}状态未知，请重连确认")
                    device.status.charging -> add("${role.label}正在充电，无法启动")
                }
            }
            devices.filter { it.address != null }.forEach { device ->
                if (device.role !in plan.requiredRoles && (!device.ready || device.status == null)) add("已绑定的${device.role.label}状态未知，请重连确认或待机后解除绑定")
                else if (device.ready && device.status?.state != TherapyState.IDLE) add("${device.role.label}尚未待机，请先停止设备")
            }
            plan.stages.filter { it.kind == StageKind.STIMULATION && it.stimulus != null }.forEachIndexed { _, stage ->
                val value = stage.stimulus!!
                val device = devices.firstOrNull { it.role == value.role && it.ready }
                if (device != null && value.modeId in 1..8) {
                    val mode = device.modes.firstOrNull { it.id == value.modeId }
                    if (mode == null) add("${value.role.label}的模式${value.modeId}待读取，请进入该步骤读取设备模式")
                    else {
                        if (plan.group != StudyGroup.CUSTOM && mode.flags and 1 != 0) add("${value.role.label}选择了SHAM模式，不能用于正式刺激步骤")
                        if (PlanRules.errors(StimulationPlan(name = "步骤", group = StudyGroup.CUSTOM, stages = listOf(stage))).isEmpty()) {
                            runCatching {
                                val exposed = value.parameters()
                                val fields = exposed.keys + setOf("flags", "settle", "dead", "stag", "hold", "uni")
                                val merged = mode.parameters.filterKeys { it in fields }.toMutableMap().apply {
                                    put("flags", mode.flags.toDouble()); putAll(exposed)
                                }
                                Sj01ModeValidation.validate(merged, stage.deviceDurationMinutes)
                            }.onFailure { add("${value.role.label}的参数与设备模式不兼容，请重新读取并核对") }
                        }
                    }
                }
            }
        }.distinct()
        val acquisition = buildList {
            if (plan.requireEcg && !ecgValid) add("已要求ECG，请连接腕带并开始有效采集；仅设备调试时可取消此项要求")
            if (plan.requireEeg && !eegValid) add("已要求EEG，请连接猫眼并开始有效采集；仅设备调试时可取消此项要求")
        }
        return PlanPreparation(PlanRules.errors(plan), deviceIssues, acquisition)
    }
}

/** Imports each ready device's own CURRENT mode and level. Never supplies a clinical duration or switches output. */
object DeviceTestDraft {
    fun create(devices: List<Sj01DeviceState>): StimulationPlan {
        val selected = devices.filter { it.address != null && it.ready && it.status?.state == TherapyState.IDLE }
            .distinctBy { it.role }
        require(selected.isNotEmpty()) { "请先连接并确认至少一台刺激设备待机" }
        val stages = selected.map { d ->
            val actual = d.status!!
            val mode = d.modes.firstOrNull { it.id == actual.modeId && it.type in 0..1 }
            val stimulus = if (mode == null) StageStimulus(role = d.role) else StageStimulus(
                role = d.role, modeId = mode.id, level = actual.intensity, waveform = mode.type,
                frequencyHz = mode.parameters["freq"] ?: 0.0, pulseWidthUs = (mode.parameters["pw"] ?: 0.0).toInt(),
                burstCycles = (mode.parameters["bn"] ?: 0.0).toInt(), burstFrequencyHz = mode.parameters["bfreq"] ?: 0.0,
                onSeconds = (mode.parameters["on"] ?: 0.0) / 1000000.0, offSeconds = (mode.parameters["off"] ?: 0.0) / 1000000.0)
            PlanStage(durationSeconds = 0, stimulus = stimulus)
        }
        return StimulationPlan(name = "设备联调：" + selected.joinToString("＋") { it.role.label.removeSuffix("神经") },
            group = StudyGroup.CUSTOM, stages = stages, requireEcg = false, requireEeg = false)
    }
}
