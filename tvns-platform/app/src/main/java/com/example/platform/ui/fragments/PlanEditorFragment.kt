package com.example.platform.ui.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.example.platform.plan.*
import com.example.platform.sj01.Sj01ControlStyle
import com.example.platform.sj01.StimulationRole
import com.example.platform.sj01.TherapyState
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

class PlanEditorFragment : Fragment() {
    private lateinit var manager: PlanExecutionManager
    private lateinit var body: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var preparation: TextView
    private lateinit var footerHint: TextView
    private var draft = PlanRules.template(StudyGroup.MEDIAN_TRIGEMINAL)
    private var name: TextInputEditText? = null
    private var notes: TextInputEditText? = null
    private var ecg: CheckBox? = null
    private var eeg: CheckBox? = null
    private var control: CheckBox? = null
    private var controlText: TextInputEditText? = null
    private var saving = false
    private var stagePage = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        manager = PlanExecutionManager.get(requireContext())
        draft = state?.getString("draft")?.let { runCatching { PlanCodec.decode(it) }.getOrNull() }
            ?: manager.selectedPlan ?: draft
        stagePage = state?.getInt("stagePage") ?: 0
        val workspace = PlanUi.workspace(requireContext())
        body = workspace.body; footer = workspace.footer
        render(); return workspace.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { manager.devices.state.collect { refreshPreparation() } }
                launch { while (isActive) { refreshPreparation(); delay(1000) } }
            }
        }
        if (savedInstanceState == null && arguments?.getBoolean("deviceTest") == true) confirmDeviceTest()
    }
    override fun onSaveInstanceState(out: Bundle) {
        out.putString("draft", PlanCodec.encode(capture()))
        out.putInt("stagePage", stagePage)
        super.onSaveInstanceState(out)
    }
    private fun capture() = draft.copy(name = name?.text?.toString() ?: draft.name,
        notes = notes?.text?.toString() ?: draft.notes,
        requireEcg = ecg?.isChecked ?: draft.requireEcg, requireEeg = eeg?.isChecked ?: draft.requireEeg,
        controlCondition = if (draft.group == StudyGroup.CONTROL && control != null)
            if (control!!.isChecked) ControlCondition.RECORD_ONLY else ControlCondition.UNCONFIRMED else draft.controlCondition,
        controlDescription = controlText?.text?.toString() ?: draft.controlDescription)

    private fun replaceDraft(next: StimulationPlan, message: String) {
        AlertDialog.Builder(requireContext()).setTitle("新建方案").setMessage(message + "\n当前未保存编辑将被替换，已保存方案保留。")
            .setPositiveButton("创建草稿") { _, _ -> draft = next; stagePage = 0; render() }
            .setNegativeButton("取消", null).show()
    }
    private fun confirmDeviceTest() {
        if (manager.active || saving) return
        val ready = manager.devices.state.value.devices.filter { it.address != null && it.ready && it.status?.state == TherapyState.IDLE }
        if (ready.isEmpty()) {
            AlertDialog.Builder(requireContext()).setMessage("请先连接至少一台刺激设备并确认待机。无需连接腕带或猫眼。")
                .setPositiveButton("连接刺激设备") { _, _ -> (requireActivity() as MainActivity).showDeviceFragment() }
                .setNegativeButton("取消", null).show(); return
        }
        val preview = DeviceTestDraft.create(ready)
        replaceDraft(preview, "使用 ${ready.joinToString("、") { it.role.label }} 创建自由组合的设备联调方案。\n" +
            "导入各设备自己的当前模式和档位；请逐步填写时长并核对。默认不要求ECG/EEG，不会启动刺激。")
    }
    private fun chooseResearchGroup() {
        val groups = StudyGroup.values().filter { it != StudyGroup.CUSTOM }
        AlertDialog.Builder(requireContext()).setTitle("选择研究方案")
            .setItems(groups.map { "${it.studyLabel} · ${it.label}" }.toTypedArray()) { _, i ->
                replaceDraft(PlanRules.template(groups[i]), "新建 ${groups[i].label}。参数按研究方案填写，设备不会自动启动。")
            }.show()
    }
    private fun openSaved() {
        val plans = manager.plans.value
        if (plans.isEmpty()) { Toast.makeText(requireContext(), "还没有已保存方案", Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(requireContext()).setTitle("打开已保存方案")
            .setItems(plans.map { "${it.name} · V${it.revision}" }.toTypedArray()) { _, i ->
                AlertDialog.Builder(requireContext()).setMessage("打开此方案？当前未保存编辑将被替换。")
                    .setPositiveButton("打开") { _, _ -> draft = plans[i]; stagePage = 0; manager.select(draft.id); render() }
                    .setNegativeButton("取消", null).show()
            }.show()
    }
    private fun render() {
        body.removeAllViews(); footer.removeAllViews()
        name = null; notes = null; ecg = null; eeg = null; control = null; controlText = null
        PlanUi.header(body, "刺激方案配置", "选择用途 → 设置刺激步骤 → 保存并进入执行", "开始前准备")
        if (manager.active) {
            PlanUi.note(body, "当前方案正在执行，请先返回监测页结束方案。")
            PlanUi.button(body, "返回执行监测", Sj01ControlStyle.Tone.PRIMARY) { (requireActivity() as MainActivity).showExecutionFragment() }
            return
        }
        val panes = PlanUi.columns(body, 2)
        val overview = panes[0]
        val steps = panes[1]
        val purpose = PlanUi.card(overview)
        val purposeHeading = PlanUi.row(purpose)
        PlanUi.text(purposeHeading, "1  选择用途", 17f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        PlanUi.text(purposeHeading, "打开方案", 13f, true).apply {
            setTextColor(PlanUi.primary); gravity = android.view.Gravity.CENTER
            minHeight = PlanUi.dp(context, 48); isFocusable = true
            setPadding(PlanUi.dp(context, 12), 0, PlanUi.dp(context, 12), 0)
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { openSaved() }; contentDescription = "打开已保存方案"
        }
        val choices = PlanUi.row(purpose)
        PlanUi.button(choices, "设备联调", if (draft.group == StudyGroup.CUSTOM) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY) {
            confirmDeviceTest()
        }
        PlanUi.button(choices, "研究方案", if (draft.group != StudyGroup.CUSTOM) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY) { chooseResearchGroup() }
        PlanUi.text(purpose, draft.name, 15f, true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        preparation = PlanUi.note(purpose, "").apply {
            setOnClickListener { (requireActivity() as MainActivity).showDeviceFragment() }
            contentDescription = "查看设备连接"
        }

        PlanUi.text(steps, "执行步骤 · 按编号依次进行", 17f, true)
        val pageSize = if (resources.configuration.screenHeightDp >= 800) 4 else 2
        PlanUi.pager(steps, draft.stages.size, pageSize, stagePage, { stagePage = it }) { list, indices ->
        indices.forEach { index ->
            val stage = draft.stages[index]
            val box = PlanUi.card(list)
            val heading = PlanUi.row(box)
            PlanUi.badge(heading, "%02d".format(index + 1))
            PlanUi.text(heading, stage.name.ifBlank { stage.label }, 16f, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            PlanUi.badge(heading, if (stage.durationSeconds > 0) PlanUi.time(stage.durationSeconds.toLong()) else "时长待填", PlanUi.muted)
            val value = stage.stimulus
            PlanUi.text(box, value?.let {
                "${if (it.modeId in 1..8) "模式${it.modeId}" else "模式待读取"} · ${if (it.level < 0) "档位待填" else if (it.level == 0) "0档（不输出）" else "${it.level}档"} · " +
                    if (it.frequencyHz > 0 && it.pulseWidthUs > 0) "${it.frequencyHz} Hz / ${it.pulseWidthUs} μs · ${if (it.waveform == 1) "Burst" else "Tonic"}" else "先读取目标设备的模式参数"
            } ?: "非刺激步骤 · ${stage.kind.label}", 13f)
            val actions = PlanUi.row(box)
            PlanUi.button(actions, "设置", Sj01ControlStyle.Tone.PRIMARY) { draft = capture(); editStage(index, draft.stages[index]) }
            val more = PlanUi.button(actions, "顺序 / 更多") {}
            more.setOnClickListener {
                PopupMenu(requireContext(), more).apply {
                    menu.add("上移").isEnabled = index > 0
                    menu.add("下移").isEnabled = index < draft.stages.lastIndex
                    menu.add("复制"); menu.add("删除")
                    setOnMenuItemClickListener { item ->
                        when (item.title.toString()) {
                            "上移" -> move(index, -1)
                            "下移" -> move(index, 1)
                            else -> {
                                draft = capture(); val stages = draft.stages.toMutableList()
                                if (item.title == "复制") stages.add(index + 1, stage.copy(id = UUID.randomUUID().toString())) else stages.removeAt(index)
                                draft = draft.copy(stages = stages); render()
                            }
                        }; true
                    }; show()
                }
            }
        }
        }
        PlanUi.button(steps, "＋ 添加步骤或休息") {
            draft = capture()
            val kinds = if (draft.group == StudyGroup.CONTROL) listOf(StageKind.REST, StageKind.BASELINE) else StageKind.values().toList()
            AlertDialog.Builder(requireContext()).setItems(kinds.map { it.label }.toTypedArray()) { _, i ->
                val kind = kinds[i]
                editStage(null, PlanStage(kind = kind, stimulus = if (kind == StageKind.STIMULATION)
                    StimulationDefaults.stimulus(allowedRoles().first()) else null))
            }.show()
        }
        PlanUi.text(overview, "${draft.stages.size} 个步骤 · 总时长 ${PlanUi.time(draft.totalSeconds)}", 14f, true)
        PlanUi.note(overview, "${if (draft.requireEcg || draft.requireEeg) "采集要求：" + listOfNotNull("ECG".takeIf { draft.requireEcg }, "EEG".takeIf { draft.requireEeg }).joinToString(" / ") else "ECG / EEG 可选，无采集设备也可执行"}\n单台输出；切换靶点前先停止当前设备。")
        PlanUi.button(overview, "方案名称、采集与备注") { editOptions() }
        footerHint = PlanUi.text(footer, "", 12f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        val actions = PlanUi.row(footer)
        PlanUi.button(actions, "保存草稿") { save(false) }
        PlanUi.button(actions, "保存并进入执行", Sj01ControlStyle.Tone.PRIMARY) { save(true) }
        refreshPreparation()
    }
    private fun editOptions() {
        draft = capture()
        val (scroll, content) = PlanUi.screen(requireContext())
        name = PlanUi.input(content, "方案名称", draft.name)
        notes = PlanUi.input(content, "备注 / 研究依据", draft.notes)
        fun checkbox(label: String, checked: Boolean) = CheckBox(requireContext()).apply {
            text = label; setTextColor(PlanUi.ink); isChecked = checked; textSize = 14f
            content.addView(this)
        }
        ecg = checkbox("执行时必须连接并采集 ECG", draft.requireEcg)
        eeg = checkbox("执行时必须连接并采集 EEG", draft.requireEeg)
        PlanUi.text(content, "不勾选时，采集设备不影响刺激方案开始。", 13f)
        if (draft.group == StudyGroup.CONTROL) {
            control = checkbox("确认对照仅记录，不下发刺激", draft.controlCondition == ControlCondition.RECORD_ONLY)
            controlText = PlanUi.input(content, "对照条件说明", draft.controlDescription)
        }
        val dialog = AlertDialog.Builder(requireContext()).setTitle("方案信息")
            .setView(scroll).setPositiveButton("保存设置") { _, _ -> draft = capture() }
            .setNegativeButton("取消", null).create()
        dialog.setOnDismissListener {
            name = null; notes = null; ecg = null; eeg = null; control = null; controlText = null
            render()
        }
        dialog.show()
    }
    private fun pendingStages(plan: StimulationPlan) = plan.stages.indices.filter { i ->
        PlanRules.errors(StimulationPlan(name = "步骤", group = StudyGroup.CUSTOM, stages = listOf(plan.stages[i]))).isNotEmpty()
    }
    private fun refreshPreparation() {
        if (manager.active || !::preparation.isInitialized || !::footerHint.isInitialized) return
        val plan = capture()
        val report = manager.preparation(plan)
        val connected = manager.devices.state.value.devices.filter { it.ready }
        val deviceLine = if (connected.isEmpty()) "设备：暂无已就绪的刺激设备" else "设备：${connected.joinToString("、") { it.role.label }}"
        val pending = pendingStages(plan)
        val next = when {
            report.devices.isNotEmpty() -> report.devices.first()
            pending.isNotEmpty() -> "还有${pending.size}步未完成，先设置第${pending.first() + 1}步的模式、档位或时长。"
            report.configuration.isNotEmpty() -> report.configuration.first()
            report.acquisition.isNotEmpty() -> report.acquisition.first()
            else -> "准备完成，保存后进入执行页确认开始。"
        }
        val text = "$deviceLine\n点击查看设备连接"
        if (preparation.text.toString() != text) preparation.text = text
        val hint = if (saving) "正在保存…" else if (report.ready) "准备完成 · 下一步确认开始" else next
        if (footerHint.text.toString() != hint) footerHint.text = hint
    }
    private fun save(goNext: Boolean) {
        if (saving || manager.active) return
        draft = capture()
        val report = manager.preparation(draft)
        if (goNext && !report.ready) {
            val builder = AlertDialog.Builder(requireContext()).setTitle("开始前还需准备")
                .setMessage(report.issues.distinct().joinToString("\n")).setNegativeButton("继续编辑", null)
            when {
                report.devices.isNotEmpty() -> builder.setPositiveButton("查看设备") { _, _ -> (requireActivity() as MainActivity).showDeviceFragment() }
                pendingStages(draft).isNotEmpty() -> {
                    val index = pendingStages(draft).first()
                    builder.setPositiveButton("设置第${index + 1}步") { _, _ -> editStage(index, draft.stages[index]) }
                }
                else -> builder.setPositiveButton("查看可选设置") { _, _ -> editOptions() }
            }
            builder.show(); return
        }
        saving = true; refreshPreparation()
        for (i in 0 until footer.childCount) {
            val child = footer.getChildAt(i)
            child.isEnabled = false
            if (child is ViewGroup) for (j in 0 until child.childCount) child.getChildAt(j).isEnabled = false
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = manager.save(draft).await()
            saving = false
            if (saved) {
                draft = manager.selectedPlan!!
                if (goNext) (requireActivity() as MainActivity).showExecutionFragment() else {
                    render(); Toast.makeText(requireContext(), "草稿已保存 V${draft.revision}", Toast.LENGTH_SHORT).show()
                }
            } else {
                render(); AlertDialog.Builder(requireContext()).setMessage(manager.message.value).setPositiveButton("确定", null).show()
            }
        }
    }
    private fun allowedRoles(): List<StimulationRole> = when (draft.group) {
        StudyGroup.MEDIAN_TRIGEMINAL -> listOf(StimulationRole.MEDIAN, StimulationRole.TRIGEMINAL)
        StudyGroup.MEDIAN_ONLY -> listOf(StimulationRole.MEDIAN)
        StudyGroup.VAGUS_EXPLORATORY -> listOf(StimulationRole.VAGUS)
        else -> StimulationRole.values().toList()
    }
    private fun move(index: Int, delta: Int) {
        draft = capture(); val list = draft.stages.toMutableList()
        val value = list.removeAt(index); list.add(index + delta, value)
        draft = draft.copy(stages = list); render()
    }
    private fun editStage(index: Int?, stage: PlanStage) {
        val (scroll, form) = PlanUi.screen(requireContext())
        PlanUi.text(form, if (stage.kind == StageKind.STIMULATION)
            "已填入研究起始参考值；点击读取后会把设备当前模式、档位和波形参数同步到本步骤。不会自动启动刺激。"
            else "填写本步骤时长；不会启动刺激设备。", 13f)
        var role = stage.stimulus?.role ?: allowedRoles().first()
        val initial = stage.stimulus ?: StimulationDefaults.stimulus(role)
        var waveform = initial.waveform
        var modeId = initial.modeId
        var level: TextInputEditText? = null
        var modeText: TextView? = null
        var waveSelector: Spinner? = null
        var frequency: TextInputEditText? = null
        var width: TextInputEditText? = null
        var cycles: TextInputEditText? = null
        var burst: TextInputEditText? = null
        var on: TextInputEditText? = null
        var off: TextInputEditText? = null
        var burstBox: LinearLayout? = null
        var import: com.google.android.material.button.MaterialButton? = null
        if (stage.kind == StageKind.STIMULATION) {
            val roles = allowedRoles()
            PlanUi.spinner(form, "刺激靶点", roles.map { it.label }, roles.indexOf(role).coerceAtLeast(0)) { i ->
                if (role != roles[i]) {
                    role = roles[i]; modeId = 0; level?.setText("")
                    modeText?.text = "目标已更换，请重新读取设备模式并核对档位。"
                }
            }
            modeText = PlanUi.note(form, if (modeId in 1..8)
                "已选模式 $modeId · ${initial.frequencyHz} Hz / ${initial.pulseWidthUs} μs · ${if (waveform == 1) "Burst" else "Tonic"}"
                else "尚未读取模式。请连接对应靶点设备后点击下方按钮。")
            import = PlanUi.button(form, "读取并同步设备模式、档位", Sj01ControlStyle.Tone.PRIMARY) {}
        }
        val basic = if (stage.kind == StageKind.STIMULATION) PlanUi.columns(form, 2) else listOf(form, form)
        val initialMinutes = stage.durationSeconds.takeIf { it > 0 }?.let { (it + 59) / 60 }
        val duration = PlanUi.input(basic[0], "本步骤时长（分钟）", initialMinutes?.toString() ?: "", true)
        if (stage.kind == StageKind.STIMULATION) {
            level = PlanUi.input(basic[1], "启动档位 0～20", initial.level.takeIf { it >= 0 }?.toString() ?: "", true)
            PlanUi.text(form, "默认值仅作研究起始参考，须按批准方案核对；0档不输出波形，档位不换算为mA。", 12f)
        }
        val advanced = PlanUi.column(requireContext())
        var expanded = false
        val expand = PlanUi.button(form, "展开高级参数与步骤名称") {}
        form.addView(advanced); advanced.visibility = View.GONE
        expand.setOnClickListener {
            expanded = !expanded; advanced.visibility = if (expanded) View.VISIBLE else View.GONE
            expand.text = if (expanded) "收起高级设置" else "展开高级参数与步骤名称"
        }
        val stageName = PlanUi.input(advanced, "步骤名称（可选）", stage.name)
        if (stage.kind == StageKind.STIMULATION) {
            waveSelector = PlanUi.spinner(advanced, "波形类型", listOf("Tonic 矩形波", "Burst 簇状波"), waveform) {
                waveform = it; burstBox?.visibility = if (it == 1) View.VISIBLE else View.GONE
            }
            val carrier = PlanUi.columns(advanced, 2)
            frequency = PlanUi.input(carrier[0], "载波频率 Hz", initial.frequencyHz.takeIf { it > 0 }?.toString() ?: "", true)
            width = PlanUi.input(carrier[1], "每相脉宽 μs", initial.pulseWidthUs.takeIf { it > 0 }?.toString() ?: "", true)
            burstBox = PlanUi.column(requireContext()).also {
                advanced.addView(it); it.visibility = if (waveform == 1) View.VISIBLE else View.GONE
            }
            val cluster = PlanUi.columns(requireNotNull(burstBox), 2)
            cycles = PlanUi.input(cluster[0], "每簇完整周期数", initial.burstCycles.toString(), true)
            burst = PlanUi.input(cluster[1], "簇频率 Hz", initial.burstFrequencyHz.toString(), true)
            val rhythm = PlanUi.columns(advanced, 2)
            on = PlanUi.input(rhythm[0], "波形 ON 秒", initial.onSeconds.toString(), true)
            off = PlanUi.input(rhythm[1], "波形 OFF 秒", initial.offSeconds.toString(), true)
            PlanUi.text(advanced, "ON为0表示连续；步骤间休息应单独添加。", 12f)
            import!!.setOnClickListener {
                val requested = role
                viewLifecycleOwner.lifecycleScope.launch {
                    if (!manager.devices.refreshModes(requested).await()) {
                        Toast.makeText(requireContext(), manager.devices.state.value.message, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    if (role != requested) return@launch
                    val device = manager.devices.state.value.devices.first { it.role == requested }
                    val modes = device.modes.filter { it.type in 0..1 && (draft.group == StudyGroup.CUSTOM || it.flags and 1 == 0) }
                    if (modes.isEmpty()) {
                        Toast.makeText(requireContext(), "此设备没有适用于当前用途的模式，请核对设备模式表", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    AlertDialog.Builder(requireContext()).setTitle("${requested.label} · 选择设备模式")
                        .setItems(modes.map { it.label + if (it.id == device.status?.modeId) "（设备当前）" else "" }.toTypedArray()) { _, i ->
                            val latest = manager.devices.state.value.devices.first { it.role == requested }
                            if (role != requested || !latest.ready || latest.address != device.address) {
                                Toast.makeText(requireContext(), "目标设备已改变，请重新读取", Toast.LENGTH_LONG).show()
                            } else {
                                val mode = modes[i]; modeId = mode.id; waveform = mode.type
                                waveSelector?.setSelection(mode.type)
                                frequency?.setText((mode.parameters["freq"] ?: 0.0).toString())
                                width?.setText((mode.parameters["pw"] ?: 0.0).toInt().toString())
                                cycles?.setText((mode.parameters["bn"] ?: 0.0).toInt().toString())
                                burst?.setText((mode.parameters["bfreq"] ?: 0.0).toString())
                                on?.setText(((mode.parameters["on"] ?: 0.0) / 1000000).toString())
                                off?.setText(((mode.parameters["off"] ?: 0.0) / 1000000).toString())
                                // Device state is authoritative during configuration:
                                // always import its current level, even when the draft
                                // already contains a reference default.
                                level?.setText(latest.status?.intensity?.toString().orEmpty())
                                modeText?.text = "${mode.label}\n${mode.parameters["freq"] ?: 0.0} Hz / ${(mode.parameters["pw"] ?: 0.0).toInt()} μs\n已同步设备当前模式与档位，请核对时长；尚未下发刺激。"
                            }
                        }.setNegativeButton("取消", null).show()
                }
            }
        }
        val title = if (index == null) "添加${stage.kind.label}步骤" else "第${index + 1}步 · ${stage.label}"
        val dialog = AlertDialog.Builder(requireContext()).setTitle(title)
            .setView(scroll).setNegativeButton("取消", null).setPositiveButton("完成步骤设置", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                fun integer(edit: TextInputEditText?, label: String): Int {
                    val text = edit?.text?.toString().orEmpty()
                    return if (text.isBlank()) 0 else text.toIntOrNull() ?: error("$label 需要整数")
                }
                fun decimal(edit: TextInputEditText?, label: String): Double {
                    val text = edit?.text?.toString().orEmpty()
                    return if (text.isBlank()) 0.0 else text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: error("$label 无效")
                }
                try {
                    val stimulus = if (stage.kind == StageKind.STIMULATION) StageStimulus(role, modeId,
                        if (level?.text.isNullOrBlank()) -1 else integer(level, "档位"), waveform,
                        decimal(frequency, "频率"), integer(width, "脉宽"), integer(cycles, "簇周期数"),
                        decimal(burst, "簇频率"), decimal(on, "ON"), decimal(off, "OFF")) else null
                    val minutes = integer(duration, "步骤时长")
                    require(minutes in 0..99 && (stimulus == null || stimulus.level in -1..20)) { "时长须为0～99分钟；档位留空为待配置，填写时应为0～20" }
                    val changed = stage.copy(name = stageName.text.toString(), durationSeconds = minutes * 60, stimulus = stimulus)
                    val list = draft.stages.toMutableList()
                    if (index == null) list.add(changed) else list[index] = changed
                    draft = draft.copy(stages = list); dialog.dismiss(); render()
                } catch (error: Exception) { Toast.makeText(requireContext(), error.message, Toast.LENGTH_LONG).show() }
            }
        }
        dialog.show()
        dialog.window?.setLayout(minOf(resources.displayMetrics.widthPixels - PlanUi.dp(requireContext(), 32), PlanUi.dp(requireContext(), 660)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
