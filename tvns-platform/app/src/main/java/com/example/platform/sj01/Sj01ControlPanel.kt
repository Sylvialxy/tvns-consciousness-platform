package com.example.platform.sj01

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/** Reusable confirmed-state controls for three physical single-channel devices. */
class Sj01ControlPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val summary = TextView(context)
    private val rows = linkedMapOf<StimulationRole, Row>()
    private data class Row(val text: TextView, val select: MaterialButton, val connect: MaterialButton,
        val mode: MaterialButton, val start: MaterialButton, val pause: MaterialButton,
        val decrease: MaterialButton, val increase: MaterialButton, val disconnect: MaterialButton,
        val unbind: MaterialButton)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun text(size: Float = 14f) = TextView(context).apply { textSize = size; setTextColor(Color.rgb(38, 50, 56)) }
    init {
        orientation = VERTICAL; setPadding(dp(14), dp(14), dp(14), dp(14)); setBackgroundColor(Color.TRANSPARENT)
        addView(text(17f).apply {
            text = "SJ01 · 外周神经刺激设备"
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        summary.textSize = 14f; summary.setTextColor(Color.rgb(36, 65, 100)); addView(summary)
    }
    fun bind(owner: LifecycleOwner, activity: MainActivity) {
        val manager = activity.stimulationDevices
        val stop = MaterialButton(context).apply {
            Sj01ControlStyle.button(this, Sj01ControlStyle.Tone.STOP)
            text = "停止全部刺激"; setOnClickListener { manager.stopAll() }
        }
        addView(stop, LayoutParams(-1, dp(52)))
        StimulationRole.values().forEach { role ->
            val box = LinearLayout(context).apply {
                orientation = VERTICAL; setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LayoutParams(-1, -2).apply { topMargin = dp(8) }
                setBackgroundColor(Color.WHITE)
            }
            val status = text(); box.addView(status)
            fun actionRow() = LinearLayout(context).also { box.addView(it) }
            fun button(parent: LinearLayout, label: String, action: () -> Unit) = MaterialButton(context, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = label; textSize = 12f; minWidth = 0
                Sj01ControlStyle.button(this)
                setPadding(dp(3), 0, dp(3), 0)
                layoutParams = LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(3) }
                setOnClickListener { action() }; parent.addView(this)
            }
            val first = actionRow()
            val connect = button(first, "绑定 / 重连") { activity.connectVNSDevice(role) }
            val mode = button(first, "选择模式") {
                owner.lifecycleScope.launch {
                    if (manager.refreshModes(role).await()) {
                        val available = manager.state.value.devices.first { it.role == role }.modes
                        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                            AlertDialog.Builder(context).setTitle("${role.label}：选择设备模式")
                                .setItems(available.map { it.label }.toTypedArray()) { _, index -> manager.chooseMode(role, available[index].id) }
                                .setNegativeButton("取消", null).show()
                        }
                    }
                }
            }
            val select = button(first, "选为目标") { manager.select(role) }
            val second = actionRow()
            val start = button(second, "切换并启动") { manager.start(role) }
            val pause = button(second, "暂停") {
                val paused = manager.state.value.devices.first { it.role == role }.status?.state == TherapyState.PAUSED
                if (paused) AlertDialog.Builder(context).setMessage("核对${role.label}设备档位及连接后恢复？")
                    .setPositiveButton("恢复") { _, _ -> manager.pause(false, role) }.setNegativeButton("取消", null).show()
                else manager.pause(true, role)
            }
            val disconnect = button(second, "断开") { manager.disconnect(role) }
            val third = actionRow()
            val decrease = button(third, "减一档") {
                val value = manager.state.value.devices.first { it.role == role }.status?.intensity ?: return@button
                manager.setIntensity((value - 1).coerceAtLeast(0), role)
            }
            val increase = button(third, "加一档") {
                val value = manager.state.value.devices.first { it.role == role }.status?.intensity ?: return@button
                manager.setIntensity((value + 1).coerceAtMost(20), role)
            }
            val unbind = button(third, "解除绑定") { manager.unbind(role) }
            Sj01ControlStyle.button(start, Sj01ControlStyle.Tone.START)
            Sj01ControlStyle.button(disconnect, Sj01ControlStyle.Tone.SECONDARY)
            Sj01ControlStyle.button(unbind, Sj01ControlStyle.Tone.SECONDARY)
            rows[role] = Row(status, select, connect, mode, start, pause, decrease, increase, disconnect, unbind)
            addView(box)
        }
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                manager.state.collect { state ->
                    summary.text = "当前靶点：${state.selectedRole.label}\n${state.message}"
                    val allKnown = state.devices.filter { it.address != null }.all { it.ready }
                    state.devices.forEach { device ->
                        val row = rows.getValue(device.role)
                        val status = device.status
                        val mode = device.modes.firstOrNull { it.id == device.selectedMode }
                        val parameters = mode?.parameters
                        row.text.text = "${device.role.label}${if (device.role == state.selectedRole) " · 当前目标" else ""}\n" +
                            "${device.address ?: "未绑定设备"} · SN ${device.sn ?: "暂不可用"}\n" +
                            "${device.message}\n" +
                            "${status?.state?.label ?: "状态未知"} · 模式 ${status?.modeId ?: "--"} · ${status?.intensity ?: "--"}档 · 电量 ${status?.battery?.let { "$it%" } ?: "未知"}\n" +
                            "绑定模式：${mode?.label ?: device.selectedMode?.toString() ?: "请选择"} · 启动档位 ${device.desiredIntensity}" +
                            (parameters?.let { "\n${it["freq"] ?: 0}Hz · ${it["pw"] ?: 0}μs" } ?: "") +
                            (status?.let { "\n剩余 ${it.remainingSeconds / 60}:${(it.remainingSeconds % 60).toString().padStart(2, '0')} · ${if (it.charging) "充电中" else "未报告充电"}" } ?: "")
                        row.connect.isEnabled = !state.busy && (!device.ready || status?.state == TherapyState.IDLE)
                        row.select.isEnabled = !state.busy && device.ready && allKnown
                        row.mode.isEnabled = !state.busy && device.ready && status?.state == TherapyState.IDLE && device.mtu >= 184
                        row.start.isEnabled = !state.busy && device.ready && allKnown && device.selectedMode != null && mode != null && status?.state == TherapyState.IDLE
                        row.pause.isEnabled = !state.busy && device.ready && allKnown && status?.state != TherapyState.IDLE
                        row.pause.text = if (status?.state == TherapyState.PAUSED) "恢复" else "暂停"
                        row.decrease.isEnabled = !state.busy && device.ready && allKnown && (status?.intensity ?: 0) > 0
                        row.increase.isEnabled = !state.busy && device.ready && allKnown && (status?.intensity ?: 20) < 20
                        row.disconnect.isEnabled = !state.busy && device.ready && status?.state == TherapyState.IDLE
                        row.unbind.isEnabled = row.disconnect.isEnabled
                    }
                }
            }
        }
    }
}
