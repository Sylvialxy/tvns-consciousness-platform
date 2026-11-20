package com.example.platform.ui.fragments

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode
import com.example.platform.tvns.StimMode
import com.example.platform.tvns.StimParam
import com.example.platform.ui.widgets.CurrentView
import com.example.platform.ui.widgets.EcgView
import com.example.platform.viewmodel.MainViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * tVNS 实验 Fragment
 *
 * 实验流程：
 * 1. 干预前基线 (5min): 静息采集，以 5min 时间窗口计算 RMSSD 作为 R_base
 * 2. 干预 (20min): 以 5min 为时间窗口更新当前 RMSSD，并每 5min 判断 RMSSD与 R_base关系决定是否切换参数
 * 3. 干预后基线 (5min): 静息采集，同干预前
 */
class ExperimentFragment : Fragment(R.layout.fragment_experiment) {

    private val viewModel by activityViewModels<MainViewModel>()
    private val mainActivity: MainActivity
        get() = requireActivity() as MainActivity

    // --- 视图控件 ---
    private lateinit var ecgView: EcgView
    private lateinit var phaseText: TextView
    private lateinit var timerText: TextView
    private lateinit var rmssdText: TextView
    private lateinit var rbaseText: TextView
    private lateinit var heartRateText: TextView
    private lateinit var paramCardA: MaterialCardView
    private lateinit var paramCardB: MaterialCardView
    private lateinit var paramCardC: MaterialCardView
    private lateinit var paramAIndicator: TextView
    private lateinit var paramBIndicator: TextView
    private lateinit var paramCIndicator: TextView
    private lateinit var segmentLogText: TextView
    private lateinit var currentView: CurrentView
    private lateinit var btnStart: MaterialButton
    private lateinit var btnStop: MaterialButton
    private lateinit var btnReturn: MaterialButton

    // --- 实验状态 ---
    private var currentPhase = ExperimentPhase.IDLE
    private var elapsedSeconds = 0
    private var rBase = 0.0
    private var currentParamIndex = 0  // 0=A, 1=B, 2=C
    private var timerJob: Job? = null
    private var lastWaveformAt = 0L
    private var selectedLevel = 0
    private var testActive = false
    private var collectionWaitJob: Job? = null

    // 数据收集
    private var baselineFeedbackRmssd = 0.0          // 基线期 5min 窗口 RMSSD（实时更新）
    private var interventionFeedbackRmssd = 0.0      // 干预期 5min 窗口 RMSSD（实时更新）
    private val segmentRecords = mutableListOf<SegmentRecord>()
    private val timeSeriesData = mutableListOf<TimeSeriesPoint>()

    // 参数变更记录
    private val paramChangeRecords = mutableListOf<ParamChangeRecord>()
    private var experimentStartTime: Long = 0
    private var interventionStartTime: Long = 0
    private var savedFileUri: String? = null

    // --- 刺激参数预设 ---
    companion object {
        private const val TAG = "ExperimentFragment"
        private val STIM_PARAMS = listOf(
            StimParam(freq = 25, pulseWidth = 500, currentIntensity = 0, mode = StimMode.TONIC, durationMinutes = 21, blockOnTime = 50, blockOffTime = 10),
            StimParam(freq = 50, pulseWidth = 500, currentIntensity = 0, mode = StimMode.TONIC, durationMinutes = 21, blockOnTime = 50, blockOffTime = 10),
            StimParam(burstFreq = 25, freq = 1000, pulseWidth = 500, currentIntensity = 0, mode = StimMode.BURST, durationMinutes = 21, blockOnTime = 50, blockOffTime = 10)
        )
        private val PARAM_LABELS = listOf("A", "B", "C")
        private const val BASELINE_DURATION_SEC = 5 * 60
        private const val INTERVENTION_DURATION_SEC = 20 * 60
        private const val SEGMENT_DURATION_SEC = 5 * 60
        private const val RMSSD_THRESHOLD_RATIO = 1.2
    }

    enum class ExperimentPhase {
        IDLE, PRE_BASELINE, INTERVENTION, POST_BASELINE, COMPLETE
    }

    data class SegmentRecord(
        val index: Int,
        val startTimeSec: Int,
        val endTimeSec: Int,
        val avgRmssd: Double,
        val paramLabel: String,
        val paramFreq: Int,
        val paramPulseWidth: Int
    )

    data class TimeSeriesPoint(
        val timestamp: Long,
        val phase: String,
        val rmssd: Double,
        val paramLabel: String
    )

    data class ParamChangeRecord(
        val timestamp: Long,
        val fromParam: String,
        val toParam: String
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)
        initEvent()
        subscribeData()
        btnStart.text = "开始基线采集"
        view.findViewById<View>(R.id.btn_experiment_device_config).setOnClickListener {
            mainActivity.connectVNSDevice()
        }
        view.findViewById<View>(R.id.btn_experiment_stim_test).setOnClickListener {
            if (currentPhase != ExperimentPhase.IDLE) {
                Toast.makeText(context, "请先停止当前实验，再进行独立刺激联调", Toast.LENGTH_LONG).show()
            } else if (selectedLevel <= 0) {
                Toast.makeText(context, "请先选择大于 0 的刺激档位", Toast.LENGTH_LONG).show()
            } else {
                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle("立即联调参数 A")
                    .setMessage("将以 25 Hz、500 μs、${selectedLevel} 档启动刺激。本次不执行基线及实验计时。")
                    .setPositiveButton("启动") { _, _ ->
                        testActive = true
                        mainActivity.tvnsController.start(STIM_PARAMS[0].copy(currentIntensity = selectedLevel))
                    }.setNegativeButton("取消", null).show()
            }
        }
    }

    private fun initView(view: View) {
        ecgView = view.findViewById(R.id.ecg_view)
        ecgView.setSampleRate(250)

        phaseText = view.findViewById(R.id.phase_text)
        timerText = view.findViewById(R.id.timer_text)
        rmssdText = view.findViewById(R.id.rmssd_text)
        rbaseText = view.findViewById(R.id.rbase_text)
        heartRateText = view.findViewById(R.id.heart_rate_text)
        paramCardA = view.findViewById(R.id.param_card_a)
        paramCardB = view.findViewById(R.id.param_card_b)
        paramCardC = view.findViewById(R.id.param_card_c)
        paramAIndicator = view.findViewById(R.id.param_a_indicator)
        paramBIndicator = view.findViewById(R.id.param_b_indicator)
        paramCIndicator = view.findViewById(R.id.param_c_indicator)
        segmentLogText = view.findViewById(R.id.segment_log_text)
        currentView = view.findViewById(R.id.current_view)
        btnStart = view.findViewById(R.id.btn_start)
        btnStop = view.findViewById(R.id.btn_stop)
        btnReturn = view.findViewById(R.id.btn_return)
        updateParamHighlight()
    }

    private fun initEvent() {
        btnStart.setOnClickListener { startExperiment() }
        btnStop.setOnClickListener { stopExperiment() }
        btnReturn.setOnClickListener {
            stopExperiment()
            parentFragmentManager.popBackStack()
        }
        currentView.onIntensityChangeListener = { intensityMa ->
            selectedLevel = intensityMa.toInt()
            if (currentPhase == ExperimentPhase.IDLE || currentPhase == ExperimentPhase.COMPLETE ||
                currentPhase == ExperimentPhase.INTERVENTION || testActive) {
                mainActivity.tvnsController.updateIntensity(selectedLevel)
            }
            // Until the device confirms the request, display its last actual level.
            mainActivity.tvnsController.status.value?.let { currentView.setIntensity(it.intensity.toFloat()) }
        }
    }

    private fun subscribeData() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.status.collect { state ->
                    currentView.isEnabled = state != null &&
                        currentPhase != ExperimentPhase.PRE_BASELINE && currentPhase != ExperimentPhase.POST_BASELINE
                    if (state != null) {
                        currentView.setIntensity(state.intensity.toFloat())
                        if (currentPhase == ExperimentPhase.IDLE || currentPhase == ExperimentPhase.COMPLETE) {
                            selectedLevel = state.intensity
                        }
                    }
                    requireView().findViewById<TextView>(R.id.experiment_planned_level).text =
                        if (currentPhase == ExperimentPhase.PRE_BASELINE || currentPhase == ExperimentPhase.POST_BASELINE)
                            "基线期不输出刺激 · 干预计划档位 ${selectedLevel} 档"
                        else "滑块显示设备实际档位，调整后等待设备确认"
                    requireView().findViewById<TextView>(R.id.experiment_device_status).text =
                        if (state == null) "刺激设备 未就绪，请连接刺激设备" else
                            "刺激设备 ${state.state.label} · 模式 ${state.modeId} · 实际 ${state.intensity} 档 · 剩余 ${state.remainingSeconds} 秒"
                    if (state == null && currentPhase != ExperimentPhase.IDLE && currentPhase != ExperimentPhase.COMPLETE) {
                        stopExperiment()
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.tvnsController.message.collect { message ->
                    requireView().findViewById<TextView>(R.id.experiment_operation_status).text = message
                    if (message.contains("失败") && currentPhase == ExperimentPhase.INTERVENTION) {
                        stopExperiment()
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.liveWaveform.collect { voltageArray ->
                    if (voltageArray.isNotEmpty()) lastWaveformAt = android.os.SystemClock.elapsedRealtime()
                    ecgView.addDataList(voltageArray.toList())
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.experimentData.collect { (rmssd, feedbackRmssd) ->
                    updateRmssdDisplay(rmssd)
                    collectRmssdData(rmssd, feedbackRmssd)
                }
            }
        }
        // 心率独立订阅，3秒刷新一次
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.repository.metricsFlow.collect { metrics ->
                    if (metrics.heartRate > 0) {
                        heartRateText.text = metrics.heartRate.toInt().toString()
                    }
                }
            }
        }
    }

    // ==================== 实验控制 ====================

    private fun startExperiment() {
        if (currentPhase != ExperimentPhase.IDLE) return
        val state = mainActivity.tvnsController.status.value
        if (state == null || state.state != com.example.platform.sj01.TherapyState.IDLE || testActive) {
            Toast.makeText(context, "请连接 刺激设备，并先停止已有刺激", Toast.LENGTH_LONG).show()
            return
        }
        if (selectedLevel !in 1..mainActivity.tvnsController.maximumLevel) {
            Toast.makeText(context, "请先设置有效的非零实验档位", Toast.LENGTH_LONG).show()
            return
        }
        if (!mainActivity.ensureExperimentCollection()) return
        if (lastWaveformAt == 0L || android.os.SystemClock.elapsedRealtime() - lastWaveformAt > 3000) {
            btnStart.isEnabled = false
            requireView().findViewById<TextView>(R.id.experiment_operation_status).text = "等待腕表 ECG 数据，收到后开始基线计时"
            collectionWaitJob = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    kotlinx.coroutines.withTimeout(10000) {
                        while (lastWaveformAt == 0L || android.os.SystemClock.elapsedRealtime() - lastWaveformAt > 3000) delay(100)
                    }
                    startExperiment()
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    requireView().findViewById<TextView>(R.id.experiment_operation_status).text = "10 秒内没有收到 ECG，请检查腕表连接和采集"
                } finally { btnStart.isEnabled = currentPhase == ExperimentPhase.IDLE }
            }
            return
        }

        // 重置状态
        resetState()
        viewModel.repository.clearData()

        // 切换到实验模式（基线子阶段）
        viewModel.repository.switchMode(AppMode.EXPERIMENT)
        viewModel.repository.switchExperimentPhase(true)

        experimentStartTime = System.currentTimeMillis()
        currentPhase = ExperimentPhase.PRE_BASELINE
        mainActivity.tvnsController.stop()
        currentView.isEnabled = false
        requireView().findViewById<TextView>(R.id.experiment_planned_level).text =
            "基线期不输出刺激 · 干预计划档位 ${selectedLevel} 档"
        updatePhaseDisplay()

        // 启动计时器
        startTimer()
        btnStart.isEnabled = false
    }

    private fun stopExperiment() {
        collectionWaitJob?.cancel()
        collectionWaitJob = null
        if (testActive) {
            testActive = false
            mainActivity.tvnsController.stop()
        }
        timerJob?.cancel()
        timerJob = null

        if (currentPhase != ExperimentPhase.IDLE && currentPhase != ExperimentPhase.COMPLETE) {
            // 中途停止时也保存已有数据，避免丢失
            if (timeSeriesData.isNotEmpty()) {
                saveExperimentData()
            }
            // 停止刺激
            mainActivity.tvnsController.stop()
            // 切回空闲
            viewModel.repository.switchMode(AppMode.IDLE)
        }

        currentPhase = ExperimentPhase.IDLE
        updatePhaseDisplay()
        btnStart.isEnabled = true
    }

    private fun resetState() {
        elapsedSeconds = 0
        rBase = 0.0
        currentParamIndex = 0
        baselineFeedbackRmssd = 0.0
        interventionFeedbackRmssd = 0.0
        segmentRecords.clear()
        timeSeriesData.clear()
        paramChangeRecords.clear()
        experimentStartTime = 0
        interventionStartTime = 0

        rmssdText.text = "--"
        rbaseText.text = "--"
        heartRateText.text = "--"
        segmentLogText.text = "尚无记录"
        timerText.text = "00:00"
        updateParamHighlight()
    }

    // ==================== 计时器 ====================

    private fun startTimer() {
        timerJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                delay(1000)
                if (android.os.SystemClock.elapsedRealtime() - lastWaveformAt > 5000) {
                    stopExperiment()
                    requireView().findViewById<TextView>(R.id.experiment_operation_status).text = "腕表 ECG 已中断，实验已停止，请检查采集"
                    break
                }
                elapsedSeconds++
                updateTimerDisplay()
                checkPhaseTransition()
            }
        }
    }

    private fun updateTimerDisplay() {
        val totalSec = when (currentPhase) {
            ExperimentPhase.PRE_BASELINE -> BASELINE_DURATION_SEC - elapsedSeconds
            ExperimentPhase.INTERVENTION -> INTERVENTION_DURATION_SEC - elapsedSeconds
            ExperimentPhase.POST_BASELINE -> BASELINE_DURATION_SEC - elapsedSeconds
            else -> elapsedSeconds
        }
        val displaySec = totalSec.coerceAtLeast(0)
        val min = displaySec / 60
        val sec = displaySec % 60
        timerText.text = String.format("%02d:%02d", min, sec)
    }

    // ==================== 阶段转换 ====================

    private fun checkPhaseTransition() {
        when (currentPhase) {
            ExperimentPhase.PRE_BASELINE -> {
                if (elapsedSeconds >= BASELINE_DURATION_SEC) {
                    computeRBase()
                    if (rBase.isFinite() && rBase > 0) transitionToIntervention()
                    else {
                        stopExperiment()
                        requireView().findViewById<TextView>(R.id.experiment_operation_status).text = "未取得有效基线 RMSSD，实验已停止，请检查 ECG"
                    }
                }
            }
            ExperimentPhase.INTERVENTION -> {
                // 每5min检查一次
                if (elapsedSeconds > 0 && elapsedSeconds % SEGMENT_DURATION_SEC == 0) {
                    val segmentIndex = elapsedSeconds / SEGMENT_DURATION_SEC
                    recordAndCheckSegment(segmentIndex)
                }
                if (elapsedSeconds >= INTERVENTION_DURATION_SEC) {
                    transitionToPostBaseline()
                }
            }
            ExperimentPhase.POST_BASELINE -> {
                if (elapsedSeconds >= BASELINE_DURATION_SEC) {
                    completeExperiment()
                }
            }
            else -> {}
        }
    }

    private fun computeRBase() {
        rBase = baselineFeedbackRmssd
        rbaseText.text = String.format("%.1f", rBase)
        Log.i(TAG, "R_base 计算: $rBase ms (5min窗口RMSSD)")
    }

    private fun transitionToIntervention() {
        currentPhase = ExperimentPhase.INTERVENTION
        elapsedSeconds = 0
        interventionStartTime = System.currentTimeMillis()
        currentParamIndex = 0
        interventionFeedbackRmssd = 0.0

        // 切换仓库到干预子阶段
        viewModel.repository.switchExperimentPhase(false)
        // 清除旧数据缓冲，确保5min RMSSD只包含干预数据
        viewModel.repository.clearData()

        // 启动刺激参数A
        val param = STIM_PARAMS[0].copy(
            currentIntensity = selectedLevel
        )
        mainActivity.tvnsController.start(param)

        updatePhaseDisplay()
        updateParamHighlight()
        paramChangeRecords.add(ParamChangeRecord(
            timestamp = System.currentTimeMillis(),
            fromParam = "无",
            toParam = "A"
        ))
        Log.i(TAG, "进入干预阶段，初始参数: A (25Hz/500μs)")
    }

    private fun recordAndCheckSegment(segmentIndex: Int) {
        // 直接使用5min滑动窗口RMSSD作为段指标
        val segmentRmssd = interventionFeedbackRmssd

        val startSec = (segmentIndex - 1) * SEGMENT_DURATION_SEC
        val endSec = segmentIndex * SEGMENT_DURATION_SEC
        val currentLabel = PARAM_LABELS[currentParamIndex]
        val currentParam = STIM_PARAMS[currentParamIndex]

        // 记录段数据
        segmentRecords.add(SegmentRecord(
            index = segmentIndex,
            startTimeSec = startSec,
            endTimeSec = endSec,
            avgRmssd = segmentRmssd,
            paramLabel = currentLabel,
            paramFreq = currentParam.freq,
            paramPulseWidth = currentParam.pulseWidth
        ))

        Log.i(TAG, "第${segmentIndex}段记录: RMSSD=${String.format("%.2f", segmentRmssd)}ms, 参数=$currentLabel, R_base=${String.format("%.2f", rBase)}, 阈值=${String.format("%.2f", RMSSD_THRESHOLD_RATIO * rBase)}")

        // 判断是否切换参数：参数未起效（RMSSD未超过1.1倍基线）时才切换
        if (segmentIndex >= INTERVENTION_DURATION_SEC / SEGMENT_DURATION_SEC || segmentRmssd <= 0 || !segmentRmssd.isFinite()) {
            updateSegmentLog()
            return
        }
        if (rBase > 0 && segmentRmssd <= RMSSD_THRESHOLD_RATIO * rBase) {
            // RMSSD ≤ 1.2 * R_base，当前参数未起效，切换到下一个参数
            val oldIndex = currentParamIndex
            currentParamIndex = (currentParamIndex + 1) % STIM_PARAMS.size
            val oldLabel = PARAM_LABELS[oldIndex]
            val newLabel = PARAM_LABELS[currentParamIndex]
            val newParam = STIM_PARAMS[currentParamIndex].copy(
                currentIntensity = selectedLevel
            )
            mainActivity.tvnsController.updateParameters(newParam)
            paramChangeRecords.add(ParamChangeRecord(
                timestamp = System.currentTimeMillis(),
                fromParam = oldLabel,
                toParam = newLabel
            ))
            updateParamHighlight()
            Log.i(TAG, "参数切换: $oldLabel -> $newLabel (RMSSD=${String.format("%.2f", segmentRmssd)} ≤ ${String.format("%.2f", RMSSD_THRESHOLD_RATIO * rBase)}, 未起效)")
        } else if (rBase > 0) {
            Log.i(TAG, "参数不变: $currentLabel (RMSSD=${String.format("%.2f", segmentRmssd)} > ${String.format("%.2f", RMSSD_THRESHOLD_RATIO * rBase)}, 已起效)")
        } else {
            Log.i(TAG, "参数不变: $currentLabel (R_base=0, 无法判断)")
        }

        // 重置干预窗口RMSSD，准备下一段
        interventionFeedbackRmssd = 0.0
        updateSegmentLog()
    }

    private fun transitionToPostBaseline() {
        currentPhase = ExperimentPhase.POST_BASELINE
        elapsedSeconds = 0

        // 停止刺激
        mainActivity.tvnsController.stop()
        // 切换仓库到基线子阶段
        viewModel.repository.switchExperimentPhase(true)
        viewModel.repository.clearData()

        baselineFeedbackRmssd = 0.0
        updatePhaseDisplay()
        Log.i(TAG, "进入干预后静息阶段")
    }

    private fun completeExperiment() {
        currentPhase = ExperimentPhase.COMPLETE
        timerJob?.cancel()
        timerJob = null

        viewModel.repository.switchMode(AppMode.IDLE)
        updatePhaseDisplay()

        // 保存数据
        saveExperimentData()

        if (isAdded) {
            Toast.makeText(requireContext(), "实验完成，数据已保存", Toast.LENGTH_LONG).show()
        }
        btnStart.isEnabled = true
    }

    // ==================== UI 更新 ====================

    private fun updateRmssdDisplay(rmssd: Double) {
        if (rmssd.isFinite() && rmssd > 0) {
            rmssdText.text = String.format("%.1f", rmssd)
        } else {
            rmssdText.text = "--"
        }
    }

    private fun collectRmssdData(rmssd: Double, feedbackRmssd: Double) {
        if (!rmssd.isFinite() || rmssd <= 0 || !feedbackRmssd.isFinite() || feedbackRmssd <= 0) {
            baselineFeedbackRmssd = 0.0
            interventionFeedbackRmssd = 0.0
            return
        }

        val now = System.currentTimeMillis()
        val phaseStr = when (currentPhase) {
            ExperimentPhase.PRE_BASELINE -> "baseline"
            ExperimentPhase.INTERVENTION -> "intervention"
            ExperimentPhase.POST_BASELINE -> "post_baseline"
            else -> return
        }
        val paramLabel = if (currentPhase == ExperimentPhase.INTERVENTION)
            PARAM_LABELS[currentParamIndex] else "-"

        // 时间序列数据
        timeSeriesData.add(TimeSeriesPoint(now, phaseStr, rmssd, paramLabel))

        when (currentPhase) {
            ExperimentPhase.PRE_BASELINE, ExperimentPhase.POST_BASELINE -> {
                // 持续更新5min窗口RMSSD，基线结束时取最终值
                if (feedbackRmssd > 0) {
                    baselineFeedbackRmssd = feedbackRmssd
                }
            }
            ExperimentPhase.INTERVENTION -> {
                // 持续更新5min滑动窗口RMSSD，段结束时取最终值
                if (feedbackRmssd > 0) {
                    interventionFeedbackRmssd = feedbackRmssd
                }
            }
            else -> {}
        }
    }

    private fun updatePhaseDisplay() {
        currentView.isEnabled = mainActivity.tvnsController.status.value != null &&
            currentPhase != ExperimentPhase.PRE_BASELINE && currentPhase != ExperimentPhase.POST_BASELINE
        val (text, color) = when (currentPhase) {
            ExperimentPhase.IDLE -> "等待开始" to "#94A3B8"
            ExperimentPhase.PRE_BASELINE -> "干预前基线 (5min)" to "#2E7D32"
            ExperimentPhase.INTERVENTION -> "干预中 (20min)" to "#6750A4"
            ExperimentPhase.POST_BASELINE -> "干预后基线 (5min)" to "#2E7D32"
            ExperimentPhase.COMPLETE -> "实验完成" to "#1565C0"
        }
        phaseText.text = text
        phaseText.setTextColor(android.graphics.Color.parseColor(color))
    }

    private fun updateParamHighlight() {
        val activeStroke = "#C4B5FD"
        val inactiveStroke = "#E2E8F0"

        paramCardA.strokeColor = android.graphics.Color.parseColor(if (currentParamIndex == 0) activeStroke else inactiveStroke)
        paramCardB.strokeColor = android.graphics.Color.parseColor(if (currentParamIndex == 1) activeStroke else inactiveStroke)
        paramCardC.strokeColor = android.graphics.Color.parseColor(if (currentParamIndex == 2) activeStroke else inactiveStroke)

        paramAIndicator.visibility = if (currentParamIndex == 0 && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
        paramBIndicator.visibility = if (currentParamIndex == 1 && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
        paramCIndicator.visibility = if (currentParamIndex == 2 && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
    }

    private fun updateSegmentLog() {
        if (segmentRecords.isEmpty()) {
            segmentLogText.text = "尚无记录"
            return
        }
        val sb = StringBuilder()
        for (record in segmentRecords) {
            val startMin = record.startTimeSec / 60
            val startSec = record.startTimeSec % 60
            val endMin = record.endTimeSec / 60
            val endSec = record.endTimeSec % 60
            sb.append("第${record.index}段 ")
                .append(String.format("(%d:%02d-%d:%02d)", startMin, startSec, endMin, endSec))
                .append("  RMSSD=${String.format("%.1f", record.avgRmssd)}ms")
                .append("  参数${record.paramLabel}(${record.paramFreq}Hz/${record.paramPulseWidth}μs)")
                .append("\n")
        }
        segmentLogText.text = sb.toString().trimEnd()
    }

    // ==================== 数据保存 ====================

    private fun saveExperimentData() {
        try {
            val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val sdfDisplay = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val timeStamp = sdf.format(Date())
            val fileName = "tVNS_Experiment_$timeStamp.txt"

            val outputStream: OutputStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+: 通过 MediaStore 写入公共 Downloads，无需权限
                val contentValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/tVNS")
                }
                val uri = requireContext().contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues
                )!!
                savedFileUri = uri.toString()
                requireContext().contentResolver.openOutputStream(uri)!!
            } else {
                // Android 9 及以下：直接写 Downloads/tVNS/
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "tVNS")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                savedFileUri = file.absolutePath
                file.outputStream()
            }

            outputStream.bufferedWriter().use { writer ->
                writer.write("=== tVNS 实验记录 ===\n")
                writer.write("日期: ${sdfDisplay.format(Date(experimentStartTime))}\n\n")

                writer.write("--- 基线信息 ---\n")
                writer.write("R_base: ${String.format("%.2f", rBase)} ms\n\n")

                writer.write("--- 参数变更记录 ---\n")
                for (record in paramChangeRecords) {
                    writer.write("${sdfDisplay.format(Date(record.timestamp))}: ${record.fromParam} -> ${record.toParam}\n")
                }
                writer.write("\n")

                writer.write("--- 干预段记录 ---\n")
                for (record in segmentRecords) {
                    val startMin = record.startTimeSec / 60
                    val startSec = record.startTimeSec % 60
                    val endMin = record.endTimeSec / 60
                    val endSec = record.endTimeSec % 60
                    writer.write("第${record.index}段 (${String.format("%d:%02d-%d:%02d", startMin, startSec, endMin, endSec)}): ")
                    writer.write("RMSSD=${String.format("%.2f", record.avgRmssd)}ms, ")
                    writer.write("参数${record.paramLabel}(${record.paramFreq}Hz/${record.paramPulseWidth}μs)\n")
                }
                writer.write("\n")

                writer.write("--- 时间序列数据 ---\n")
                writer.write("timestamp,phase,rmssd_ms,param\n")
                for (point in timeSeriesData) {
                    writer.write("${sdfDisplay.format(Date(point.timestamp))},${point.phase},${String.format("%.2f", point.rmssd)},${point.paramLabel}\n")
                }
            }

            Log.i(TAG, "数据已保存: $savedFileUri")
        } catch (e: Exception) {
            Log.e(TAG, "保存数据失败", e)
            if (isAdded) {
                Toast.makeText(requireContext(), "数据保存失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (currentPhase == ExperimentPhase.INTERVENTION) {
            // 干预进行中离开页面，停止实验
            stopExperiment()
        }
    }

    override fun onDestroyView() {
        stopExperiment()
        super.onDestroyView()
        timerJob?.cancel()
    }
}
