package com.example.platform.ui.fragments

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode
import com.example.platform.plan.*
import com.example.platform.sj01.Sj01ControlStyle
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch

class NaviFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val activity = requireActivity() as MainActivity
        val manager = PlanExecutionManager.get(requireContext())
        val workspace = PlanUi.workspace(requireContext())
        val scroll = workspace.root
        val body = workspace.body
        workspace.footer.visibility = View.GONE
        PlanUi.header(body, "研究工作台", "外周神经刺激与生理信号监测", "意识障碍神经调控")
        val overview = PlanUi.card(body)
        (overview.parent as MaterialCardView).apply {
            setCardBackgroundColor(Color.parseColor("#193C50")); strokeWidth = 0
        }
        val planName = PlanUi.text(overview, "", 21f, true).apply { setTextColor(Color.WHITE) }
        val planInfo = PlanUi.text(overview, "", 12f).apply { setTextColor(Color.parseColor("#CCE0E8")) }
        val stats = PlanUi.columns(overview, 3)
        val stages = PlanUi.stat(stats[0], "—", "方案阶段")
        val devices = PlanUi.stat(stats[1], "0 / 3", "刺激设备就绪")
        val phase = PlanUi.stat(stats[2], "未开始", "执行状态")
        listOf(stages, devices, phase).forEach { it.setTextColor(Color.WHITE); it.textSize = 20f }
        stats.forEach { box -> (box.getChildAt(1) as android.widget.TextView).setTextColor(Color.parseColor("#B9D3E0")) }

        PlanUi.text(body, "设备准备 → 方案编排 → 执行监测 → 数据记录", 14f, true)
        fun entry(parent: LinearLayout, title: String, description: String, icon: Int, label: String,
            accent: Boolean = false, open: () -> Unit) {
            val box = PlanUi.card(parent)
            box.minimumHeight = PlanUi.dp(requireContext(), 130)
            val image = ImageView(requireContext()).apply {
                setImageResource(icon); imageTintList = ColorStateList.valueOf(PlanUi.primary)
                background = PlanUi.surface(context, Color.parseColor("#EAF5F5"), 12)
                setPadding(PlanUi.dp(context, 6), PlanUi.dp(context, 6), PlanUi.dp(context, 6), PlanUi.dp(context, 6))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            box.addView(image, LinearLayout.LayoutParams(PlanUi.dp(requireContext(), 32), PlanUi.dp(requireContext(), 32)).apply { bottomMargin = PlanUi.dp(requireContext(), 8) })
            PlanUi.text(box, title, 18f, true)
            PlanUi.text(box, description, 12f).apply { maxLines = 2; minHeight = PlanUi.dp(requireContext(), 34) }
            PlanUi.button(box, label, if (accent) Sj01ControlStyle.Tone.PRIMARY else Sj01ControlStyle.Tone.SECONDARY, open)
        }
        val wide = resources.configuration.screenWidthDp >= 900
        val first = PlanUi.columns(body, if (wide) 4 else 2)
        entry(first[0], "设备连接", "管理腕带、猫眼与刺激设备，核对连接及靶点绑定。", R.drawable.ic_pns_devices, "进入设备连接") { activity.showDeviceFragment() }
        entry(first[1], "刺激方案配置", "配置参数、阶段顺序和休息间隔，保存方案版本。", R.drawable.ic_pns_plan, "进入刺激方案配置") { activity.showPresetFragment() }
        val second = if (wide) listOf(first[2], first[3]) else PlanUi.columns(body, 2)
        entry(second[0], "方案执行与监测", "执行已保存方案，查看阶段进度、设备状态和生理信号。", R.drawable.ic_pns_pulse, "进入方案执行与监测", true) { activity.showExecutionFragment() }
        entry(second[1], "执行记录与导出", "查看方案快照与实际事件，导出指标和采集文件关联。", R.drawable.ic_pns_records, "进入执行记录与导出") { activity.showPlanRecordsFragment() }
        PlanUi.button(body, "独立基线监测 · ECG / EEG / HRV") { activity.onModeChanged(AppMode.BASE) }
        val render = {
            val selected = manager.selectedPlan
            val session = manager.session.value
            planName.text = selected?.name ?: "尚未选择方案"
            planInfo.text = selected?.let {
                "${it.group.studyLabel} · ${it.group.label} · V${it.revision}  /  " +
                    if (PlanRules.errors(it).isEmpty()) "执行前仍需设备校验" else "草稿 · 配置待完善"
            } ?: "先连接设备，再创建或选择刺激方案"
            stages.text = selected?.stages?.size?.toString() ?: "—"
            devices.text = "${manager.devices.state.value.devices.count { it.ready }} / 3"
            val sameVersion = session.plan?.id == selected?.id && session.plan?.revision == selected?.revision
            phase.text = if (manager.active || sameVersion) session.state.phase.label else RunPhase.IDLE.label
        }
        render(); scroll.tag = render
        return scroll
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val render = view.tag as () -> Unit
        val manager = PlanExecutionManager.get(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { manager.session.collect { render() } }
                launch { manager.plans.collect { render() } }
                launch { manager.selected.collect { render() } }
                launch { manager.devices.state.collect { render() } }
            }
        }
    }
}
