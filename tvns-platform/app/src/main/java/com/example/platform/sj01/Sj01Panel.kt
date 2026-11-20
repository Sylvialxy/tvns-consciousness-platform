package com.example.platform.sj01

import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.platform.controller.MainActivity
import com.example.platform.tvns.*
import kotlinx.coroutines.*

object Sj01Panel {
    fun show(activity: MainActivity, controller: TvnsController) {
        fun dp(value:Int)=(value*activity.resources.displayMetrics.density).toInt()
        fun background(color:String)=android.graphics.drawable.GradientDrawable().apply {
            setColor(android.graphics.Color.parseColor(color));cornerRadius=dp(16).toFloat()
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
            setBackgroundColor(android.graphics.Color.parseColor("#F8FAFC"))
        }
        fun label(title:String)=TextView(activity).apply {
            text=title;textSize=13f;setTextColor(android.graphics.Color.parseColor("#1D4ED8"))
            setTypeface(null,android.graphics.Typeface.BOLD);setPadding(0,dp(12),0,dp(6));layout.addView(this)
        }
        label("设备实时状态")
        val state = TextView(activity).apply {
            textSize=16f;setTextColor(android.graphics.Color.parseColor("#0F172A"))
            background=background("#EFF6FF");setPadding(dp(12),dp(10),dp(12),dp(10))
        }
        val message = TextView(activity).apply { textSize=12f;setTextColor(android.graphics.Color.parseColor("#475569"));setPadding(0,dp(6),0,0) }
        layout.addView(state); layout.addView(message)
        val heartbeat = TextView(activity).apply { textSize=12f;setTextColor(android.graphics.Color.parseColor("#64748B")) }
        layout.addView(heartbeat)
        fun button(label: String, action: () -> Unit):Button {
            return com.google.android.material.button.MaterialButton(activity).apply {
                val primary=label.startsWith("读取")||label.startsWith("设置")
                val color=if(label=="停止") "#BE123C" else if(primary) "#2563EB" else "#E8EEF8"
                text=label;textSize=14f;isAllCaps=false;cornerRadius=dp(12)
                backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(color))
                setTextColor(android.graphics.Color.parseColor(if(primary||label=="停止") "#FFFFFF" else "#1E40AF"))
                layout.addView(this,LinearLayout.LayoutParams(-1,dp(48)));setOnClickListener { action() }
            }
        }
        fun paired(a:android.view.View,b:android.view.View) {
            val index=layout.indexOfChild(a);layout.removeView(a);layout.removeView(b)
            val row=LinearLayout(activity)
            row.addView(a,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginEnd=dp(4) })
            row.addView(b,LinearLayout.LayoutParams(0,dp(48),1f).apply { marginStart=dp(4) })
            layout.addView(row,index)
        }
        label("设备模式与参数")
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
        label("刺激控制")
        val pause=button("暂停") { controller.pause(true) }
        val resume=button("恢复") { controller.pause(false) }
        paired(pause,resume)
        button("停止") { controller.stop() }
        label("刺激强度")
        val level = EditText(activity).apply {
            hint = "输入档位 0～${controller.maximumLevel}"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize=16f;setTextColor(android.graphics.Color.parseColor("#0F172A"))
            setHintTextColor(android.graphics.Color.parseColor("#64748B"))
            background=background("#FFFFFF");setPadding(dp(12),dp(6),dp(12),dp(6))
        }
        layout.addView(level)
        button("设置档位") {
            val value=level.text.toString().toIntOrNull()
            if(value==null||value !in 0..controller.maximumLevel)level.error="请输入0～${controller.maximumLevel}的整数档位" else controller.updateIntensity(value)
        }
        layout.addView(CheckBox(activity).apply {
            textSize=12f;setTextColor(android.graphics.Color.parseColor("#475569"))
            text = "已向设备提供方确认当前固件支持 25 档"
            isChecked = controller.confirmed25LevelFirmware
            setOnCheckedChangeListener { _, checked -> controller.confirmed25LevelFirmware = checked;level.hint="输入档位 0～${controller.maximumLevel}" }
        })
        val title=TextView(activity).apply {
            text="刺激设备控制";textSize=21f;setTypeface(null,android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.parseColor("#0F172A"));setPadding(dp(18),dp(18),dp(18),dp(8))
            setBackgroundColor(android.graphics.Color.parseColor("#F8FAFC"))
        }
        val dialog = AlertDialog.Builder(activity).setCustomTitle(title)
            .setView(ScrollView(activity).apply { addView(layout) })
            .setPositiveButton("关闭", null).create()
        val job = activity.lifecycleScope.launch {
            launch { controller.heartbeat.collect { heartbeat.text = it.description().replace("SJ01","刺激设备") } }
            launch { controller.message.collect { message.text = it.replace("SJ01","刺激设备") } }
            launch {
                controller.status.collect { value ->
                    state.text = if (value == null) "设备状态未知" else
                        "${value.state.label} · 模式 ${value.modeId} · ${value.intensity} 档\n剩余 ${value.remainingSeconds} 秒 · 电量 ${value.battery?.toString() ?: "未知"}%\n电极状态未知"
                }
            }
        }
        dialog.setOnDismissListener { job.cancel() }
        dialog.show()
        dialog.window?.setBackgroundDrawable(background("#F8FAFC"))
        dialog.window?.setLayout((activity.resources.displayMetrics.widthPixels*0.92).toInt().coerceAtMost(dp(620)),android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply { setTextColor(android.graphics.Color.parseColor("#2563EB"));textSize=14f }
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
