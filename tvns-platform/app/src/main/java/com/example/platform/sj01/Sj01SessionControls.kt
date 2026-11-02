package com.example.platform.sj01

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.launch

/** Targets have no built-in sequence. A switch requires an explicit action. */
class Sj01SessionControls @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val status = TextView(context).apply {
        textSize = 13f; setTextColor(Color.rgb(36, 65, 100))
        maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
        setOnClickListener { androidx.appcompat.app.AlertDialog.Builder(context).setTitle("手动设备状态")
            .setMessage(text).setPositiveButton("关闭", null).show() }
    }
    init { orientation = VERTICAL; addView(status) }
    fun bind(owner: LifecycleOwner, activity: MainActivity) {
        val manager = activity.stimulationDevices
        var requested = manager.state.value.selectedRole
        var lastActual = requested
        var rendering = false
        var render: ((Sj01UiState) -> Unit)? = null
        val chips = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val roles = StimulationRole.values().associateBy { View.generateViewId() }
        roles.forEach { (viewId, role) ->
            chips.addView(Chip(context).apply {
                id = viewId; text = role.label; isCheckable = true
                Sj01ControlStyle.chip(this)
            })
        }
        chips.check(roles.entries.first { it.value == requested }.key)
        chips.setOnCheckedStateChangeListener { _, checked ->
            if (!rendering && checked.isNotEmpty()) {
                requested = roles.getValue(checked.first())
                val state = manager.state.value
                if (!state.busy && state.devices.filter { it.address != null }.all { it.status?.state == TherapyState.IDLE }) {
                    manager.select(requested)
                }
                render?.invoke(manager.state.value)
            }
        }
        addView(chips)
        val chooseMode = MaterialButton(context).apply {
            text = "手动调试 读取并选择设备模式"
            Sj01ControlStyle.button(this)
            setOnClickListener {
                owner.lifecycleScope.launch {
                    val role = requested
                    if (manager.refreshModes(role).await()) {
                        val modes = manager.state.value.devices.first { it.role == role }.modes.filter { it.type in 0..1 }
                        androidx.appcompat.app.AlertDialog.Builder(context).setTitle("${role.label}手动调试模式")
                            .setItems(modes.map { it.label }.toTypedArray()) { _, i -> manager.chooseMode(role, modes[i].id) }
                            .setNegativeButton("取消", null).show()
                    }
                }
            }
        }
        addView(chooseMode)
        val actions = LinearLayout(context)
        fun button(label: String, action: () -> Unit) = MaterialButton(context, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label; textSize = 12f; minWidth = 0
            Sj01ControlStyle.button(this)
            layoutParams = LayoutParams(0, -2, 1f)
            setOnClickListener { action() }; actions.addView(this)
        }
        val start = button("启动选中目标") { manager.start(requested) }
        Sj01ControlStyle.button(start, Sj01ControlStyle.Tone.START)
        val pause = button("暂停") {
            val state = manager.state.value
            if (state.selected.status?.state == TherapyState.PAUSED) {
                androidx.appcompat.app.AlertDialog.Builder(context)
                    .setMessage("核对${state.selectedRole.label}设备档位及连接后恢复？")
                    .setPositiveButton("恢复") { _, _ -> manager.pause(false) }.setNegativeButton("取消", null).show()
            } else manager.pause(true)
        }
        val stop = button("停止全部") { manager.stopAll() }
        Sj01ControlStyle.button(stop, Sj01ControlStyle.Tone.STOP)
        addView(actions)
        addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            Sj01ControlStyle.button(this)
            text = "配置刺激靶点与设备"
            setOnClickListener { activity.showDeviceFragment() }
        })
        render = { state ->
            if (lastActual != state.selectedRole) {
                requested = state.selectedRole; lastActual = state.selectedRole
                rendering = true
                chips.check(roles.entries.first { it.value == requested }.key)
                rendering = false
            }
            val selected = state.selected
            val target = state.devices.first { it.role == requested }
            val allKnown = state.devices.filter { it.address != null }.all { it.ready }
            chooseMode.isEnabled = !state.busy && state.controlOwner == null && target.ready && target.status?.state == TherapyState.IDLE
            chips.isEnabled = !state.busy && state.controlOwner == null
            for (index in 0 until chips.childCount) chips.getChildAt(index).isEnabled = !state.busy
            start.isEnabled = !state.busy && allKnown && target.ready && target.modes.any { it.id == target.selectedMode } &&
                target.status?.state == TherapyState.IDLE
            start.text = if (requested != state.selectedRole && selected.status?.state != TherapyState.IDLE)
                "切换至${requested.label}" else "启动${requested.label}"
            pause.text = if (selected.status?.state == TherapyState.PAUSED) "恢复" else "暂停"
            pause.isEnabled = !state.busy && allKnown && selected.ready && selected.status?.state != TherapyState.IDLE
            status.text = "当前靶点：${state.selectedRole.label} · ${selected.status?.state?.label ?: "设备状态未知"}\n" +
                "设备 ${selected.address ?: "未绑定"} · 模式 ${selected.status?.modeId ?: "--"} · ${selected.status?.intensity ?: "--"}档\n" +
                "待操作靶点：${requested.label} · 启动档位 ${target.desiredIntensity}\n${state.message}"
        }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) { manager.state.collect { render?.invoke(it) } }
        }
    }
}
