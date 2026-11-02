package com.example.platform.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.example.platform.ecg.EcgDataRepository
import com.example.platform.plan.*
import com.example.platform.sj01.Sj01ControlStyle
import com.example.platform.sj01.Sj01SessionControls
import com.example.platform.ui.widgets.CurrentView
import com.example.platform.ui.widgets.EcgView
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class PlanMonitorFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val activity = requireActivity() as MainActivity
        val manager = PlanExecutionManager.get(requireContext())
        val workspace = PlanUi.workspace(requireContext())
        val body = workspace.body
        PlanUi.header(body, "实验执行", "选择方案并确认开始；运行中可调档、暂停或中止。")
        val executionPage = PlanUi.column(requireContext())
        val signalsPage = PlanUi.column(requireContext())
        val manualPage = PlanUi.column(requireContext())
        val pages = listOf(executionPage, signalsPage, manualPage)
        PlanUi.tabs(body, listOf("执行控制", "生理信号", "手动调试"), pages)
        pages.forEach { body.addView(it, android.widget.LinearLayout.LayoutParams(-1, 0, 1f)) }
        val panes = PlanUi.columns(executionPage, 2)
        val setupPane = panes[0]
        val statusPane = panes[1]
        val footerHint = PlanUi.text(workspace.footer, "请核对开始前准备", 12f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        val actions = PlanUi.row(workspace.footer)
        val stop = PlanUi.button(actions, "中止并停止全部", Sj01ControlStyle.Tone.STOP) { manager.stop() }
        stop.contentDescription = "无论方案阶段如何均可中止并尝试停止所有刺激设备"
        val selection = PlanUi.card(setupPane)
        val planHeading = PlanUi.row(selection)
        PlanUi.text(planHeading, "本次执行方案", 17f, true).apply { layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f) }
        PlanUi.text(planHeading, "编辑方案", 13f, true).apply {
            setTextColor(PlanUi.primary); gravity = android.view.Gravity.CENTER
            minHeight = PlanUi.dp(context, 48); isFocusable = true
            layoutParams = android.widget.LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { activity.showPresetFragment() }
        }
        val saved = manager.plans.value
        val names = listOf("请选择已保存方案") + saved.map { "${it.group.studyLabel} · ${it.name} V${it.revision}" }
        val picker = PlanUi.spinner(selection, "执行方案", names, saved.indexOfFirst { it.id == manager.selected.value } + 1) { i ->
            if (i > 0 && !manager.active) manager.select(saved[i - 1].id)
        }
        val preview = PlanUi.text(selection, "")
        val readiness = PlanUi.note(selection, "").apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener {
                val issues = manager.selectedPlan?.let { manager.preparation(it).issues }
                AlertDialog.Builder(requireContext()).setTitle("开始前检查")
                    .setMessage(issues?.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "设备、步骤及采集要求已满足。")
                    .setPositiveButton("关闭", null).show()
            }
        }
        val identityBox = PlanUi.column(requireContext())
        val showIdentity = PlanUi.button(selection, "受试者编号与操作人员（可选）") {
            identityBox.visibility = View.VISIBLE
            (identityBox.parent as? ViewGroup)?.removeView(identityBox)
            AlertDialog.Builder(requireContext()).setTitle("本次执行信息").setView(identityBox)
                .setPositiveButton("完成", null).show()
        }
        identityBox.visibility = View.GONE
        val identity = if (resources.configuration.screenWidthDp >= 600) PlanUi.columns(identityBox, 2) else listOf(identityBox, identityBox)
        val subject = PlanUi.input(identity[0], "受试者编号（可选）")
        val operator = PlanUi.input(identity[1], "操作人员（可选）")
        fun showStartConfirmation(plan: StimulationPlan) {
            AlertDialog.Builder(requireContext()).setTitle(if (plan.group == StudyGroup.CUSTOM) "确认开始设备联调" else "确认执行方案")
                .setMessage("${plan.group.studyLabel} · ${plan.group.label}\n${plan.name} V${plan.revision}\n${plan.stages.size}阶段，预计 ${PlanUi.time(plan.totalSeconds)}\n" +
                    "单台输出，开始前已完成设备状态同步；阶段从运行确认后计时。\n" +
                    plan.stages.mapIndexed { index, stage -> "${index + 1} ${stage.label} ${PlanUi.time(stage.durationSeconds.toLong())}" + (stage.stimulus?.let { " · 模式${it.modeId} · ${it.level}档" + if (it.level == 0) "（不输出波形）" else "" } ?: "") }.joinToString("\n") + "\n" +
                    "ECG采集：${if (plan.requireEcg) "必需" else "可选"}，EEG采集：${if (plan.requireEeg) "必需" else "可选"}。未开启的原始采集不会自动开始。")
                .setPositiveButton("开始执行") { _, _ -> manager.start(subject.text.toString(), operator.text.toString()) }
                .setNegativeButton("取消", null).show()
        }
        fun refreshAndConfirm(plan: StimulationPlan) {
            viewLifecycleOwner.lifecycleScope.launch {
                if (!manager.devices.refreshState(plan.requiredRoles).await()) {
                    AlertDialog.Builder(requireContext()).setTitle("设备状态同步失败")
                        .setMessage(manager.devices.state.value.message + "\n请重连设备后再开始。")
                        .setPositiveButton("查看设备") { _, _ -> activity.showDeviceFragment() }.setNegativeButton("取消", null).show()
                    return@launch
                }
                val devices = manager.devices.state.value.devices
                val conflicts = PlanDeviceSync.conflicts(plan, devices)
                if (conflicts.isEmpty()) {
                    showStartConfirmation(plan)
                } else {
                    val detail = conflicts.joinToString("\n") { "${it.role.label}：方案模式${it.planMode} / ${it.planLevel}档；设备当前模式${it.deviceMode} / ${it.deviceLevel}档" }
                    AlertDialog.Builder(requireContext()).setTitle("发现设备与方案不一致")
                        .setMessage(detail + "\n\n请选择同步方向：")
                        .setPositiveButton("采用设备当前值") { _, _ ->
                            val synced = PlanDeviceSync.adoptDeviceState(plan, devices)
                            viewLifecycleOwner.lifecycleScope.launch {
                                if (manager.save(synced).await()) showStartConfirmation(manager.selectedPlan ?: synced)
                                else AlertDialog.Builder(requireContext()).setMessage(manager.message.value).setPositiveButton("确定", null).show()
                            }
                        }
                        .setNeutralButton("采用方案值下发") { _, _ -> showStartConfirmation(plan) }
                        .setNegativeButton("取消", null).show()
                }
            }
        }
        val start = PlanUi.button(actions, "确认并开始", Sj01ControlStyle.Tone.START) {
            val plan = manager.selectedPlan
            if (plan == null) AlertDialog.Builder(requireContext()).setMessage("请先配置并保存方案").setPositiveButton("确定", null).show()
            else {
                val check = manager.preparation(plan)
                val errors = check.issues
                if (errors.isNotEmpty()) AlertDialog.Builder(requireContext()).setTitle("开始前还需准备")
                    .setMessage(errors.joinToString("\n"))
                    .setPositiveButton(if (check.devices.isNotEmpty()) "连接设备" else "完善步骤") { _, _ ->
                        if (check.devices.isNotEmpty()) activity.showDeviceFragment() else activity.showPresetFragment()
                    }.setNegativeButton("继续查看", null).show()
                else refreshAndConfirm(plan)
            }
        }
        val actual = PlanUi.card(statusPane)
        val statusTitle = PlanUi.text(actual, "执行状态", 17f, true)
        val run = PlanUi.badge(actual, "未开始")
        val statusHint = PlanUi.text(actual, "请选择方案并完成执行前检查。", 13f).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { AlertDialog.Builder(requireContext()).setTitle("执行提示").setMessage(text).setPositiveButton("关闭", null).show() }
        }
        val elapsed = PlanUi.text(actual, "0:00", 36f, true).apply { typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL) }
        val elapsedHint = PlanUi.text(actual, "阶段计时 · 等待开始", 12f)
        val current = PlanUi.text(actual, "")
        val timeline = PlanUi.text(actual, "", 13f).apply { visibility = View.GONE }
        PlanUi.button(actions, "全部步骤") {
            val plan = manager.session.value.plan ?: manager.selectedPlan
            AlertDialog.Builder(requireContext()).setTitle("执行步骤")
                .setItems(plan?.stages?.mapIndexed { i, stage -> "${i + 1}  ${stage.label} · ${PlanUi.time(stage.durationSeconds.toLong())}" }?.toTypedArray() ?: emptyArray()) { _, _ -> }
                .setPositiveButton("关闭", null).show()
        }
        val pause = PlanUi.button(actions, "暂停方案", Sj01ControlStyle.Tone.PRIMARY) {
            val paused = manager.session.value.state.phase == RunPhase.PAUSED
            if (paused) AlertDialog.Builder(requireContext()).setMessage("核对实际设备、档位及采集状态后恢复当前阶段？")
                .setPositiveButton("恢复") { _, _ -> manager.pause(false) }.setNegativeButton("取消", null).show()
            else manager.pause(true)
        }
        val liveAdjust = PlanUi.card(setupPane)
        PlanUi.text(liveAdjust, "运行中安全调档", 17f, true)
        val liveAdjustHint = PlanUi.note(liveAdjust, "仅调整当前阶段目标设备，每次变更后会回读确认并记录。")
        val intensity = CurrentView(requireContext())
        liveAdjust.addView(intensity)
        val signals = PlanUi.card(signalsPage)
        PlanUi.text(signals, "生理信号监测", 17f, true)
        val metrics = PlanUi.note(signals, "等待有效 ECG / HRV 数据")
        val waveform = EcgView(requireContext()).apply {
            setSampleRate(250)
            layoutParams = android.widget.LinearLayout.LayoutParams(-1, PlanUi.dp(context, if (resources.configuration.screenHeightDp < 800) 110 else 180))
        }
        signals.addView(waveform)
        PlanUi.text(signals, "HRV仅用于监测和记录，不触发参数或靶点改变。猫眼原始EEG独立保存；文件关联不表示硬件同步。", 13f)
        PlanUi.button(signals, "管理信号采集设备") { activity.showDeviceFragment() }
        val manual = PlanUi.card(manualPage)
        PlanUi.text(manual, "手动调试 · 中止方案后可用", 17f, true)
        val controls = android.widget.LinearLayout(requireContext()).apply {
            orientation = android.widget.LinearLayout.VERTICAL; visibility = View.GONE; manual.addView(this)
        }
        val expand = PlanUi.button(manual, "展开手动调试") {
            if (!manager.active) controls.visibility = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        expand.visibility = View.GONE
        // Bind after onViewCreated, where viewLifecycleOwner is available.
        workspace.root.tag = arrayOf(manager, picker, preview, start, run, current, timeline, pause, metrics, waveform, controls, expand, subject, operator, statusHint, elapsed, elapsedHint, selection.parent, statusTitle, readiness, footerHint, intensity, liveAdjustHint)
        return workspace.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val refs = view.tag as Array<*>
        val manager = refs[0] as PlanExecutionManager
        val picker = refs[1] as android.widget.Spinner
        val preview = refs[2] as android.widget.TextView
        val start = refs[3] as com.google.android.material.button.MaterialButton
        val run = refs[4] as android.widget.TextView
        val current = refs[5] as android.widget.TextView
        val timeline = refs[6] as android.widget.TextView
        val pause = refs[7] as com.google.android.material.button.MaterialButton
        val metrics = refs[8] as android.widget.TextView
        val waveform = refs[9] as EcgView
        val manualBox = refs[10] as android.widget.LinearLayout
        val expand = refs[11] as com.google.android.material.button.MaterialButton
        val intensity = refs[21] as CurrentView
        val liveAdjustHint = refs[22] as android.widget.TextView
        val controls = Sj01SessionControls(requireContext())
        manualBox.addView(controls); controls.bind(viewLifecycleOwner, requireActivity() as MainActivity)
        intensity.onIntensityChangeListener = { manager.adjustIntensity(it.toInt()) }
        fun render() {
            val plan = manager.selectedPlan
            val session = manager.session.value
            val state = session.state
            preview.text = plan?.let { "${it.stages.size} 个步骤 · 总时长 ${PlanUi.time(it.totalSeconds)}" } ?: "请先到刺激方案页保存草稿并选择方案"
            val check = plan?.let { manager.preparation(it) }
            (refs[19] as android.widget.TextView).text = if (plan == null) "尚未选择方案，请先到方案页配置并保存。" else
                "设备：${check!!.devices.firstOrNull() ?: if (plan.requiredRoles.isEmpty()) "本方案不含刺激步骤" else "对应设备已就绪，启动时还会回读确认"}\n" +
                "步骤：${if (check.configuration.isEmpty()) "配置完整" else "参数未完成，请返回方案页设置"}\n" +
                if (!plan.requireEcg && !plan.requireEeg) "采集：未要求ECG/EEG，无需连接采集设备。"
                else check.acquisition.firstOrNull() ?: "采集：已满足方案勾选的采集要求。"
            (refs[20] as android.widget.TextView).text = if (manager.active) "正在执行 · 单台输出 · 可随时中止" else
                check?.issues?.firstOrNull() ?: if (plan == null) "先配置并保存方案" else "准备完成，点击“确认并开始”后核对开始"
            (refs[17] as View).visibility = if (manager.active) View.GONE else View.VISIBLE
            (refs[18] as android.widget.TextView).text = session.plan?.let { "${it.name} · V${it.revision}" } ?: "执行状态"
            picker.isEnabled = !manager.active
            start.isEnabled = !manager.active && !manager.recordingInProgress && plan != null && !manager.devices.state.value.busy
            start.visibility = if (manager.active) View.GONE else View.VISIBLE
            (refs[12] as View).isEnabled = !manager.active; (refs[13] as View).isEnabled = !manager.active
            run.text = state.phase.label
            val statusColor = when (state.phase) {
                RunPhase.FAULTED -> android.graphics.Color.parseColor("#B93F48")
                RunPhase.PAUSED, RunPhase.ABORTED -> android.graphics.Color.parseColor("#9A681B")
                RunPhase.RUNNING, RunPhase.COMPLETED -> android.graphics.Color.parseColor("#15765D")
                else -> PlanUi.muted
            }
            run.setTextColor(statusColor)
            run.background = PlanUi.surface(requireContext(), android.graphics.Color.argb(18, android.graphics.Color.red(statusColor), android.graphics.Color.green(statusColor), android.graphics.Color.blue(statusColor)), 6)
            (refs[14] as android.widget.TextView).text = if (state.phase == RunPhase.IDLE) manager.message.value else state.message
            val executing = session.plan
            val stage = executing?.stages?.getOrNull(state.stageIndex)
            val deviceState = manager.devices.state.value
            val selected = deviceState.devices.firstOrNull { it.role == stage?.stimulus?.role } ?: deviceState.selected
            val actualStatus = if (deviceState.devices.none { it.address != null }) "刺激设备：尚未绑定\n"
                else if (stage != null && stage.kind != StageKind.STIMULATION) "本阶段无刺激目标；设备状态：" +
                    deviceState.devices.filter { it.address != null }.joinToString("；") { "${it.role.label} ${it.status?.state?.label ?: "未知"}" } + "\n"
                else "${selected.role.label} · ${selected.status?.state?.label ?: "未知"} · 模式 ${selected.status?.modeId ?: "--"} · ${selected.status?.intensity ?: "--"}档\n" +
                    "设备倒计时 ${selected.status?.remainingSeconds?.let { PlanUi.time(it.toLong()) } ?: "--"}\n"
            (refs[15] as android.widget.TextView).text = PlanUi.time(state.stageElapsedMs / 1000)
            (refs[16] as android.widget.TextView).text = (stage?.let { "当前阶段 ${state.stageIndex + 1}/${executing.stages.size} · ${it.name.ifBlank { it.label }} · 计划 ${PlanUi.time(it.durationSeconds.toLong())}" } ?: "阶段计时 · 等待开始") +
                "\n流程累计 ${PlanUi.time(state.totalElapsedMs / 1000)}"
            current.text = actualStatus.trimEnd()
            val shown = if (manager.active || state.stageIndex >= 0) executing else plan
            val from = if (manager.active) state.stageIndex.coerceAtLeast(0) else 0
            timeline.text = shown?.stages?.drop(from)?.take(2)?.mapIndexed { offset, step ->
                "${from + offset + 1}  ${step.name.ifBlank { step.label }} · ${PlanUi.time(step.durationSeconds.toLong())}"
            }?.joinToString("\n") ?: "尚未选择步骤"
            pause.visibility = if (manager.active) View.VISIBLE else View.GONE
            pause.isEnabled = state.phase == RunPhase.RUNNING || state.phase == RunPhase.PAUSED
            pause.text = if (state.phase == RunPhase.PAUSED) "恢复当前阶段" else "暂停当前阶段"
            expand.isEnabled = !manager.active
            manualBox.visibility = if (manager.active) View.GONE else View.VISIBLE
            val canAdjust = manager.active && (state.phase == RunPhase.RUNNING || state.phase == RunPhase.PAUSED) &&
                stage?.kind == StageKind.STIMULATION && selected.ready && !manager.devices.state.value.busy
            (intensity.parent.parent as View).visibility = if (manager.active) View.VISIBLE else View.GONE
            intensity.isEnabled = canAdjust
            liveAdjustHint.text = if (canAdjust) "当前目标：${selected.role.label} · 每次调整一档，设备回读确认后生效。" else
                "仅在刺激阶段运行或暂停时可调；休息/基线阶段及启动准备阶段不可调。"
            selected.status?.let { intensity.setIntensity(it.intensity.toFloat()) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { manager.session.collect { render() } }
                launch { manager.selected.collect { render() } }
                launch { manager.message.collect { render() } }
                launch { manager.recording.collect { render() } }
                launch { manager.devices.state.collect { render() } }
                launch {
                    while (isActive) {
                        render()
                        val m = EcgDataRepository.instance.metricsFlow.value
                        val fresh = AcquisitionRegistry.lastEcgFrameAt > 0 &&
                            android.os.SystemClock.elapsedRealtime() - AcquisitionRegistry.lastEcgFrameAt in 0..5000 &&
                            System.currentTimeMillis() - m.computedAtMs in 0..5000
                        metrics.text = if (fresh) "心率 ${m.heartRate.takeIf { it > 0 }?.toInt() ?: "--"} bpm · RMSSD ${m.rmssd.takeIf { it > 0 }?.let { "%.2f".format(it) } ?: "--"} ms\n" +
                            "LF/HF ${m.lfHfRatio.takeIf { it > 0 }?.let { "%.2f".format(it) } ?: "--"} · ECG ${if (AcquisitionRegistry.ecgRecording) "记录中" else "未记录"}"
                        else "等待有效 ECG / HRV 数据（无数据或数据已过期）\nECG ${if (AcquisitionRegistry.ecgRecording) "记录中" else "未记录"}"
                        delay(1000)
                    }
                }
                launch { EcgDataRepository.instance.waveformFlow.collect { waveform.addDataList(it.toList()) } }
            }
        }
    }
}
