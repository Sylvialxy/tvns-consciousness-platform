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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initChart()
        initEvent()
        view.findViewById<com.example.platform.sj01.Sj01SessionControls>(R.id.sj01_session_controls).bind(viewLifecycleOwner, mainActivity)

        // 订阅 ViewModel 数据流 (如果有的话)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 假设 viewModel.tvnsData 是一个 StateFlow
                viewModel.tvnsData.collect { (rmssd, lf, hf) ->
                    if (rmssd > 0) addEntry(rmssd.toFloat())
                    if (lf >= 0 && hf > 0) updateLFHFRatio(lf.toFloat(), hf.toFloat())
                    else ratioText.text = "—"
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

        currentView.onIntensityChangeListener = { level ->
            mainActivity.tvnsController.updateIntensity(level.toInt())
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.stimulationDevices.state.collect { state ->
                    currentView.isEnabled = state.selected.ready && !state.busy
                    state.selected.status?.let { currentView.setIntensity(it.intensity.toFloat()) }
                    btnStart.isEnabled = !state.busy && state.selected.ready && state.selected.selectedMode != null
                }
            }
        }
    }

    private fun initChart() {
        // 使用 apply 块配置图表
        lineChart.apply {
            setBackgroundColor(Color.WHITE)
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
                setDrawGridLines(false)
                setDrawLabels(false)
            }
            axisRight.apply {
                setDrawGridLines(false)
                setDrawAxisLine(false)
            }
        }

        // Monitoring starts with an empty chart and is populated only by valid live metrics.
        val entries = ArrayList<Entry>()
        lineChart.setNoDataText("等待有效 HRV 数据")

        dataSet = LineDataSet(entries, "HRV(RMSSD) Over Time").apply {
            color = Color.BLACK
            lineWidth = 3.2f
            setDrawCircles(false)
            setDrawValues(false)
            mode = LineDataSet.Mode.CUBIC_BEZIER
        }

        lineData = LineData(listOf<ILineDataSet>(dataSet))
        lineChart.data = lineData
        lineChart.invalidate()
    }

    /*
    * 这个方法建议封装到 VM 内部
    * */
    private fun addEntry(value: Float) {
        lineData.notifyDataChanged() // 通知数据对象改变
        lineChart.notifyDataSetChanged() // 通知图表控件改变

        val maxCount = 25
        lineChart.setVisibleXRangeMaximum(maxCount.toFloat())

        if (dataSet.entryCount == maxCount) {
            dataSet.removeFirst()
            // 移动所有点的 x 坐标
            for (entry in dataSet.values) {
                entry.x -= 1
            }
        }

        val entry = Entry(dataSet.entryCount.toFloat(), value)
        lineData.addEntry(entry, 0)

        lineChart.moveViewToX(lineData.entryCount.toFloat())
        lineChart.invalidate()
        lineChart.fitScreen()
    }

    private fun updateLFHFRatio(lf: Float, hf: Float) {
        lfhProgressView.setData(lf,hf,false)
        val ratio = lfhProgressView.getRatio()
        // 使用 Kotlin 原生的字符串格式化，%.2f 表示保留两位小数的浮点数
        ratioText.text = "%.2f".format(ratio)
    }

    // --- 刺激控制逻辑 ---
    private fun startIntervention() {
        viewModel.interventionManager.startIntervention()
    }

    private fun stopIntervention() {
        viewModel.interventionManager.stopIntervention()
    }
}
