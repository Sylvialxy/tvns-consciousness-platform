package com.example.platform.ui.fragments

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.ui.widgets.IntensityStepperView

import com.example.platform.ui.widgets.LfhProgressView
import com.example.platform.viewmodel.MainViewModel
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch


class TVNSFragment : Fragment(R.layout.fragment_tvns) {

    private val viewModel : MainViewModel by activityViewModels()
    // 3. 快捷获取 MainActivity 的属性，避免在 onAttach 中手动强转
    private val mainActivity: MainActivity
        get() = requireActivity() as MainActivity

    // 视图控件
    private lateinit var liveEcg:com.example.platform.ui.widgets.EcgView
    private lateinit var ratioText: TextView
    private lateinit var lfhProgressView: LfhProgressView
    private lateinit var btnReturn: MaterialButton
    private lateinit var btnStart: MaterialButton
    private lateinit var btnStop: MaterialButton
    private lateinit var currentView: IntensityStepperView

    // 图表数据
    private lateinit var strategyStatus:TextView
    private lateinit var strategyRecords:TextView
    private val exportRecord=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if(uri!=null) {
            val file=viewModel.interventionManager.lastRecordFile
            if(file!=null)runCatching { requireContext().contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } } }
                .onFailure { android.widget.Toast.makeText(context,"导出失败：${it.message}",android.widget.Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        liveEcg=view.findViewById(R.id.live_ecg_preview)
        liveEcg.setSampleRate(250)
        val details=(view.findViewById<android.view.ViewGroup>(R.id.rmssd_card).getChildAt(0) as android.widget.LinearLayout)
        strategyStatus=TextView(requireContext()).apply { textSize=14f;setTextColor(Color.rgb(29,78,216));setPadding(0,10,0,10) }
        strategyRecords=TextView(requireContext()).apply { textSize=12f;visibility=View.GONE;setTextColor(Color.rgb(71,85,105)) }
        strategyStatus.maxLines=3
        details.addView(com.example.platform.ui.widgets.LiveMetricsView(this),0)
        details.addView(strategyStatus)
        val tools=android.widget.LinearLayout(requireContext())
        fun tool(title:String)=MaterialButton(requireContext()).apply {
            text=title;isAllCaps=false;textSize=12f
            setTextColor(Color.rgb(29,78,216))
            backgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(219,234,254))
            cornerRadius=(10*resources.displayMetrics.density).toInt()
            tools.addView(this,android.widget.LinearLayout.LayoutParams(0,(40*resources.displayMetrics.density).toInt(),1f))
        }
        val recordButton=tool("记录与指标 ▸")
        val exportButton=tool("导出记录").apply { visibility=View.GONE }
        exportButton.setOnClickListener {
            val file=viewModel.interventionManager.lastRecordFile
            if(file!=null && !viewModel.interventionManager.running.value)exportRecord.launch(file.name)
            else android.widget.Toast.makeText(context,"请先结束干预，再导出记录",android.widget.Toast.LENGTH_SHORT).show()
        }
        details.addView(tools)
        val recordScroll=android.widget.ScrollView(requireContext()).apply {
            visibility=View.GONE
            addView(strategyRecords);strategyRecords.visibility=View.VISIBLE
        }
        details.addView(recordScroll,android.widget.LinearLayout.LayoutParams(-1,(100*resources.displayMetrics.density).toInt()))
        recordButton.setOnClickListener {
            val expanded=recordScroll.visibility!=View.VISIBLE
            recordScroll.visibility=if(expanded)View.VISIBLE else View.GONE
            exportButton.visibility=recordScroll.visibility
            view.findViewById<View>(R.id.extra_metrics).visibility=recordScroll.visibility
            recordButton.text=if(expanded)"记录与指标 ▾" else "记录与指标 ▸"
        }
        initEvent()
        view.findViewById<View>(R.id.btn_sj01_config).setOnClickListener {
            mainActivity.showDeviceFragment()
        }
        view.findViewById<View>(R.id.btn_strategy_config).setOnClickListener {
            if(!viewModel.interventionManager.running.value)mainActivity.showPresetFragment()
            else android.widget.Toast.makeText(context,"请先停止干预再修改策略",android.widget.Toast.LENGTH_SHORT).show()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while(true) {
                    val wrist=if(mainActivity.isWristbandReady()) if(mainActivity.isWristbandCollecting()) "腕表：采集中" else "腕表：已就绪" else "腕表：未就绪"
                    val stim=mainActivity.tvnsController.status.value
                    view.findViewById<TextView>(R.id.strategy_connection_status).text="$wrist · 刺激器：${stim?.state?.label ?: "未连接"}"
                    refreshPresentation()
                    kotlinx.coroutines.delay(1000)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.message.collect {
                    if(!viewModel.interventionManager.running.value) view.findViewById<TextView>(R.id.sj01_operation_status).text = it
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.status.collect { state ->

                    btnStop.isEnabled = viewModel.interventionManager.running.value || state != null
                    refreshPresentation()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.interventionManager.presentation.collect {
                    view.findViewById<TextView>(R.id.sj01_operation_status).text=it
                    strategyStatus.text=it
                    refreshPresentation()
                } }
                launch { viewModel.interventionManager.records.collect { strategyRecords.text=it.joinToString("\n") } }
                launch { viewModel.interventionManager.running.collect { busy ->
                    refreshPresentation()
                    btnStop.isEnabled=busy || mainActivity.tvnsController.status.value!=null
                } }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.liveWaveform.collect { liveEcg.addDataList(it.toList()) }
            }
        }
        // 订阅 ViewModel 数据流 (如果有的话)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 假设 viewModel.tvnsData 是一个 StateFlow
                viewModel.tvnsData.collect { (rmssd, lf, hf) ->
                    updateLFHFRatio(lf.toFloat(),hf.toFloat())
                }
            }
        }
    }

    private fun initView(view: View) {
        ratioText = view.findViewById(R.id.ratio_text)
        lfhProgressView = view.findViewById(R.id.lfh_progress_view)
        currentView = view.findViewById(R.id.current_view)

        btnReturn = view.findViewById(R.id.btn_return)
        btnStart = view.findViewById(R.id.btn_start)
        btnStop = view.findViewById(R.id.btn_stop)
    }

    private fun initEvent() {
        btnReturn.setOnClickListener { parentFragmentManager.popBackStack() }
        // 外部按钮只控制输出，不控制参数。
        btnStart.setOnClickListener { startIntervention() }
        btnStop.setOnClickListener{ stopIntervention() }

        currentView.onIntensityChangeListener = { value -> viewModel.interventionManager.updateIntensity(value.toInt()) }
    }

    private fun refreshPresentation() {
        val root=view ?: return
        if(!::currentView.isInitialized)return
        val manager=viewModel.interventionManager
        val state=mainActivity.tvnsController.status.value
        val config=manager.selectedConfig
        val busy=manager.running.value
        val switching=manager.switching.value
        val wristReady=mainActivity.isWristbandReady()
        val adjustable=busy && !switching && manager.activeParameter.value!=null && state?.state==com.example.platform.sj01.TherapyState.RUNNING
        currentView.setMaximum(mainActivity.tvnsController.maximumLevel)
        currentView.setIntensity(state?.intensity?.toFloat())
        currentView.setPending(manager.adjusting.value)
        currentView.isEnabled=adjustable
        btnStart.isEnabled=!awaitingEcg && !busy && config!=null && wristReady && state?.state==com.example.platform.sj01.TherapyState.IDLE
        root.findViewById<View>(R.id.btn_strategy_config).isEnabled=!busy && !awaitingEcg
        val name=when(config) {
            is com.example.platform.logic.strategy.InterventionConfig.Fixed -> "固定参数"
            is com.example.platform.logic.strategy.InterventionConfig.Threshold -> "阈值法"
            is com.example.platform.logic.strategy.InterventionConfig.Trend -> "趋势法"
            else -> "未配置策略"
        }
        val hint=when {
            awaitingEcg -> "等待腕表实时心电数据"
            busy -> manager.presentation.value
            !wristReady -> "请在设备管理中连接腕表"
            state==null -> "请在设备管理中连接刺激设备"
            config==null -> "请先保存策略配置"
            startupIssue!=null -> startupIssue!!
            state.state!=com.example.platform.sj01.TherapyState.IDLE -> "设备已有疗程，请先停止"
            else -> manager.presentation.value
        }
        strategyStatus.text="$name · $hint"
        val now=android.os.SystemClock.elapsedRealtime()
        val received=mainActivity.lastWristbandFrameAtMs
        val age=if(received>0) (now-received).coerceAtLeast(0) else null
        val live=viewModel.repository.triggerFlow.value
        val hr=live?.heartRate?.takeIf { live.qualityIssue==null && now-live.receivedAtMs in 0..3000 && age!=null && age<=3000 }
        val reception=when {
            !wristReady -> "腕表未就绪"
            !mainActivity.isWristbandCollecting() -> "尚未开始采集"
            age==null -> "等待首包心电"
            age<=3000 -> "最近收到数据：${age/1000}秒前"
            else -> "数据接收中断：${age/1000}秒未更新"
        }
        root.findViewById<TextView>(R.id.live_ecg_status).text="心率 ${hr?.let { "%.1f".format(it) } ?: "—"} bpm · $reception"+
            if(hr==null && age!=null && age<=3000) " · 心率计算中" else ""
        val buffered=viewModel.repository.bufferedWindowSeconds
        val metric=viewModel.repository.metricsFlow.value
        val valid=metric.rmssd>0 && android.os.SystemClock.elapsedRealtime()-metric.calculatedAtMs in 0..3000
        val window=com.example.platform.ecg.EcgDataRepository.FEEDBACK_WINDOW_SECONDS
        root.findViewById<TextView>(R.id.rmssd_placeholder).text=when {
            !wristReady -> "连接腕表后采集 · 60秒窗口"
            !mainActivity.isWristbandCollecting() -> "开始采集后计算 · 60秒窗口"
            valid -> "60秒滚动计算 · 每秒更新"
            buffered<window -> "采集心电 · 还需${window-buffered}秒"
            else -> "窗口已满 · 等待有效RMSSD"
        }
        fun number(value:Double?)=value?.let { "%.1f".format(it) } ?: "—"
        val baseline=manager.baselineRmssd.value
        root.findViewById<TextView>(R.id.metric_rmssd).text="当前 RMSSD\n${number(metric.rmssd.takeIf { valid })} ms"
        val trend=manager.trendProgress.value
        val middle=root.findViewById<TextView>(R.id.metric_baseline)
        val right=root.findViewById<TextView>(R.id.metric_threshold)
        middle.visibility=View.VISIBLE
        right.visibility=View.VISIBLE
        when(config) {
            is com.example.platform.logic.strategy.InterventionConfig.Trend -> {
                middle.text="快慢均线差\n${trend.differenceMs?.let { "%+.2f".format(it) } ?: "—"} ms"
                right.text="判定进度\n${if(!busy) "未运行" else if(trend.ready) if(valid) "已就绪" else "等待有效值" else "${trend.samples}/60 个有效值"}"
                root.findViewById<TextView>(R.id.rmssd_placeholder).text=when {
                    !busy -> "开始后先采集60秒心电，再积累趋势值"
                    !valid -> root.findViewById<TextView>(R.id.rmssd_placeholder).text.toString()
                    !trend.ready -> "积累趋势值 ${trend.samples}/60 · 有效值每秒更新"
                    else -> "均线差 > +0.5 ms 转维持型，< −0.5 ms 转增强型"
                }
            }
            is com.example.platform.logic.strategy.InterventionConfig.Threshold -> {
                middle.text="基线\n${number(baseline)} ms"
                right.text="判定阈值\n${number(baseline?.times(1.2))} ms"
            }
            is com.example.platform.logic.strategy.InterventionConfig.Fixed -> {
                middle.text="固定参数\n不参与反馈切换"
                right.visibility=View.GONE
            }
            else -> {
                middle.text="请先配置策略"
                right.visibility=View.GONE
            }
        }
        fun card(id:Int,title:String,param:com.example.platform.tvns.StimParam?,role:Int) {
            val text=root.findViewById<TextView>(id)
            val active=adjustable && manager.activeParameter.value==role
            text.text=if(param==null) "$title\n未配置" else "$title · ${if(active) "运行中" else if(switching) "切换中" else "待运行"}\n${param.mode} · ${param.freq} Hz · ${param.pulseWidth} μs"
            text.background=android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor(if(active) "#EFF6FF" else "#F1F5F9"));cornerRadius=10*resources.displayMetrics.density
                setStroke(resources.displayMetrics.density.toInt().coerceAtLeast(1),Color.parseColor(if(active) "#2563EB" else "#E2E8F0"))
            }
            text.setTextColor(Color.parseColor(if(active) "#1D4ED8" else "#64748B"))
        }
        val first=when(config) { is com.example.platform.logic.strategy.InterventionConfig.Fixed -> config.param;is com.example.platform.logic.strategy.InterventionConfig.Threshold -> config.enhancedParam;is com.example.platform.logic.strategy.InterventionConfig.Trend -> config.enhancedParam;else -> null }
        val second=when(config) { is com.example.platform.logic.strategy.InterventionConfig.Threshold -> config.maintenanceParam;is com.example.platform.logic.strategy.InterventionConfig.Trend -> config.maintenanceParam;else -> null }
        card(R.id.parameter_primary,if(config is com.example.platform.logic.strategy.InterventionConfig.Fixed) "固定参数" else "增强型",first,0)
        card(R.id.parameter_maintenance,"维持型",second,1)
        root.findViewById<View>(R.id.parameter_maintenance).visibility=if(second==null)View.GONE else View.VISIBLE
        root.findViewById<TextView>(R.id.sj01_device_status).text=if(switching)"参数切换中 · 等待设备回读" else if(state==null) "" else if(manager.adjusting.value)"调档中 · 请等待设备确认" else when {
            state.state==com.example.platform.sj01.TherapyState.IDLE -> "设备待机，尚未启动刺激"
            state.state==com.example.platform.sj01.TherapyState.PAUSED -> "设备已暂停"
            state.intensity==0 -> "模式 ${state.modeId} · 运行中 · 0档无输出"
            else -> "模式 ${state.modeId} · 运行中 · 设备回读${state.intensity}档"
        }
    }
    private fun updateLFHFRatio(lf: Float, hf: Float) {
        if (!lf.isFinite() || !hf.isFinite() || lf <= 0f || hf <= 0f) {
            lfhProgressView.setData(0f, 0f, false)
            ratioText.text = "--（等待有效 5 分钟窗口）"
            return
        }
        lfhProgressView.setData(lf,hf,false)
        val ratio = lfhProgressView.getRatio()
        // 使用 Kotlin 原生的字符串格式化，%.2f 表示保留两位小数的浮点数
        ratioText.text = "%.2f".format(ratio)
    }

    // --- 刺激控制逻辑 ---
    private var startupIssue:String?=null
    private var awaitingJob:kotlinx.coroutines.Job?=null
    private var awaitingEcg=false
    private fun startIntervention() {
        if(awaitingEcg || viewModel.interventionManager.running.value)return
        if(!mainActivity.ensureExperimentCollection())return
        startupIssue=null
        awaitingEcg=true;btnStart.isEnabled=false
        awaitingJob=viewLifecycleOwner.lifecycleScope.launch {
            try {
                strategyStatus.text="腕表已就绪，正在等待实时心电数据…"
                kotlinx.coroutines.withTimeout(10000) {
                    while(android.os.SystemClock.elapsedRealtime()-mainActivity.lastWristbandFrameAtMs !in 0..3000 || mainActivity.lastWristbandFrameAtMs==0L)
                        kotlinx.coroutines.delay(100)
                }
                viewModel.interventionManager.startIntervention(currentView.getIntensity().toInt(),
                    java.io.File(requireContext().filesDir,"strategy_${System.currentTimeMillis()}.log"))
            } catch(e:kotlinx.coroutines.TimeoutCancellationException) {
                startupIssue="腕表已连接，但尚未收到心电数据；请检查采集状态后重试"
                strategyStatus.text=startupIssue
            } finally {
                awaitingEcg=false
                if(this@TVNSFragment.view!=null)refreshPresentation()
            }
        }
    }

    private fun stopIntervention() {
        awaitingJob?.cancel();awaitingJob=null
        if(awaitingEcg) { startupIssue="已取消启动";strategyStatus.text=startupIssue }
        if(viewModel.interventionManager.running.value) viewModel.interventionManager.stopIntervention()
        else mainActivity.tvnsController.stop()
    }
}
