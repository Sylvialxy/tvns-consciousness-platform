package com.example.platform.sj01

import android.graphics.Color
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.platform.controller.MainActivity
import com.example.platform.tvns.*
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.*

object Sj01Panel {
    private fun surface(a:MainActivity, fill:String, border:String?=null)=android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor(fill));cornerRadius=dp(a,16).toFloat()
        border?.let { setStroke(dp(a,1),Color.parseColor(it)) }
    }
    private fun secondary(button:MaterialButton) {
        val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
        button.backgroundTintList=android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#F1F5F9"),Color.parseColor("#E8EEF8")))
        button.setTextColor(android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#94A3B8"),Color.parseColor("#1D4ED8"))))
    }
    private fun dp(a: MainActivity, n: Int) = (n * a.resources.displayMetrics.density).toInt()
    private fun button(a: MainActivity, title: String, action: () -> Unit) = MaterialButton(a).apply {
        text = title; textSize = 12f; isAllCaps = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        insetTop = 0; insetBottom = 0; cornerRadius = dp(a, 10)
        setPadding(dp(a, 6), 0, dp(a, 6), 0)
        val states=arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf())
        backgroundTintList = android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#E2E8F0"),Color.parseColor(if (title == "停止") "#BE123C" else "#2563EB")))
        setTextColor(android.content.res.ColorStateList(states,intArrayOf(Color.parseColor("#94A3B8"),Color.WHITE))); setOnClickListener { action() }
    }
    private fun row(a: MainActivity, parent: LinearLayout, vararg views: View) {
        parent.addView(LinearLayout(a).apply {
            views.forEach { addView(it, LinearLayout.LayoutParams(0, dp(a, 40), 1f).apply { setMargins(dp(a, 2), dp(a, 3), dp(a, 2), dp(a, 3)) }) }
        })
    }
    private fun size(a: MainActivity, dialog: AlertDialog, height:Int=600) {
        dialog.window?.apply {
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout((a.resources.displayMetrics.widthPixels * .94).toInt().coerceAtMost(dp(a, 620)),
                (a.resources.displayMetrics.heightPixels * .88).toInt().coerceAtMost(dp(a,height)))
            setBackgroundDrawable(surface(a,"#F8FAFC"))
        }
    }

    data class EmbeddedPanel(val view:View, val dispose:()->Unit)

    fun show(activity: MainActivity, controller: TvnsController) {
        val panel=createEmbedded(activity,controller)
        val root=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            addView(panel.view,LinearLayout.LayoutParams(-1,0,1f))
        }
        val dialog=AlertDialog.Builder(activity).setTitle("刺激设备控制").setView(root).create()
        row(activity,root,button(activity,"关闭") { dialog.dismiss() }.also(::secondary))
        dialog.setOnDismissListener { panel.dispose() }
        dialog.show();size(activity,dialog)
    }

    fun createEmbedded(activity: MainActivity, controller: TvnsController):EmbeddedPanel {
        val scope = CoroutineScope(activity.lifecycleScope.coroutineContext + SupervisorJob(activity.lifecycleScope.coroutineContext[Job]))
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        val statePage = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val modePage = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val tabs=mutableListOf<MaterialButton>()
        fun selectTab(index:Int) {
            statePage.visibility=if(index==0)View.VISIBLE else View.GONE
            modePage.visibility=if(index==1)View.VISIBLE else View.GONE
            tabs.forEachIndexed { i,b ->
                b.backgroundTintList=android.content.res.ColorStateList.valueOf(Color.parseColor(if(i==index) "#DBEAFE" else "#F1F5F9"))
                b.setTextColor(Color.parseColor(if(i==index) "#1D4ED8" else "#64748B"))
                b.isSelected=i==index
            }
        }
        tabs+=button(activity,"状态控制") { selectTab(0) }
        tabs+=button(activity,"模式管理") { selectTab(1) }
        row(activity, root,*tabs.toTypedArray());selectTab(0)
        val content = FrameLayout(activity)
        content.addView(statePage); content.addView(modePage)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        fun text(parent: LinearLayout, size: Float = 12f) = TextView(activity).apply {
            textSize = size; setTextColor(Color.parseColor("#0F172A")); setPadding(0, dp(activity, 3), 0, dp(activity, 3)); parent.addView(this)
        }
        val stateCard=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(activity,14),dp(activity,10),dp(activity,14),dp(activity,10))
            background=surface(activity,"#FFFFFF","#E2E8F0")
        }
        statePage.addView(stateCard,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(activity,10) })
        val state = text(stateCard, 14f).apply { setTypeface(null,android.graphics.Typeface.BOLD);setTextColor(Color.parseColor("#2563EB")) }
        val remaining=text(stateCard,32f).apply { setTypeface(null,android.graphics.Typeface.BOLD) }
        val metrics=text(stateCard,13f).apply { setTextColor(Color.parseColor("#475569")) }
        val detailBox=LinearLayout(activity).apply { orientation=LinearLayout.VERTICAL;visibility=View.GONE }
        val detail = text(detailBox,11f)
        val heartbeat = text(detailBox,11f).apply { maxLines=1 }
        val detailsToggle=button(activity,"设备详情 ▾") {
            detailBox.visibility=if(detailBox.visibility==View.VISIBLE)View.GONE else View.VISIBLE
        }.also(::secondary)
        detailsToggle.setOnClickListener {
            val expanded=detailBox.visibility!=View.VISIBLE
            detailBox.visibility=if(expanded)View.VISIBLE else View.GONE
            detailsToggle.text=if(expanded) "收起详情 ▴" else "设备详情 ▾"
        }
        statePage.addView(detailsToggle,LinearLayout.LayoutParams(-1,dp(activity,34)).apply { topMargin=dp(activity,6) })
        statePage.addView(detailBox)
        val message = text(root,11f).apply { maxLines = 2;setTextColor(Color.parseColor("#64748B")) }
        var busy = false
        var latest: Sj01Status? = controller.status.value
        var redrawModes:(()->Unit)?=null
        val enabled = mutableListOf<Pair<View, () -> Boolean>>()
        fun update() { enabled.forEach { (v, predicate) -> v.isEnabled = !busy && !controller.isLoopOwned && predicate() } }
        fun register(v: View, predicate: () -> Boolean = { latest?.state == TherapyState.IDLE }): View {
            enabled += v to predicate; update(); return v
        }
        fun task(write: Boolean = false, action: suspend () -> Unit) {
            if (busy || (write && controller.isLoopOwned)) return
            busy = true; update()
            scope.launch {
                try { action() } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message.text = e.message ?: "操作失败，请重试" }
                finally { busy = false; update() }
            }
        }
        fun render(value: Sj01Status?) {
            val modeChanged=latest?.modeId!=value?.modeId
            latest = value
            state.text = value?.let { "${it.state.label}  ·  ${if(it.intensity==0) "零输出" else "设备${it.intensity}档"}" } ?: "设备状态未知"
            remaining.text=value?.let { "${it.remainingSeconds/60}:${(it.remainingSeconds%60).toString().padStart(2,'0')}" } ?: "--:--"
            metrics.text=value?.let { "设备疗程剩余  ·  共${it.totalSeconds/60}分${it.totalSeconds%60}秒\n当前模式 ${it.modeId}    电量 ${it.battery ?: "--"}%${if(it.charging) " · 充电中" else ""}" } ?: "连接后显示设备疗程与档位"
            update()
            if(modeChanged)redrawModes?.invoke()
        }
        val snapshotMutex = kotlinx.coroutines.sync.Mutex()
        suspend fun snapshot() {
            if (!snapshotMutex.tryLock()) return
            try {
                val v = controller.deviceSnapshot(); render(v.status)
                val valid = v.waveState == 1 || v.waveState == 3
                val wave = when(v.waveState) { 0 -> "停止"; 1 -> "输出中"; 2 -> "暂停"; 3 -> "门控等待"; 4 -> "故障锁定"; else -> "未知" }
                detail.text = "SN：${v.serial ?: "未读取（旧固件兼容）"}\n采样：${if(valid) v.rawMv?.let { "$it mV" } ?: "暂无" else "暂无有效采样"} · 滤波值：${if(valid) v.filteredMv?.let { "$it mV" } ?: "暂无" else "暂无有效采样"}\n滤波：${when(v.filterEnabled) { true -> "开"; false -> "关"; else -> "未知" }} · 波形：$wave · 电极：未知\n更新于 ${java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.CHINA).format(java.util.Date(v.updatedAtMs))}"
            } finally { snapshotMutex.unlock() }
        }
        statePage.addView(View(activity),LinearLayout.LayoutParams(1,0,1f))
        val refresh = button(activity, "读取硬件状态") { task { snapshot() } }.also(::secondary)
        val start = register(button(activity, "启动（0档）") { task(true) { controller.startSelectedMode(0); yield(); snapshot() } })
        row(activity, statePage, refresh, start)
        val pause = register(button(activity, "暂停") { task(true) { controller.pause(true); yield(); snapshot() } }.also(::secondary)) { latest?.state == TherapyState.RUNNING }
        val resume = register(button(activity, "恢复") { task(true) { controller.pause(false); yield(); snapshot() } }.also(::secondary)) { latest?.state == TherapyState.PAUSED }
        val stop = button(activity, "停止") {
            if (controller.isLoopOwned) {
                val loop = activity.supportFragmentManager.fragments.filterIsInstance<com.example.platform.ui.fragments.HeartRateLoopFragment>().firstOrNull()
                if (loop != null) loop.requestStop() else message.text = "闭环正在停止，请等待设备回读；未确认时请使用设备停止键"
            } else controller.stop()
        }
        row(activity, statePage, pause, resume, stop)
        var modes: List<Sj01Mode> = emptyList()
        var page = 0
        val modesView = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        modePage.addView(modesView)
        val pageLabel = text(modePage)
        pageLabel.gravity=android.view.Gravity.CENTER
        pageLabel.setTextColor(Color.parseColor("#64748B"))
        val modeControls=mutableListOf<View>()
        lateinit var previous:MaterialButton
        lateinit var next:MaterialButton
        lateinit var pagination:View
        lateinit var drawModes: () -> Unit
        suspend fun loadModes() {
            try { modes = controller.readModes(); drawModes() }
            catch (e: Exception) { modes = emptyList(); drawModes(); throw e }
        }
        drawModes = {
            page = page.coerceIn(0, ((modes.size - 1) / 2).coerceAtLeast(0))
            enabled.removeAll { it.first in modeControls };modeControls.clear()
            modesView.removeAllViews()
            modes.drop(page * 2).take(2).forEach { mode ->
                val current=latest?.modeId==mode.id
                val card=LinearLayout(activity).apply {
                    orientation=LinearLayout.VERTICAL;setPadding(dp(activity,14),dp(activity,10),dp(activity,14),dp(activity,10))
                    background=surface(activity,if(current) "#F0F6FF" else "#FFFFFF",if(current) "#A9C8FF" else "#E2E8F0")
                }
                modesView.addView(card,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(activity,8) })
                val header=LinearLayout(activity).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
                card.addView(header)
                header.addView(TextView(activity).apply {
                    text="模式 ${mode.id.toString().padStart(2,'0')}";textSize=17f;setTypeface(null,android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#0F172A"))
                },LinearLayout.LayoutParams(0,-2,1f))
                header.addView(TextView(activity).apply {
                    text=if(current) "当前设备模式" else if(mode.type==1) "Burst" else "Tonic"
                    textSize=11f;setTextColor(Color.parseColor(if(current) "#1D4ED8" else "#64748B"))
                    setPadding(dp(activity,8),dp(activity,4),dp(activity,8),dp(activity,4))
                    background=surface(activity,if(current) "#DBEAFE" else "#F1F5F9")
                })
                val menu=button(activity,"⋯") {
                    if (!busy && !controller.isLoopOwned) AlertDialog.Builder(activity).setTitle(mode.label)
                        .setItems(arrayOf("编辑参数", "复制为新模式", "删除模式", "设为当前模式")) { _, choice ->
                            when(choice) {
                                0 -> if (!busy && !controller.isLoopOwned) {
                                    busy = true; update()
                                    edit(activity, controller, mode, scope, { loadModes() }, { busy = false; update() })
                                }
                                1 -> task(true) { val id = controller.createDeviceMode(mode); loadModes(); message.text = "新增模式 $id 已确认" }
                                2 -> {
                                    val content = LinearLayout(activity).apply {
                                        orientation = LinearLayout.VERTICAL
                                        setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 20))
                                    }
                                    val confirm = AlertDialog.Builder(activity)
                                        .setTitle("删除模式 ${mode.id}？").setView(content).create()
                                    text(content).text = "确认后将删除设备内的此模式。"
                                    row(activity, content,
                                        button(activity, "取消") { confirm.dismiss() }.also(::secondary),
                                        button(activity, "确认删除") {
                                            confirm.dismiss()
                                            task(true) { controller.deleteDeviceMode(mode.id); loadModes(); message.text = "删除已确认" }
                                        })
                                    confirm.show()
                                }
                                3 -> task(true) { controller.selectMode(mode.id); yield(); snapshot() }
                            }
                        }.setNegativeButton("取消", null).show()
                }
                secondary(menu);menu.textSize=22f;menu.contentDescription="模式${mode.id}的编辑、复制、删除与选择操作"
                header.addView(register(menu),LinearLayout.LayoutParams(dp(activity,40),dp(activity,36)).apply { marginStart=dp(activity,6) })
                modeControls+=menu
                fun n(key:String)=mode.parameters[key]?.let { if(it==it.toLong().toDouble())it.toLong().toString() else it.toString() } ?: "--"
                card.addView(TextView(activity).apply {
                    text="${if(mode.type==1) "Burst 簇刺激" else "Tonic 常规刺激"}  ·  ${mode.durationMinutes} 分钟疗程"
                    textSize=12f;setTextColor(Color.parseColor("#64748B"));setPadding(0,dp(activity,3),0,dp(activity,8))
                })
                val values=LinearLayout(activity)
                card.addView(values)
                listOf("频率" to "${n("freq")} Hz","脉宽" to "${n("pw")} μs").forEach { (label,value) ->
                    values.addView(TextView(activity).apply {
                        text="$label  $value";textSize=14f;setTextColor(Color.parseColor("#334155"))
                    },LinearLayout.LayoutParams(0,-2,1f))
                }
                if(mode.type==1)card.addView(TextView(activity).apply {
                    text="簇频 ${n("bfreq")} Hz    ·    每簇 ${n("bn")} 周期";textSize=12f
                    setTextColor(Color.parseColor("#64748B"));setPadding(0,dp(activity,7),0,0)
                })
            }
            pageLabel.text = if (modes.isEmpty()) "暂无模式，请读取设备" else "第 ${page + 1} / ${(modes.size + 1) / 2} 页 · ${modes.size} 个模式"
            pagination.visibility=if(modes.size>2)View.VISIBLE else View.GONE
            previous.isEnabled=page>0;next.isEnabled=(page+1)*2<modes.size
            update()
        }
        redrawModes={drawModes()}
        previous = button(activity, "上一页") { if(page > 0) { page--; drawModes() } }.also(::secondary)
        next = button(activity, "下一页") { if((page + 1) * 2 < modes.size) { page++; drawModes() } }.also(::secondary)
        row(activity, modePage, previous, next)
        pagination=previous.parent as View
        pagination.visibility=View.GONE
        row(activity, modePage, button(activity, "刷新列表") { task { loadModes() } }.also(::secondary), register(button(activity, "＋ 新增模式") {
            task {
                loadModes()
                AlertDialog.Builder(activity).setTitle("复制设备模式为新模式").setItems(modes.map { it.label }.toTypedArray()) { _, index ->
                    val template = modes[index]
                    task(true) { val id = controller.createDeviceMode(template); loadModes(); message.text = "新增模式 $id 已确认" }
                }.setNegativeButton("取消", null).show()
            }
        }))
        scope.launch { controller.status.collect { render(it) } }
        scope.launch { controller.message.collect { message.text = it.replace("SJ01", "刺激设备") } }
        scope.launch { controller.heartbeat.collect { heartbeat.text = it.description().replace("SJ01", "刺激设备") } }
        scope.launch { while(isActive) { update(); delay(250) } }
        scope.launch { while(isActive) { if(!busy) try { snapshot() } catch(e: CancellationException) { throw e } catch(e: Exception) { detail.text = "快照读取失败：${e.message}" }; delay(4000) } }
        task { loadModes() }
        return EmbeddedPanel(root) { scope.cancel() }
    }

    private fun edit(activity: MainActivity, controller: TvnsController, mode: Sj01Mode, scope: CoroutineScope,
                     onChanged: suspend () -> Unit, onClosed: () -> Unit) {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(activity, 12), 0, dp(activity, 12), 0) }
        val grid = GridLayout(activity).apply { columnCount = 2 }
        root.addView(grid)
        val inputs = mutableListOf<View>()
        fun cell(title: String, view: View) {
            inputs += view
            grid.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
                addView(TextView(activity).apply { text = title; textSize = 11f })
                addView(view, LinearLayout.LayoutParams(-1, dp(activity, 38)))
            }, GridLayout.LayoutParams().apply { width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f) })
        }
        val type = Spinner(activity).apply {
            adapter = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_dropdown_item, listOf("Tonic", "Burst")) {
                private fun style(view: View): View = view.apply {
                    setBackgroundColor(Color.WHITE)
                    (this as? TextView)?.apply {
                        setTextColor(Color.parseColor("#0F172A"))
                        setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 12), dp(activity, 12))
                    }
                }
                override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                    style(super.getView(position, convertView, parent))
                override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                    style(super.getDropDownView(position, convertView, parent))
            }
            setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.WHITE))
            setSelection(mode.type.coerceIn(0, 1))
        }
        cell("波形类型", type)
        fun field(title: String, initial: Number): EditText = EditText(activity).apply {
            textSize = 13f; setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(initial.toString()); cell(title, this)
        }
        val duration = field("疗程分钟（1～99，整数）", mode.durationMinutes)
        val fields = linkedMapOf<String, EditText>()
        listOf("freq" to "载波频率 Hz（0.1～9000，步进0.1）", "pw" to "单相脉宽 μs（50～5,000,000，整数）", "bn" to "簇内周期数（0～1000，整数；0关闭簇）", "bfreq" to "簇频率 Hz（启用簇时0.1～9000，步进0.1）", "on" to "ON μs（0～600,000,000，整数；0连续）", "off" to "OFF μs（0～600,000,000，整数）").forEach { (key, label) ->
            fields[key] = field(label, mode.parameters[key] ?: 0.0)
        }
        fun updateBurstFields() {
            val burst = type.selectedItemPosition == 1
            listOf("bn", "bfreq").forEach { key ->
                fields[key]?.apply {
                    isEnabled = burst
                    alpha = if (burst) 1f else 0.45f
                    if (!burst) setText("0")
                }
            }
        }
        type.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { updateBurstFields() }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        updateBurstFields()
        val status = TextView(activity).apply { text = "ON > 0 时，OFF 须 ≥ 1,000 μs。Tonic 的簇参数固定为0。\n频率、脉宽及簇参数还须满足设备组合时序校验。\n以上为协议允许范围；启动固定为0档，留空保留原参数。"; textSize = 12f; setTextColor(Color.parseColor("#475569")) }
        root.addView(status)
        val dialog = AlertDialog.Builder(activity).setTitle("编辑设备模式 ${mode.id}").setView(root).create()
        var pending = false
        val buttons = mutableListOf<View>()
        fun controls() { (inputs + buttons).forEach { it.isEnabled = !pending }; dialog.setCancelable(!pending); if (!pending) updateBurstFields() }
        fun submit(start: Boolean) {
            if(pending) return
            try {
                check(!controller.isLoopOwned && controller.status.value?.state == TherapyState.IDLE) { "请先停止疗程与闭环，再编辑模式" }
                require(mode.type in 0..1) { "未知波形类型，不能编辑" }
                val changes = mutableMapOf("type" to type.selectedItemPosition.toDouble())
                fields.forEach { (key, input) ->
                    val raw = input.text.toString().trim()
                    if(raw.isNotEmpty()) changes[key] = raw.toDouble()
                }
                if(type.selectedItemPosition==0) { changes["bn"]=0.0;changes["bfreq"]=0.0 }
                val minutes = duration.text.toString().trim().let { if(it.isEmpty()) mode.durationMinutes else it.toInt() }
                Sj01ModeValidation.validate(mode.parameters + changes, minutes)
                pending = true; controls(); status.text = "正在保存并回读…"
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
                scope.launch {
                    try {
                        controller.editDeviceModeConfirmed(mode, changes, minutes, start = start)
                        status.text = "保存已确认，正在刷新列表…"
                        onChanged()
                        dialog.dismiss()
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { status.text = e.message ?: "保存或列表刷新失败，请重试" }
                    finally { pending = false; controls() }
                }
            } catch(e: Exception) {
                status.text = "未保存：${e.message ?: "参数无效"}"
                status.setTextColor(Color.parseColor("#B91C1C"))
                android.widget.Toast.makeText(activity, status.text, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        val save = button(activity, "保存") { submit(false) }
        val start = button(activity, "保存并0档启动") { submit(true) }
        val cancel = button(activity, "取消") { dialog.dismiss() }
        buttons += listOf(save, start, cancel)
        row(activity, root, save, start, cancel)
        val closeOnScope=scope.coroutineContext[Job]?.invokeOnCompletion { activity.runOnUiThread { dialog.dismiss() } }
        dialog.setOnDismissListener { closeOnScope?.dispose();onClosed() }
        dialog.show(); size(activity, dialog)
    }
}
