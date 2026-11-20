package com.example.platform.ui.fragments

import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode
import com.example.platform.logic.heartrate.*
import com.example.platform.sj01.TherapyState
import com.example.platform.tvns.TvnsController
import com.example.platform.ui.widgets.EcgView
import com.example.platform.viewmodel.MainViewModel
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale

class HeartRateLoopFragment : Fragment() {
    private val model by activityViewModels<MainViewModel>()
    private val devices by activityViewModels<com.example.platform.viewmodel.DeviceViewModel>()
    private val activityController get() = (requireActivity() as MainActivity).tvnsController
    private var controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var contentLayout: LinearLayout
    private lateinit var settingsLayout: LinearLayout
    private lateinit var waveform: EcgView
    private lateinit var summary: TextView
    private lateinit var device: TextView
    private lateinit var heartbeatStatus: TextView
    private lateinit var modeInfo: TextView
    private lateinit var logText: TextView
    private lateinit var startButton: Button
    private lateinit var configureButton: Button
    private lateinit var fields: List<EditText>
    private lateinit var intensityInfo: TextView
    private lateinit var decreaseButton: Button
    private lateinit var increaseButton: Button
    private var intensityPlan: LoopIntensityPlan? = null
    private var adjustingLevel = false
    private val modeSelectors = mutableMapOf<Int, Spinner>()
    private val modeSummaries = mutableMapOf<Int, TextView>()
    private var availableModes = emptyList<com.example.platform.sj01.Sj01Mode>()
    private var savedModes = emptyMap<Int, com.example.platform.sj01.Sj01Mode>()
    private var modesLoaded = false
    private lateinit var settingsPreview: TextView
    private var session: HeartRateLoopSession? = null
    private var lease: TvnsController.LoopLease? = null
    private var recorder: HeartRateLoopRecorder? = null
    private var lastFile: File? = null
    private var startup: Job? = null
    private var starting = false
    private val recentEvents = ArrayDeque<String>()
    private var exportFile: File? = null
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val file = exportFile
        if (uri != null && file != null) {
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireContext().contentResolver.openOutputStream(uri)?.use { output ->
                            file.inputStream().use { it.copyTo(output) }
                        } ?: error("无法打开导出位置")
                    }
                    Toast.makeText(context, "闭环记录已导出", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) { showError("导出失败：${error.message}") }
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        if (!controlScope.isActive) controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val context = requireContext()
        contentLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(), 16.dp(), 16.dp(), 24.dp())
        }
        fun text(value: String, size: Float = 15f) = TextView(context).apply {
            text = value; textSize = size; setTextColor(android.graphics.Color.parseColor("#334155"))
            setPadding(0, 6.dp(), 0, 6.dp()); contentLayout.addView(this)
        }
        text("心率反馈闭环", 23f).setTypeface(null, android.graphics.Typeface.BOLD)
        text("基础刺激 A → 心率触发 B → 定时恢复 A", 13f)
        waveform = EcgView(context).apply {
            setSampleRate(250)
            contentLayout.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 150.dp()))
        }
        summary = text("等待开始")
        device = text("刺激设备状态未知")
        heartbeatStatus = text("等待设备通信确认", 12f)
        modeInfo = text("请先在设备配置中核对 A、B 两个已保存模式的参数，再填写编号和档位。开始后立即启动 A。")
        configureButton = button("连接 / 配置刺激设备") { (requireActivity() as MainActivity).connectVNSDevice() }
        settingsLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val settingsButton = button("设置 A / B 与触发规则") {
            if (starting || session?.closed == false) showError("请先停止闭环再修改参数")
            else {
                (settingsLayout.parent as? ViewGroup)?.removeView(settingsLayout)
                settingsLayout.visibility = View.VISIBLE
                showSettingsDialog()
            }
        }
        fields = listOf(
            number("基线合格时长（30～600秒）", "30"),
            number("触发增量（bpm）", "5"),
            number("越阈次数 N（窗口 N+2秒）", "3"),
            number("B 持续时长（秒）", "30"),
            number("冷却时长（秒）", "60"),
            number("恢复增量（须小于触发）", "2"),
            number("恢复持续时长（秒）", "5"),
            number("B 档位", "1"),
            number("A 已保存模式编号", "1"),
            number("A 档位", "1"),
            number("B 已保存模式编号", "")
        )
        arrangeSettings()
        startButton = button("开始闭环（先启动 A）") { begin() }
        intensityInfo = text("运行中可手动调档；降低档位同时限制 A/B 后续档位，0 档结束闭环。")
        decreaseButton = button("降低 1 档（降至 0 时停止闭环）") { adjustLevel(-1) }
        increaseButton = button("提高 1 档") { adjustLevel(1) }
        val stopButton = button("停止刺激并结束闭环") {
            startup?.cancel()
            val active = session
            if (active != null && !active.closed) {
                Toast.makeText(context, "已请求停止，正在等待设备回读确认", Toast.LENGTH_LONG).show()
                active.stop()
            } else {
                val controller = activityController
                controlScope.launch {
                    context?.let { Toast.makeText(it, "正在向设备再次发送停止命令", Toast.LENGTH_SHORT).show() }
                    val feedback = try {
                        val actual = controller.stopAndConfirmManual()
                        "设备已确认停止：模式 ${actual.modeId}，实际 ${actual.intensity} 档"
                    } catch (error: Exception) { "停止未确认：${error.message}" }
                    if (view != null) {
                        summary.text = feedback
                        context?.let { Toast.makeText(it, feedback, Toast.LENGTH_LONG).show() }
                    }
                }
            }
        }
        fun paired(first: View, second: View) {
            val index = contentLayout.indexOfChild(first)
            contentLayout.removeView(first); contentLayout.removeView(second)
            val row = LinearLayout(context)
            row.addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(second, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            contentLayout.addView(row, index)
        }
        decreaseButton.text = "降低 1 档"
        paired(decreaseButton, increaseButton)
        paired(startButton, stopButton)
        paired(configureButton, settingsButton)
        val annotations = mutableListOf<View>()
        val auxiliary = button("辅助记录与诊断 ▸") {
            val expanded = logText.visibility != View.VISIBLE
            annotations.forEach { it.visibility = if (expanded) View.VISIBLE else View.GONE }
            logText.visibility = if (expanded) View.VISIBLE else View.GONE
        }
        annotations += button("标记事件：憋气开始") { session?.annotate("BREATH_HOLD_START") }
        annotations += button("标记事件：恢复呼吸") { session?.annotate("BREATH_HOLD_END") }
        annotations += button("导出本次闭环记录") {
            val file = lastFile
            if (file == null || session?.closed != true) showError("请先结束闭环，再导出记录")
            else { exportFile = file; export.launch(file.name) }
        }
        logText = text("")
        annotations.forEach { it.visibility = View.GONE }
        logText.visibility = View.GONE
        auxiliary.contentDescription = "展开或收起事件标记、导出与诊断日志"
        fun card(title: String, children: List<View>) {
            val index = contentLayout.indexOfChild(children.first())
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(14.dp(), 10.dp(), 14.dp(), 10.dp())
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(android.graphics.Color.WHITE); cornerRadius = 16.dp().toFloat()
                    setStroke(1.dp(), android.graphics.Color.parseColor("#E2E8F0"))
                }
                addView(TextView(context).apply {
                    text = title; textSize = 13f; setTextColor(android.graphics.Color.parseColor("#2563EB"))
                    setTypeface(null, android.graphics.Typeface.BOLD); setPadding(0, 0, 0, 8.dp())
                })
            }
            children.forEach { contentLayout.removeView(it); box.addView(it) }
            contentLayout.addView(box, index, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 12.dp() })
        }
        card("实时心电与闭环状态", listOf(waveform, summary))
        card("刺激设备 · A / B 方案", listOf(device, heartbeatStatus, modeInfo, configureButton.parent as View))
        card("实验控制", listOf(startButton.parent as View, intensityInfo, decreaseButton.parent as View))
        return ScrollView(context).apply { setBackgroundColor(android.graphics.Color.parseColor("#F4F7FC")); addView(contentLayout) }
    }
    private fun arrangeSettings() {
        val cells = fields.map { it.parent as LinearLayout }
        cells.forEach { (it.parent as ViewGroup).removeView(it) }
        settingsLayout.removeAllViews()
        fun section(title: String, indices: List<Int>) {
            val panel = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL; setPadding(10.dp(), 6.dp(), 10.dp(), 8.dp())
                background = panelBackground("#FFFFFF", "#E2E8F0")
            }
            settingsLayout.addView(panel, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=8.dp() })
            panel.addView(TextView(requireContext()).apply {
                text = title; textSize = 13f; setPadding(4.dp(), 0, 0, 4.dp())
                setTextColor(android.graphics.Color.parseColor(if (title.startsWith("B")) "#7C3AED" else "#1D4ED8"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            indices.chunked(3).forEach { group ->
                val row = LinearLayout(requireContext())
                group.forEach { row.addView(cells[it], LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
                panel.addView(row)
            }
            val idIndex = indices.firstOrNull { it == 8 || it == 10 }
            if (idIndex != null) {
                fields[idIndex].visibility=View.GONE
                val spinner=Spinner(android.view.ContextThemeWrapper(requireContext(), android.R.style.Theme_Material_Light_NoActionBar), Spinner.MODE_DROPDOWN).apply {
                    setPopupBackgroundDrawable(panelBackground("#FFFFFF", "#CBD5E1"))
                    if(android.os.Build.VERSION.SDK_INT>=29)isForceDarkAllowed=false
                }
                spinner.isEnabled=false
                spinner.adapter=modeAdapter(listOf("待读取设备模式"))
                cells[idIndex].addView(spinner,LinearLayout.LayoutParams(-1,36.dp()))
                modeSelectors[idIndex]=spinner
                val summary=TextView(requireContext()).apply { text="参数尚未读取";textSize=11f;setTextColor(android.graphics.Color.parseColor("#475569"));setPadding(4.dp(),4.dp(),4.dp(),0) }
                panel.addView(summary);modeSummaries[idIndex]=summary
            }
        }
        section("A  基础刺激 · 基线与等待阶段运行", listOf(8, 9))
        section("B  触发刺激 · 到时恢复 A", listOf(10, 7, 3))
        section("触发与恢复规则", listOf(0, 1, 2, 4, 5, 6))
        settingsPreview=TextView(requireContext()).apply { text="请读取设备模式后选择 A / B";textSize=12f;setTextColor(android.graphics.Color.parseColor("#1D4ED8")) }
        settingsLayout.addView(settingsPreview)
        settingsLayout.addView(TextView(requireContext()).apply {
            text = "模式编号对应设备已保存方案；此处不修改波形。恢复增量须小于触发增量。"
            textSize = 11f; setTextColor(android.graphics.Color.parseColor("#64748B"));setPadding(4.dp(), 0, 4.dp(), 4.dp())
        })
    }
    private fun number(label: String, initial: String): EditText {
        val row = if (settingsLayout.childCount == 0 || (settingsLayout.getChildAt(settingsLayout.childCount - 1) as LinearLayout).childCount == 2) {
            LinearLayout(requireContext()).also { settingsLayout.addView(it) }
        } else settingsLayout.getChildAt(settingsLayout.childCount - 1) as LinearLayout
        val cell = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(4.dp(), 2.dp(), 4.dp(), 2.dp())
            row.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(requireContext()).apply {
                text = when {
                    label.startsWith("基线") -> "合格基线 / 秒"
                    label.startsWith("越阈") -> "窗口越阈次数 N"
                    label.startsWith("恢复增量") -> "恢复增量 / bpm"
                    label.startsWith("恢复持续") -> "恢复持续 / 秒"
                    label.startsWith("冷却") -> "冷却时长 / 秒"
                    label.startsWith("触发增量") -> "触发增量 / bpm"
                    label.contains("模式编号") -> "模式编号"
                    label.contains("档位") -> "强度 / 档"
                    else -> "持续时长 / 秒"
                };textSize = 11f; setTextColor(android.graphics.Color.parseColor("#475569"));setPadding(0,0,0,3.dp())
            })
        }
        return EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            isSingleLine = true; textSize = 16f; setTextColor(android.graphics.Color.parseColor("#0F172A"))
            setPadding(10.dp(), 0, 10.dp(), 0)
            background = panelBackground("#F8FAFC", "#CBD5E1")
            setOnFocusChangeListener { _, focus -> background = panelBackground(if(focus) "#EFF6FF" else "#F8FAFC", if(focus) "#2563EB" else "#CBD5E1") }
            setText(initial); cell.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 36.dp()))
        }
    }
    private fun Int.dp() = (this * resources.displayMetrics.density).toInt()
    private fun panelBackground(fill: String, border: String) = android.graphics.drawable.GradientDrawable().apply {
        setColor(android.graphics.Color.parseColor(fill));cornerRadius=12.dp().toFloat()
        setStroke(1.dp(),android.graphics.Color.parseColor(border))
    }
    private fun showSettingsDialog() {
        val snapshot=fields.map { it.text.toString() };var saved=false
        val dialog=android.app.Dialog(requireContext())
        val root=LinearLayout(requireContext()).apply {
            orientation=LinearLayout.VERTICAL;isFocusableInTouchMode=true;setPadding(16.dp(),14.dp(),16.dp(),14.dp())
            background=panelBackground("#F8FAFC","#E2E8F0")
        }
        root.addView(TextView(requireContext()).apply {
            text="闭环方案设置";textSize=20f;setTypeface(null,android.graphics.Typeface.BOLD);setTextColor(android.graphics.Color.parseColor("#0F172A"))
        })
        root.addView(TextView(requireContext()).apply {
            text="先配置 A / B，再设置触发与恢复条件";textSize=12f;setTextColor(android.graphics.Color.parseColor("#64748B"));setPadding(0,4.dp(),0,10.dp())
        })
        val tabs=LinearLayout(requireContext())
        val tabButtons=mutableListOf<com.google.android.material.button.MaterialButton>()
        fun selectTab(page:Int) {
            for(i in 0..2)settingsLayout.getChildAt(i).visibility=if((page==0 && i<2)||(page==1 && i==2))View.VISIBLE else View.GONE
            tabButtons.forEachIndexed { i,b ->
                b.backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(if(i==page) "#DBEAFE" else "#F1F5F9"))
                b.setTextColor(android.graphics.Color.parseColor(if(i==page) "#1D4ED8" else "#64748B"))
                b.isSelected=i==page
            }
        }
        listOf("A / B 刺激方案","触发与恢复规则").forEachIndexed { i,label ->
            val tab=com.google.android.material.button.MaterialButton(requireContext()).apply {
                text=label;textSize=13f;isAllCaps=false;cornerRadius=10.dp();setOnClickListener { selectTab(i) }
            }
            tabButtons+=tab;tabs.addView(tab,LinearLayout.LayoutParams(0,42.dp(),1f))
        }
        root.addView(tabs);selectTab(0)
        root.addView(settingsLayout)
        val errorText=TextView(requireContext()).apply { textSize=12f;setTextColor(android.graphics.Color.parseColor("#BE123C"));visibility=View.GONE }
        root.addView(errorText)
        val toolsRow=LinearLayout(requireContext())
        fun tool(label:String)=com.google.android.material.button.MaterialButton(requireContext()).apply {
            text=label;textSize=12f;isAllCaps=false;cornerRadius=10.dp()
            setTextColor(android.graphics.Color.parseColor("#1D4ED8"));backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#E8EEF8"))
            toolsRow.addView(this,LinearLayout.LayoutParams(0,40.dp(),1f))
        }
        val reload=tool("重新读取")
        val edit=tool("编辑设备模式")
        root.addView(toolsRow)
        val actions=LinearLayout(requireContext())
        fun action(label:String,primary:Boolean,click:()->Unit)=com.google.android.material.button.MaterialButton(requireContext()).apply {
            text=label;isAllCaps=false;textSize=14f;cornerRadius=12.dp()
            backgroundTintList=android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(if(primary) "#2563EB" else "#E2E8F0"))
            setTextColor(android.graphics.Color.parseColor(if(primary) "#FFFFFF" else "#334155"))
            actions.addView(this,LinearLayout.LayoutParams(0,48.dp(),1f).apply { marginStart=4.dp();marginEnd=4.dp() });setOnClickListener { click() }
        }
        action("取消",false) { dialog.dismiss() }
        action("保存方案",true) {
            try {
                require(modesLoaded) { "请先成功读取设备模式，再保存方案" }
                require(fields.all { it.text.toString().isNotBlank() }) { "请填写全部参数，尤其是 B 模式编号" }
                HeartRateLoopConfig(fields[0].text.toString().toInt(),fields[1].text.toString().toDouble(),fields[2].text.toString().toInt(),fields[3].text.toString().toInt(),fields[4].text.toString().toInt(),fields[5].text.toString().toDouble(),fields[6].text.toString().toInt())
                require(fields[8].text.toString().toInt() in 1..8 && fields[10].text.toString().toInt() in 1..8) { "模式编号须为1～8" }
                require(fields[8].text.toString().toInt()!=fields[10].text.toString().toInt()) { "A、B须使用不同模式编号" }
                require(listOf(7,9).all { fields[it].text.toString().toInt() in 1..activityController.maximumLevel }) { "档位须为1～${activityController.maximumLevel}" }
                savedModes=availableModes.filter { it.id in listOf(fields[8].text.toString().toInt(),fields[10].text.toString().toInt()) }.associateBy { it.id }
                saved=true;dialog.dismiss()
            } catch(e:Exception) { errorText.text=e.message?.takeUnless { it.startsWith("For input") } ?: "请按参数范围填写有效数字";errorText.visibility=View.VISIBLE }
        }
        root.addView(actions)
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels*0.94).toInt().coerceAtMost(640.dp()),ViewGroup.LayoutParams.WRAP_CONTENT)
        root.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        fun refresh() {
            modesLoaded=false;reload.isEnabled=false
            modeSelectors.values.forEach { it.isEnabled=false }
            modeSummaries.values.forEach { it.text="参数待读取，当前摘要无效" }
            settingsPreview.text="正在读取，暂不可保存或开始闭环"
            errorText.text="正在读取设备已保存模式…";errorText.visibility=View.VISIBLE
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val (deviceState,readModes)=activityController.readLoopSetup()
                    val modes=readModes.sortedBy { it.id }
                    if(!dialog.isShowing)return@launch
                    require(modes.size>=2) { "设备仅有一个模式，请先编辑并保存另一个 B 模式" }
                    availableModes=modes
                    val aId=if(savedModes.isEmpty()) deviceState.modeId else fields[8].text.toString().toIntOrNull()
                    val (a,b)=LoopModeSelection.defaults(modes,aId,fields[10].text.toString().toIntOrNull())
                    fields[8].setText(a.id.toString());fields[10].setText(b.id.toString())
                    modeSelectors.forEach { (index,spinner) ->
                        spinner.onItemSelectedListener=null
                        spinner.adapter=modeAdapter(modes.map { "模式 ${it.id} · ${if(it.type==0) "Tonic" else "Burst"}" })
                        spinner.setSelection(modes.indexOfFirst { it.id==fields[index].text.toString().toInt() })
                        spinner.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
                            override fun onNothingSelected(parent:AdapterView<*>?) {}
                            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                                fields[index].setText(modes[position].id.toString());updateSettingsPreview()
                            }
                        }
                        spinner.isEnabled=true
                    }
                    modesLoaded=true;errorText.visibility=View.GONE;updateSettingsPreview()
                } catch(e:Exception) {
                    if(dialog.isShowing) { errorText.text="读取失败：${e.message}。请连接设备后重新读取";errorText.visibility=View.VISIBLE }
                } finally { if(dialog.isShowing)reload.isEnabled=true }
            }
        }
        reload.setOnClickListener { refresh() }
        edit.setOnClickListener { dialog.dismiss();(requireActivity() as MainActivity).connectVNSDevice() }
        fields[3].addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(dialog.isShowing)updateSettingsPreview()}
            override fun afterTextChanged(s:android.text.Editable?){}
        }.also { watcher -> dialog.setOnDismissListener {
            modeSelectors.values.forEach { it.onItemSelectedListener=null }
            fields[3].removeTextChangedListener(watcher)
            if(!saved)fields.zip(snapshot).forEach { (field,value)->field.setText(value) }
        } })
        refresh()
    }
    private fun updateSettingsPreview() {
        val selected=listOf(8,10).map { index -> availableModes.firstOrNull { it.id==fields[index].text.toString().toIntOrNull() } }
        selected.forEachIndexed { i,mode -> modeSummaries[if(i==0)8 else 10]?.text=mode?.let(::modeDescription) ?: "未读取到模式参数" }
        val a=selected[0];val b=selected[1]
        val warning=when {
            a==null || b==null -> "请先读取完整模式"
            a.id==b.id -> "A、B不能选择相同模式编号"
            LoopModeSelection.sameWaveform(a,b) -> "提醒：A/B波形参数相同，编号不同不代表刺激不同"
            else -> ""
        }
        settingsPreview.text="启动 A（${a?.id ?: "--"}）→ 满足心率条件切换 B（${b?.id ?: "--"}）→ ${fields[3].text}秒后恢复 A" + if(warning.isEmpty()) "" else "\n$warning"
    }
    private fun modeAdapter(labels:List<String>)=object:ArrayAdapter<String>(requireContext(),android.R.layout.simple_spinner_item,labels) {
        private fun row(position:Int,dropdown:Boolean)=TextView(requireContext()).apply {
            text=getItem(position);textSize=14f
            setTextColor(android.graphics.Color.parseColor("#0F172A"))
            gravity=android.view.Gravity.CENTER_VERTICAL
            setPadding(10.dp(),6.dp(),10.dp(),6.dp())
            minHeight=if(dropdown)48.dp() else 36.dp()
            maxLines=2
            background=if(dropdown)android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE) else panelBackground("#F1F5F9","#CBD5E1")
            if(android.os.Build.VERSION.SDK_INT>=29)isForceDarkAllowed=false
        }
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=row(position,false)
        override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View=row(position,true)
    }
    private fun modeDescription(mode:com.example.platform.sj01.Sj01Mode):String {
        val p=mode.parameters
        fun n(key:String,scale:Double=1.0)=p[key]?.let {
            val value=it/scale
            if(value==value.toLong().toDouble())value.toLong().toString() else String.format(Locale.US,"%.2f",value).trimEnd('0').trimEnd('.')
        } ?: "未知"
        return "${if(mode.type==0) "Tonic" else "Burst"} · ${n("freq")} Hz · ${n("pw")} μs"+
            (if(mode.type==1) "\n簇频率 ${n("bfreq")} Hz · 每簇 ${n("bn")}周期" else "")+
            "\n开 ${n("on",1e6)}秒 / 关 ${n("off",1e6)}秒 · 设备疗程 ${mode.durationMinutes}分钟"+
            (if(mode.flags and 1 !=0) " · SHAM" else "")
    }
    private fun deviceDescription(value: com.example.platform.sj01.Sj01Status?): String {
        val name = devices.device2Name.value?.takeIf { it.isNotBlank() } ?: "刺激设备"
        return if (value == null) "$name · 未连接 / 状态未知" else
            "$name · ${value.state.label}\n模式 ${value.modeId} · 实际 ${value.intensity} 档 · 剩余 ${value.remainingSeconds} 秒"
    }
    private fun button(label: String, action: () -> Unit): Button = com.google.android.material.button.MaterialButton(requireContext()).apply {
        val primary = label.startsWith("开始") || label.startsWith("停止") || label.startsWith("连接")
        val color = when { label.startsWith("停止") -> "#BE123C"; label.startsWith("开始") -> "#0F766E"; label.startsWith("连接") -> "#2563EB"; else -> "#E8EEF8" }
        backgroundTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(android.graphics.Color.parseColor("#E2E8F0"), android.graphics.Color.parseColor(color)))
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(android.graphics.Color.parseColor("#64748B"), android.graphics.Color.parseColor(if (primary) "#FFFFFF" else "#1E40AF"))))
        cornerRadius = 12.dp(); textSize = 13f; isAllCaps = false
        text = label; contentLayout.addView(this); setOnClickListener { action() }
    }
    override fun onViewCreated(view: View, state: Bundle?) {
        devices.device2Name.observe(viewLifecycleOwner) { device.text = deviceDescription(activityController.status.value) }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.liveWaveform.collect { waveform.addDataList(it.toList()) } }
                launch { model.repository.triggerFlow.collect { if (it != null) session?.sample(it) } }
                launch {
                    activityController.heartbeat.collect {
                        heartbeatStatus.text = it.description().replace("SJ01", "刺激设备")
                        session?.annotate("HEARTBEAT ${it.description()}")
                    }
                }
                launch {
                    activityController.status.collect { value ->
                        device.text = deviceDescription(value)
                        val active = session
                        if (active != null && !active.closed) {
                            active.annotate("DEVICE_STATUS $value")
                            val phase = active.engine.phase
                            if (value == null) active.fault("刺激设备连接失效：${activityController.connectionIssue}")
                            else if (stablePhase(phase)) {
                                val plan = intensityPlan ?: return@collect
                                val expectedMode = if (phase == HeartRateLoopPhase.STIMULATING) plan.triggerId else plan.baseId
                                if (value.state != TherapyState.RUNNING)
                                    active.fault(if(value.remainingSeconds==0) "设备疗程已到期，结束闭环，不自动续疗程" else "刺激已停止或暂停")
                                else if (value.modeId != expectedMode)
                                    active.hardwareModeChanged(value.modeId)
                                else if (value.intensity == 0) {
                                    active.annotate("MANUAL_ZERO_STOP")
                                    active.stop()
                                } else if (value.intensity !in 1..activityController.maximumLevel)
                                    active.fault("设备回报档位超出已确认范围")
                                else if (value.intensity != plan.level(value.modeId)) {
                                    plan.confirmed(value.modeId, value.intensity)
                                    active.annotate("LEVEL_OBSERVED mode=${value.modeId} level=${value.intensity}")
                                }
                            }
                        }
                        render()
                    }
                }
            }
        }
        render()
    }
    private fun begin() {
        if (starting || session?.closed == false) return
        val config: HeartRateLoopConfig
        val level: Int
        try {
            require(savedModes.isNotEmpty()) { "请先打开方案设置，读取设备模式并保存 A/B 方案" }
            require(fields[10].text.toString().trim().isNotEmpty()) { "请填写触发刺激 B 的模式编号" }
            config = HeartRateLoopConfig(
                fields[0].text.toString().toInt(), fields[1].text.toString().toDouble(),
                fields[2].text.toString().toInt(), fields[3].text.toString().toInt(),
                fields[4].text.toString().toInt(), fields[5].text.toString().toDouble(),
                fields[6].text.toString().toInt(), continuousBase = true, windowVoting = true, qualityGraceSeconds = 10)
            level = fields[7].text.toString().toInt()
            require(level in 1..activityController.maximumLevel) { "档位必须为 1～${activityController.maximumLevel}" }
            require(fields[9].text.toString().toInt() in 1..activityController.maximumLevel) { "基础刺激档位无效" }
            require(fields[8].text.toString().toInt() in 1..8 && fields[10].text.toString().toInt() in 1..8) { "模式编号必须为 1～8" }
            require(fields[8].text.toString().toInt() != fields[10].text.toString().toInt()) { "请为 A、B 选择不同的模式编号" }
        } catch (error: Exception) { showError("配置无效：${error.message}"); return }
        starting = true; render()
        startup = viewLifecycleOwner.lifecycleScope.launch {
            val controller = activityController
            var acquired: TvnsController.LoopLease? = null
            try {
                val baseId = fields[8].text.toString().toInt()
                val baseLevel = fields[9].text.toString().toInt()
                val triggerId = fields[10].text.toString().toInt()
                val modes = controller.readModes()
                val baseMode = modes.firstOrNull { it.id == baseId } ?: error("基础模式 A 不存在")
                val triggerMode = modes.firstOrNull { it.id == triggerId } ?: error("触发模式 B 不存在")
                require(savedModes[baseId]==baseMode && savedModes[triggerId]==triggerMode) { "设备模式参数已变化，请重新读取并核对方案" }
                val deviceLease = controller.acquireLoop().copy(modeId = triggerId)
                acquired = deviceLease
                if (!(requireActivity() as MainActivity).ensureExperimentCollection()) error("腕表采集未启动")
                model.repository.switchMode(AppMode.HEART_RATE_TRIGGER)
                model.repository.clearData()
                val descriptions = "A=$baseMode; level=$baseLevel; B=$triggerMode; level=$level; baseline=under_A"
                val recording = HeartRateLoopRecorder(requireContext(), config, descriptions, level)
                recorder = recording; lastFile = recording.file; lease = deviceLease
                val plan = LoopIntensityPlan(baseId, baseLevel, triggerId, level)
                intensityPlan = plan
                recentEvents.clear()
                modeInfo.text = "A：模式 $baseId · $baseLevel 档；B：模式 $triggerId · $level 档。基线在 A 刺激期间建立。"
                val endpoint = object : HeartRateLoopEndpoint {
                    private fun observeBeforeSwitch(state: com.example.platform.sj01.Sj01Status) {
                        if (state.state == TherapyState.RUNNING) {
                            require(state.intensity in 1..controller.maximumLevel) { "设备已调至零档或回报档位无效" }
                            if (state.intensity != plan.level(state.modeId)) {
                                plan.confirmed(state.modeId, state.intensity)
                                session?.annotate("LEVEL_BEFORE_SWITCH mode=${state.modeId} level=${state.intensity}")
                            }
                        }
                    }
                    override suspend fun baseConfirmed() {
                        controller.switchLoopModeConfirmed(deviceLease, baseId, baseLevel, ::observeBeforeSwitch,
                            trace = { session?.annotate(it) }) { plan.level(baseId) }
                        if (session?.engine?.phase == HeartRateLoopPhase.PREPARING) model.repository.clearData()
                    }
                    override suspend fun startConfirmed() = controller.switchLoopModeConfirmed(deviceLease, triggerId, level, ::observeBeforeSwitch,
                        trace = { session?.annotate(it) }) { plan.level(triggerId) }
                    override fun cancelPendingStart() = controller.cancelLoopStart(deviceLease)
                    override suspend fun stopConfirmed() {
                        try {
                            controller.stopLoopConfirmed(deviceLease)
                            context?.let { Toast.makeText(it, "设备已回读确认停止", Toast.LENGTH_LONG).show() }
                        } catch (error: Exception) {
                            context?.let { Toast.makeText(it, "停止未确认，请使用设备停止键：${error.message}", Toast.LENGTH_LONG).show() }
                            throw error
                        }
                    }
                    override fun release() {
                        controller.releaseLoop(deviceLease)
                        recording.close()
                        if (lease === deviceLease) lease = null
                    }
                }
                session = HeartRateLoopSession(HeartRateLoop(config), endpoint, controlScope,
                    SystemClock::elapsedRealtime, { event, sample, engine ->
                        recording.write(event, sample, engine)
                        if (event != "ECG_FEATURE" && !event.startsWith("DEVICE_STATUS")) {
                            recentEvents.addLast(event)
                            while (recentEvents.size > 12) recentEvents.removeFirst()
                        }
                    }, ::render)
                session!!.start()
                val current = session!!
                controlScope.launch {
                    while (!current.closed) { delay(100); current.tick() }
                    if (this@HeartRateLoopFragment.view == null) controlScope.cancel()
                }
            } catch (error: Exception) {
                acquired?.let { controller.releaseLoop(it) }
                if (error !is CancellationException) showError("无法开始闭环：${error.message}")
            } finally { starting = false; render() }
        }
    }
    private fun stablePhase(phase: HeartRateLoopPhase) = phase in setOf(
        HeartRateLoopPhase.BASELINE, HeartRateLoopPhase.ARMED, HeartRateLoopPhase.STIMULATING,
        HeartRateLoopPhase.COOLDOWN, HeartRateLoopPhase.RECOVERY)

    private fun adjustLevel(delta: Int) {
        val active = session ?: return
        val owned = lease ?: return
        val plan = intensityPlan ?: return
        val state = activityController.status.value ?: return
        if (active.closed || adjustingLevel || !stablePhase(active.engine.phase)) return
        val target = state.intensity + delta
        if (target <= 0) { active.annotate("MANUAL_ZERO_STOP"); active.stop(); return }
        if (target > activityController.maximumLevel) return
        adjustingLevel = true; render()
        controlScope.launch {
            try {
                active.annotate("LEVEL_REQUEST mode=${state.modeId} level=$target")
                activityController.adjustLoopIntensityConfirmed(owned, state.modeId, target) {
                    plan.confirmed(state.modeId, target)
                }
                active.annotate("LEVEL_ACK mode=${state.modeId} level=$target")
            } catch (error: Exception) {
                if (!active.closed && stablePhase(active.engine.phase)) active.fault("调档未确认：${error.message}")
            } finally { adjustingLevel = false; render() }
        }
    }
    private fun render() {
        if (view == null || !::summary.isInitialized) return
        val active = session
        val engine = active?.engine
        val busy = starting || active?.closed == false
        fields.forEach { it.isEnabled = !busy }
        settingsLayout.visibility = if (busy) View.GONE else View.VISIBLE
        configureButton.isEnabled = !busy
        startButton.isEnabled = !busy
        val state = activityController.status.value
        val adjustable = active != null && !active.closed && stablePhase(active.engine.phase) &&
            !adjustingLevel && state?.state == TherapyState.RUNNING
        decreaseButton.isEnabled = adjustable
        increaseButton.isEnabled = adjustable && (state?.intensity ?: 0) < activityController.maximumLevel
        intensityPlan?.let { plan ->
            intensityInfo.text = "实际 ${state?.intensity ?: "--"} 档 · 后续 A ${plan.level(plan.baseId)} 档 / B ${plan.level(plan.triggerId)} 档\n" +
                if (adjustingLevel) "调档中，等待设备确认" else "降低档位同时限制 A/B 后续档位；0 档结束闭环。"
            modeInfo.text = "A：模式 ${plan.baseId} · ${plan.level(plan.baseId)} 档；B：模式 ${plan.triggerId} · ${plan.level(plan.triggerId)} 档。基线在 A 刺激期间建立。"
        }
        if (engine == null) return
        val sample = active.latestSample
        fun format(value: Double?) = value?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
        val remaining = ((engine.deadlineMs - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999) / 1000
        val countdown = if (engine.phase in setOf(HeartRateLoopPhase.STIMULATING, HeartRateLoopPhase.COOLDOWN))
            " · 剩余 $remaining 秒" else ""
        summary.text = "${engine.phase.label}$countdown\n" +
            "心率 ${format(sample?.heartRate)} bpm · 基线 ${format(engine.baseline)} bpm\n" +
            "触发阈值 ${format(engine.baseline?.plus(engine.config.riseBpm))} bpm · RMSSD ${format(sample?.rmssd)} ms\n" +
            "${engine.detail.replace("SJ01", "刺激设备")}\n" +
            (sample?.qualityIssue?.let { "ECG 质控：$it（不参与触发）\n" } ?: "") +
            (sample?.rmssdStatus?.let { "RMSSD：$it\n" } ?: "") +
            "触发次数 ${engine.triggerCount}"
        logText.text = recentEvents.joinToString("\n") + (lastFile?.let { "\n记录文件 ${it.name}" } ?: "")
    }
    private fun showError(value: String) {
        if (view != null && ::summary.isInitialized) summary.text = value
        context?.let { Toast.makeText(it, value, Toast.LENGTH_LONG).show() }
    }
    override fun onPause() {
        startup?.cancel()
        session?.stop()
        super.onPause()
    }
    override fun onDestroyView() {
        session?.stop()
        if (session == null || session?.closed == true) controlScope.cancel()
        super.onDestroyView()
    }
}
