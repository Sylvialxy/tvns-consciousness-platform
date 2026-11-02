package com.example.platform.sj01

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.example.platform.plan.PlanUi
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/** Device management only. Parameter writes and start/pause controls live in plan/execution pages. */
class Sj01ControlPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private data class Row(val badge: TextView, val status: TextView, val connect: MaterialButton, val disconnect: MaterialButton, val unbind: MaterialButton)
    init {
        orientation = VERTICAL
        val pad = PlanUi.dp(context, 12); setPadding(pad, pad, pad, pad); setBackgroundColor(Color.TRANSPARENT)
        PlanUi.text(this, "刺激设备 · SJ01", 17f, true)
    }
    fun bind(owner: LifecycleOwner, activity: MainActivity) {
        val manager = activity.stimulationDevices
        val quickActions = PlanUi.row(this)
        PlanUi.button(quickActions, "停止全部刺激", Sj01ControlStyle.Tone.STOP) { manager.stopAll() }
        PlanUi.button(quickActions, "设备联调", Sj01ControlStyle.Tone.PRIMARY) { activity.showPresetFragment(deviceTest = true) }
        PlanUi.button(quickActions, "配置刺激方案", Sj01ControlStyle.Tone.PRIMARY) { activity.showPresetFragment() }
        val message = PlanUi.text(this, "", 12f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { androidx.appcompat.app.AlertDialog.Builder(context).setTitle("设备提示").setMessage(text).setPositiveButton("关闭", null).show() } }
        val rows = StimulationRole.values().associateWith { role ->
            val box = PlanUi.card(this)
            (box.parent as com.google.android.material.card.MaterialCardView).apply {
                cardElevation = 0f; setCardBackgroundColor(Color.parseColor("#F8FAFC"))
            }
            val line = PlanUi.row(box)
            val information = PlanUi.column(context)
            line.addView(information, LayoutParams(0, -2, 1f))
            val heading = PlanUi.row(information)
            PlanUi.text(heading, role.label, 16f, true).apply { layoutParams = LayoutParams(0, -2, 1f) }
            val badge = PlanUi.badge(heading, "未绑定", PlanUi.muted)
            val text = PlanUi.text(information, "", 12f).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                setOnClickListener { androidx.appcompat.app.AlertDialog.Builder(context).setTitle(role.label).setMessage(text).setPositiveButton("关闭", null).show() }
            }
            val actions = LinearLayout(context).apply { orientation = HORIZONTAL }
            line.addView(actions, LayoutParams(0, -2, 1f))
            val connect = PlanUi.button(actions, "绑定/重连") { activity.connectVNSDevice(role) }
            val disconnect = PlanUi.button(actions, "断开", Sj01ControlStyle.Tone.SECONDARY) { manager.disconnect(role) }
            val unbind = PlanUi.button(actions, "解除绑定", Sj01ControlStyle.Tone.SECONDARY) { manager.unbind(role) }
            Row(badge, text, connect, disconnect, unbind)
        }

        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                manager.state.collect { state ->
                    message.text = state.message + if (state.controlOwner != null) "\n方案执行已锁定设备操作，紧急停止始终可用。" else ""
                    state.devices.forEach { d ->
                        val row = rows.getValue(d.role)
                        val actual = d.status
                        row.badge.text = when {
                            d.address == null -> "未绑定"
                            !d.ready -> "状态未知"
                            else -> actual?.state?.label ?: "状态未知"
                        }
                        val tint = if (d.ready) PlanUi.primary else PlanUi.muted
                        row.badge.setTextColor(tint)
                        row.badge.background = PlanUi.surface(context, Color.argb(18, Color.red(tint), Color.green(tint), Color.blue(tint)), 6)
                        row.status.text = if (d.address == null) "未绑定设备 · 点击绑定后选择对应 SJ01"
                        else "${d.address} · " +
                            "${if (d.ready) actual?.state?.label ?: "状态未知" else d.message} · 实际模式 ${actual?.modeId ?: "--"} · ${actual?.intensity ?: "--"}档 · " +
                            "电量 ${actual?.battery?.let { "$it%" } ?: "未知"} · ${if (actual?.charging == true) "充电中" else "未报告充电"}"
                        val unlocked = !state.busy && state.controlOwner == null
                        row.connect.isEnabled = unlocked && (!d.ready || actual?.state == TherapyState.IDLE)
                        row.disconnect.isEnabled = unlocked && d.ready && actual?.state == TherapyState.IDLE
                        // A lost/unknown connection must not trap the saved role binding.
                        // When the device is reachable, Sj01Manager still verifies that it
                        // is idle before clearing the binding.  When it is unreachable the
                        // binding can be cleared locally and the device must be reconnected
                        // for any further control.
                        row.unbind.isEnabled = unlocked && d.address != null
                    }
                }
            }
        }
    }
}
