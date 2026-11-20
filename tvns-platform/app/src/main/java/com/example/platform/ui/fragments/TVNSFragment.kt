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
import com.example.platform.ui.widgets.CurrentView

import com.example.platform.ui.widgets.LfhProgressView
import com.example.platform.viewmodel.MainViewModel
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch


class TVNSFragment : Fragment(R.layout.fragment_tvns) {

    private val viewModel : MainViewModel by activityViewModels()
    // 3. 快捷获取 MainActivity 的属性，避免在 onAttach 中手动强转
    private val mainActivity: MainActivity
        get() = requireActivity() as MainActivity

    // 视图控件
    private lateinit var lineChart: LineChart
    private lateinit var ratioText: TextView
    private lateinit var lfhProgressView: LfhProgressView
    private lateinit var btnReturn: MaterialButton
    private lateinit var btnStart: MaterialButton
    private lateinit var btnStop: MaterialButton
    private lateinit var currentView: CurrentView

    // 图表数据
    private lateinit var lineData: LineData
    private lateinit var dataSet: LineDataSet
    private var chartStartedAtMs = 0L

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initChart()
        initEvent()
        view.findViewById<View>(R.id.btn_sj01_config).setOnClickListener {
            com.example.platform.sj01.Sj01Panel.show(mainActivity, mainActivity.tvnsController)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.message.collect {
                    view.findViewById<TextView>(R.id.sj01_operation_status).text = it
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.status.collect { state ->
                    currentView.isEnabled = state != null
                    btnStart.isEnabled = state != null && state.state == com.example.platform.sj01.TherapyState.IDLE
                    btnStop.isEnabled = state != null
                    view.findViewById<TextView>(R.id.sj01_device_status).text =
                        if (state == null) "刺激设备 未就绪，请先连接设备" else
                            "${state.state.label} · 模式 ${state.modeId} · 实际 ${state.intensity} 档 · 剩余 ${state.remainingSeconds} 秒"
                    if (state != null) currentView.setIntensity(state.intensity.toFloat())
                }
            }
        }

        // 订阅 ViewModel 数据流 (如果有的话)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 假设 viewModel.tvnsData 是一个 StateFlow
                viewModel.tvnsData.collect { (rmssd, lf, hf) ->
                    addEntry(rmssd.toFloat())
                    updateLFHFRatio(lf.toFloat(),hf.toFloat())
                }
            }
        }
    }

    private fun initView(view: View) {
        lineChart = view.findViewById(R.id.line_chart)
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

        // 1. 初始化监听器
        currentView.onIntensityChangeListener = { intensityMa ->
            // 用户调整了电流 (例如 1.5 mA)
            // 步骤A: 转换为协议需要的整数值 (假设 1.0mA = 10)
            // 具体转换系数请根据 StimParam 定义或硬件协议修改
            val intensityInt = intensityMa.toInt()
            // 步骤B: 通过 Controller 发送指令
            // 这里的 updateIntensity 是我们之前在 TvnsController 中实现的单指令方法
            viewModel.interventionManager.updateIntensity(intensityInt)

            // 可选：记录日志
            // Log.d("TvnsFragment", "用户调整电流: $intensityMa mA -> cmd: $intensityInt")
        }
    }

    private fun initChart() {
        // 使用 apply 块配置图表
        lineChart.apply {
            setBackgroundColor(Color.rgb(248, 250, 252))
            setNoDataTextColor(Color.rgb(100, 116, 139))
            setVisibleXRangeMaximum(400f)
            isDoubleTapToZoomEnabled = false
            description.isEnabled = false
            isDragEnabled = false
            isHighlightPerTapEnabled = false
            axisRight.textColor = Color.WHITE
            xAxis.textColor = Color.WHITE
            setScaleEnabled(false)

            xAxis.apply {
                setDrawAxisLine(false)
                setDrawLabels(false)
                setDrawGridLines(false)
            }
            axisLeft.apply {
                setDrawAxisLine(false)
                setDrawGridLines(true)
                gridColor = Color.rgb(226, 232, 240)
                textColor = Color.rgb(100, 116, 139)
                axisMinimum = 0f
                setDrawLabels(true)
            }
            axisRight.apply {
                setDrawGridLines(false)
                setDrawAxisLine(false)
            }
        }

        // Only measured values may appear in the research chart.
        val entries = ArrayList<Entry>()
        lineChart.setNoDataText("等待有效 RMSSD 数据（5 分钟窗口）")
        chartStartedAtMs = android.os.SystemClock.elapsedRealtime()

        dataSet = LineDataSet(entries, "实测 RMSSD（ms）· 5 分钟窗口").apply {
            color = Color.rgb(37, 99, 235)
            lineWidth = 2.2f
            setDrawCircles(true)
            circleRadius = 2f
            setCircleColor(Color.rgb(37, 99, 235))
            setDrawCircleHole(false)
            setDrawFilled(true)
            fillColor = Color.rgb(191, 219, 254)
            fillAlpha = 65
            setDrawValues(false)
            mode = LineDataSet.Mode.LINEAR
        }

        lineData = LineData(listOf<ILineDataSet>(dataSet))
        lineChart.data = lineData
        lineChart.invalidate()
    }

    /*
    * 这个方法建议封装到 VM 内部
    * */
    private fun addEntry(value: Float) {
        if (!value.isFinite() || value <= 0f) {
            dataSet.clear()
            lineData.notifyDataChanged()
            lineChart.notifyDataSetChanged()
            lineChart.invalidate()
            return
        }
        lineData.notifyDataChanged() // 通知数据对象改变
        lineChart.notifyDataSetChanged() // 通知图表控件改变

        val maxCount = 25
        lineChart.setVisibleXRangeMaximum(maxCount.toFloat())

        if (dataSet.entryCount >= maxCount) {
            dataSet.removeFirst()
        }

        val elapsedSeconds = (android.os.SystemClock.elapsedRealtime() - chartStartedAtMs) / 1000f
        val entry = Entry(elapsedSeconds, value)
        lineData.addEntry(entry, 0)
        lineData.notifyDataChanged()
        lineChart.notifyDataSetChanged()

        lineChart.moveViewToX(elapsedSeconds)
        lineChart.invalidate()
        lineChart.fitScreen()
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
    private fun startIntervention() {
        viewModel.interventionManager.startIntervention(currentView.getIntensity().toInt())
    }

    private fun stopIntervention() {
        viewModel.interventionManager.stopIntervention()
    }
}
