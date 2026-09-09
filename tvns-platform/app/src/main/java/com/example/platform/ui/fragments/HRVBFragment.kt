package com.example.platform.ui.fragments

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Color
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.viewmodel.MainViewModel
import com.example.platform.logic.AppMode
import com.example.platform.utils.Constants
import com.example.platform.utils.Preset
import com.example.platform.utils.SettingUtil
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Random

/*
* HRV Biofeedback page, including music, anim for breathing and visualized HRV.
* */
class HRVBFragment : Fragment() {

    // 获取 Activity 级别的 ViewModel
    private val viewModel: MainViewModel by activityViewModels()
    private lateinit var mainActivity: MainActivity

    // ============================= breathing circle animation ==================
    private lateinit var statusText: TextView
    private lateinit var notionText: TextView
    private lateinit var coherenceText: TextView
    private lateinit var outerCircleView: View
    private lateinit var innerCircleView: View

    private lateinit var animationInhaleText: Animation
    private lateinit var animationExhaleText: Animation
    private lateinit var animationInhaleInnerCircle: Animation
    private lateinit var animationExhaleInnerCircle: Animation

    // ============================= music player ================================
    private var mediaPlayer: MediaPlayer? = null

    // ============================= dynamic HRV and chart =======================
    private lateinit var lineChart: LineChart
    private var lineData: LineData? = null
    private var dataSet: LineDataSet? = null

    // ============================ before and after switch ======================
    private val handler = Handler(Looper.getMainLooper())

    override fun onAttach(context: Context) {
        super.onAttach(context)
        mainActivity = context as MainActivity
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_hrvb, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initChart()
        initSound()
        initAnim()

        // 使用协程收集 ViewModel 中的数据 (替代 EventBus)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 监听 hrvbData (Pair<HeartRate, Coherence>)
                viewModel.hrvbData.collect { (heartRate, coherence) ->
                    addEntry(heartRate.toFloat())
                    coherenceText.text = String.format("%.2f", coherence)
                    // Match coherence to label and background
                    when {
                        coherence < 0.3 -> {
                            setOuterCircleBackground(Preset.NIGHT_FADE.resId)
                            notionText.text = "加油!"
                        }
                        coherence in 0.3..0.6 -> {
                            setOuterCircleBackground(Preset.SOFT_GRASS.resId)
                            notionText.text = "继续努力!"
                        }
                        coherence > 0.6 -> {
                            setOuterCircleBackground(Preset.WARM_FLAME.resId)
                            notionText.text = "很好!"
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mediaPlayer?.start()
        // 5分钟后自动切换到 tVNS 模式
        handler.postDelayed({
            mainActivity.onModeChanged(AppMode.tVNS)
        }, 5 * 60 * 1000)
    }

    private fun initView(view: View) {
        statusText = view.findViewById(R.id.txt_status)
        outerCircleView = view.findViewById(R.id.v_circle_outer)
        innerCircleView = view.findViewById(R.id.v_circle_inner)
        coherenceText = view.findViewById(R.id.coherence_value)
        notionText = view.findViewById(R.id.feedback_notion)
        lineChart = view.findViewById(R.id.line_chart)

        val btnReturn = view.findViewById<MaterialButton>(R.id.btn_return)
        btnReturn.setOnClickListener { popFragment() }
    }

    private fun initChart() {
        // 配置 Chart 属性
        lineChart.apply {
            setBackgroundColor(Color.WHITE)
            setVisibleXRangeMaximum(400f)
            isDoubleTapToZoomEnabled = false
            description.isEnabled = false
            isDragEnabled = false
            isHighlightPerTapEnabled = false
            setScaleEnabled(false)

            axisRight.apply {
                textColor = Color.WHITE
                setDrawGridLines(false)
                setDrawAxisLine(false)
            }
            xAxis.apply {
                textColor = Color.WHITE
                setDrawAxisLine(false)
                setDrawLabels(false)
                setDrawGridLines(false)
            }
            axisLeft.apply {
                setDrawAxisLine(false)
                setDrawGridLines(false)
                setDrawLabels(false)
            }
        }

        // 创建初始模拟数据 (实际使用时可以是空的)
        val entries = ArrayList<Entry>()
        for (i in 0 until 15) {
            val yValue = 50 + Random().nextFloat() * 40
            entries.add(Entry(i.toFloat(), yValue))
        }

        dataSet = LineDataSet(entries, "HRV(HR) Over Time").apply {
            color = Color.BLACK
            lineWidth = 3.2f
            setDrawCircles(false)
            setDrawValues(false)
            mode = LineDataSet.Mode.CUBIC_BEZIER
        }

        val dataSets = ArrayList<ILineDataSet>()
        dataSets.add(dataSet!!)
        lineData = LineData(dataSets)

        lineChart.data = lineData
        lineChart.invalidate()
    }

    private fun refreshChart() {
        lineChart.clear()
        lineChart.invalidate()
    }

    private fun initAnim() {
        statusText.text = Constants.INHALE
        // 默认背景
        setOuterCircleBackground(Preset.NIGHT_FADE.resId)
        prepareAnimations()
        statusText.startAnimation(animationInhaleText)
        innerCircleView.startAnimation(animationInhaleInnerCircle)
    }

    private fun popFragment() {
        requireActivity().supportFragmentManager.popBackStack()
    }

    private fun initSound() {
        mediaPlayer = MediaPlayer()
        try {
            val fd: AssetFileDescriptor = mainActivity.assets.openFd("calm-river-ambience-loop-125071.mp3")
            mediaPlayer?.apply {
                setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                isLooping = true
                prepare()
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    // 更新图表数据
    private fun addEntry(value: Float) {
        val data = lineChart.data ?: return
        val set = data.getDataSetByIndex(0) ?: return

        // 这里的逻辑保持原 Java 逻辑：限制数据点数量，实现滚动效果
        val MAX_COUNT = 25
        lineChart.setVisibleXRangeMaximum(MAX_COUNT.toFloat())

        if (set.entryCount == MAX_COUNT) {
            set.removeFirst()
            /*for (entry in set.getEntriesForXValue(0f)) {
                // MPAndroidChart 的逻辑可能需要调整，这里直接照搬原逻辑思路：
                // 通常是移除第一个，然后让 View 自动 move，或者重置 X 轴
            }*/
            // 简单处理：全部 X 减 1 (原 Java 逻辑)
            for (i in 0 until set.entryCount) {
                val entry = set.getEntryForIndex(i)
                entry.x = entry.x - 1
            }
        }

        data.addEntry(Entry(set.entryCount.toFloat(), value), 0)
        data.notifyDataChanged()

        lineChart.notifyDataSetChanged()
        lineChart.moveViewToX(data.entryCount.toFloat())
        // lineChart.invalidate() // notifyDataSetChanged 包含了 invalidate
        // fitScreen 可能会导致缩放重置，视需求保留
        // lineChart.fitScreen()
    }

    private fun setupBackgroundColor() {
        val backgroundResId = SettingUtil.getBackgroundByPresetPosition(SettingUtil.getSelectedPreset())
        setOuterCircleBackground(backgroundResId)
    }

    private fun setOuterCircleBackground(backgroundResId: Int) {
        outerCircleView.setBackgroundResource(backgroundResId)
    }

    private fun setInhaleDuration(duration: Long) {
        animationInhaleText.duration = duration
        animationInhaleInnerCircle.duration = duration
    }

    private fun setExhaleDuration(duration: Long) {
        animationExhaleText.duration = duration
        animationExhaleInnerCircle.duration = duration
    }

    private fun prepareAnimations() {
        val inhaleDuration = SettingUtil.getSelectedInhaleDuration().toLong()
        val exhaleDuration = SettingUtil.getSelectedExhaleDuration().toLong()

        // Inhale Animation
        animationInhaleText = AnimationUtils.loadAnimation(activity, R.anim.anim_text_inhale).apply {
            fillAfter = true
            setAnimationListener(inhaleAnimationListener)
        }
        animationInhaleInnerCircle = AnimationUtils.loadAnimation(activity, R.anim.anim_inner_circle_inhale).apply {
            fillAfter = true
            setAnimationListener(inhaleAnimationListener)
        }
        setInhaleDuration(inhaleDuration)

        // Exhale Animation
        animationExhaleText = AnimationUtils.loadAnimation(activity, R.anim.anim_text_exhale).apply {
            fillAfter = true
            setAnimationListener(exhaleAnimationListener)
        }
        animationExhaleInnerCircle = AnimationUtils.loadAnimation(activity, R.anim.anim_inner_circle_exhale).apply {
            fillAfter = true
            setAnimationListener(exhaleAnimationListener)
        }
        setExhaleDuration(exhaleDuration)
    }

    // 动画监听器对象
    private val inhaleAnimationListener = object : Animation.AnimationListener {
        override fun onAnimationStart(animation: Animation) {}
        override fun onAnimationEnd(animation: Animation) {
            // 切回主线程 UI 操作 (虽然 onAnimationEnd 通常在 UI 线程，但为了保险或延迟)
            handler.post {
                statusText.text = Constants.EXHALE
                statusText.startAnimation(animationExhaleText)
                innerCircleView.startAnimation(animationExhaleInnerCircle)
            }
        }
        override fun onAnimationRepeat(animation: Animation) {}
    }

    private val exhaleAnimationListener = object : Animation.AnimationListener {
        override fun onAnimationStart(animation: Animation) {}
        override fun onAnimationEnd(animation: Animation) {
            handler.post {
                statusText.text = Constants.INHALE
                statusText.startAnimation(animationInhaleText)
                innerCircleView.startAnimation(animationInhaleInnerCircle)
            }
        }
        override fun onAnimationRepeat(animation: Animation) {}
    }

    override fun onResume() {
        super.onResume()
        statusText.startAnimation(animationInhaleText)
        innerCircleView.startAnimation(animationInhaleInnerCircle)
    }

    override fun onStop() {
        super.onStop()
        // EventBus.getDefault().unregister(this) // 不需要了，使用 ViewModel
        mediaPlayer?.pause()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
    }

    companion object {
        private val TAG = HRVBFragment::class.java.simpleName
    }
}