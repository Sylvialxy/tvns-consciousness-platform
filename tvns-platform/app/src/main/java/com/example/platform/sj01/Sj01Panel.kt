package com.example.platform.sj01

import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.platform.controller.MainActivity
import com.example.platform.tvns.*
import kotlinx.coroutines.*

object Sj01Panel {
    fun show(activity: MainActivity, controller: TvnsController) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 20, 32, 20)
        }
        val state = TextView(activity)
        val message = TextView(activity)
        layout.addView(state); layout.addView(message)
        fun button(label: String, action: () -> Unit) {
            layout.addView(Button(activity).apply { text = label; setOnClickListener { action() } })
        }
        button("读取设备模式 / 编辑参数") {
            activity.lifecycleScope.launch {
                try {
                    val modes = controller.readModes()
                    AlertDialog.Builder(activity).setTitle("选择设备模式")
                        .setItems(modes.map { it.label }.toTypedArray()) { _, index ->
                            edit(activity, controller, modes[index])
                        }.setNegativeButton("取消", null).show()
                } catch (error: Exception) {
                    Toast.makeText(activity, error.message, Toast.LENGTH_LONG).show()
                }
            }
        }
        button("刷新设备状态") { controller.refresh() }
        button("暂停") { controller.pause(true) }
        button("恢复") { controller.pause(false) }
        button("停止") { controller.stop() }
        val level = EditText(activity).apply {
            hint = "刺激档位（整数）"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(level)
        button("设置档位") {
            level.text.toString().toIntOrNull()?.let { controller.updateIntensity(it) }
        }
        layout.addView(CheckBox(activity).apply {
            text = "已向设备提供方确认当前固件支持 25 档"
            isChecked = controller.confirmed25LevelFirmware
            setOnCheckedChangeListener { _, checked -> controller.confirmed25LevelFirmware = checked }
        })
        val dialog = AlertDialog.Builder(activity).setTitle("SJ01 单通道控制")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("关闭", null).create()
        val job = activity.lifecycleScope.launch {
            launch { controller.message.collect { message.text = it } }
            launch {
                controller.status.collect { value ->
                    state.text = if (value == null) "设备状态未知" else
                        "${value.state.label} · 模式 ${value.modeId} · ${value.intensity} 档\n剩余 ${value.remainingSeconds} 秒 · 电量 ${value.battery?.toString() ?: "未知"}%\n电极状态未知"
                }
            }
        }
        dialog.setOnDismissListener { job.cancel() }
        dialog.show()
        controller.refresh()
    }

    private fun edit(activity: MainActivity, controller: TvnsController, mode: Sj01Mode) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 16)
        }
        fun field(label: String, initial: Number): EditText {
            layout.addView(TextView(activity).apply { text = label })
            return EditText(activity).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(initial.toString()); layout.addView(this)
            }
        }
        fun value(key: String) = (mode.parameters[key] ?: 0.0).toInt()
        val type = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, listOf("Tonic", "Burst"))
            setSelection(mode.type.coerceIn(0, 1)); layout.addView(this)
        }
        val frequency = field("载波频率 Hz（0.1 步进）", mode.parameters["freq"] ?: 0.0)
        val width = field("单相脉宽 μs", value("pw"))
        val count = field("簇内完整周期数（Burst）", value("bn"))
        val burst = field("簇频率 Hz（0.1 步进）", mode.parameters["bfreq"] ?: 0.0)
        val on = field("ON 微秒（0 表示连续）", value("on"))
        val off = field("OFF 微秒", value("off"))
        val duration = field("疗程分钟", mode.durationMinutes)
        val intensity = field("启动档位", 0)
        val operationStatus = TextView(activity)
        layout.addView(operationStatus)
        val dialog = AlertDialog.Builder(activity).setTitle("编辑设备模式 ${mode.id}")
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("保存", null).setNeutralButton("保存并启动", null)
            .setNegativeButton("取消", null).create()
        val statusJob = activity.lifecycleScope.launch {
            controller.message.collect { operationStatus.text = it }
        }
        dialog.setOnDismissListener { statusJob.cancel() }
        dialog.setOnShowListener {
            fun submit(start: Boolean) {
                try {
                    val burstMode = type.selectedItemPosition == 1
                    val changes = mapOf(
                        "type" to type.selectedItemPosition.toDouble(),
                        "freq" to frequency.text.toString().toDouble(),
                        "pw" to width.text.toString().toDouble(),
                        "bn" to if (burstMode) count.text.toString().toDouble() else 0.0,
                        "bfreq" to if (burstMode) burst.text.toString().toDouble() else 0.0,
                        "on" to on.text.toString().toDouble(),
                        "off" to off.text.toString().toDouble()
                    )
                    controller.editDeviceMode(mode, changes, duration.text.toString().toInt(),
                        start, intensity.text.toString().toInt())
                } catch (_: NumberFormatException) {
                    Toast.makeText(activity, "请填写整数参数", Toast.LENGTH_SHORT).show()
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit(false) }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { submit(true) }
        }
        dialog.show()
    }
}
