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
import com.example.platform.sj01.StimulationRole
import com.example.platform.sj01.TherapyState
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
 * 外周神经刺激与监测研究页面
 *
 * 实验流程：
 * 1. 干预前基线 (5min): 静息采集，以 5min 时间窗口计算 RMSSD 作为 R_base
 * 2. 干预 (20min): 按5min窗口记录RMSSD，调控目标由用户自由选择和切换。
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
    private var currentRole = StimulationRole.VAGUS
    private var timerJob: Job? = null
    private var stimulationTransition = false

    // 数据收集
    private var baselineFeedbackRmssd = 0.0          // 基线期 5min 窗口 RMSSD（实时更新）
    private var interventionFeedbackRmssd = 0.0      // 干预期 5min 窗口 RMSSD（实时更新）
    private val segmentRecords = mutableListOf<SegmentRecord>()
    private val segmentRoles = linkedSetOf<StimulationRole>()
    private val timeSeriesData = mutableListOf<TimeSeriesPoint>()

    // 参数变更记录
    private val paramChangeRecords = mutableListOf<ParamChangeRecord>()
    private var experimentStartTime: Long = 0
    private var interventionStartTime: Long = 0
    private var savedFileUri: String? = null

    // --- 刺激参数预设 ---
    companion object {
        private const val TAG = "ExperimentFragment"
        private const val BASELINE_DURATION_SEC = 5 * 60
        private const val INTERVENTION_DURATION_SEC = 20 * 60
        private const val SEGMENT_DURATION_SEC = 5 * 60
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
        val paramPulseWidth: Int,
        val deviceAddress: String,
        val deviceSn: String,
        val modeId: Int?,
        val intensity: Int?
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
        view.findViewById<com.example.platform.sj01.Sj01SessionControls>(R.id.sj01_session_controls).bind(viewLifecycleOwner, mainActivity)
        subscribeData()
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
        currentRole = mainActivity.stimulationDevices.state.value.selectedRole
        updateParamHighlight()
    }

    private fun initEvent() {
        btnStart.setOnClickListener { startExperiment() }
        btnStop.setOnClickListener { stopExperiment() }
        btnReturn.setOnClickListener {
            stopExperiment()
            parentFragmentManager.popBackStack()
        }
        currentView.onIntensityChangeListener = { level ->
            mainActivity.tvnsController.updateIntensity(level.toInt())
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                mainActivity.stimulationDevices.state.collect { state ->
                    currentView.isEnabled = currentPhase == ExperimentPhase.INTERVENTION && state.selected.ready && !state.busy
                    state.selected.status?.let { currentView.setIntensity(it.intensity.toFloat()) }
                    if (currentPhase == ExperimentPhase.INTERVENTION && !stimulationTransition && !state.busy) {
                        if (!state.selected.ready || state.selected.status?.state == TherapyState.IDLE) {
                            stopExperiment()
                            Toast.makeText(requireContext(), "刺激已结束或状态未知，实验已中止，请核对设备", Toast.LENGTH_LONG).show()
                        } else if (state.selectedRole != currentRole) {
                            paramChangeRecords.add(ParamChangeRecord(System.currentTimeMillis(), currentRole.label, state.selectedRole.label))
                            currentRole = state.selectedRole
                            segmentRoles += currentRole
                            updateParamHighlight()
                        }
                    }
                }
            }
        }
    }

    private fun subscribeData() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.liveWaveform.collect { voltageArray ->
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
        val devices = mainActivity.stimulationDevices.state.value
        if (devices.busy || !devices.selected.ready || devices.selected.selectedMode == null ||
            devices.devices.filter { it.address != null }.any { !it.ready || it.status?.state != TherapyState.IDLE }) {
            Toast.makeText(requireContext(), "请先连接选中的设备、选择模式，并确认已绑定设备全部待机", Toast.LENGTH_LONG).show()
            return
        }
        if (currentPhase != ExperimentPhase.IDLE) return

        // 重置状态
        resetState()

        // 切换到实验模式（基线子阶段）
        viewModel.repository.switchMode(AppMode.EXPERIMENT)
        viewModel.repository.switchExperimentPhase(true)

        experimentStartTime = System.currentTimeMillis()
        currentPhase = ExperimentPhase.PRE_BASELINE
        updatePhaseDisplay()

        // 启动计时器
        startTimer()
        btnStart.isEnabled = false
    }

    private fun stopExperiment() {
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
        currentRole = mainActivity.stimulationDevices.state.value.selectedRole
        baselineFeedbackRmssd = 0.0
        interventionFeedbackRmssd = 0.0
        segmentRecords.clear()
        segmentRoles.clear()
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
                if (currentPhase == ExperimentPhase.INTERVENTION &&
                    mainActivity.stimulationDevices.state.value.selected.status?.state != TherapyState.RUNNING) continue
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

    private suspend fun checkPhaseTransition() {
        when (currentPhase) {
            ExperimentPhase.PRE_BASELINE -> {
                if (elapsedSeconds >= BASELINE_DURATION_SEC) {
                    computeRBase()
                    transitionToIntervention()
                }
            }
            ExperimentPhase.INTERVENTION -> {
                // 每5min检查一次
                if (elapsedSeconds > 0 && elapsedSeconds % SEGMENT_DURATION_SEC == 0) {
                    val segmentIndex = elapsedSeconds / SEGMENT_DURATION_SEC
                    recordSegment(segmentIndex)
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

    private suspend fun transitionToIntervention() {
        stimulationTransition = true
        currentPhase = ExperimentPhase.INTERVENTION
        elapsedSeconds = 0
        interventionStartTime = System.currentTimeMillis()
        currentRole = mainActivity.stimulationDevices.state.value.selectedRole
        interventionFeedbackRmssd = 0.0

        // 切换仓库到干预子阶段
        viewModel.repository.switchExperimentPhase(false)
        // 清除旧数据缓冲，确保5min RMSSD只包含干预数据
        viewModel.repository.clearData()

        if (!mainActivity.tvnsController.startRole(currentRole).await()) {
            stimulationTransition = false
            stopExperiment(); return
        }
        stimulationTransition = false
        segmentRoles += currentRole

        updatePhaseDisplay()
        updateParamHighlight()
        paramChangeRecords.add(ParamChangeRecord(
            timestamp = System.currentTimeMillis(),
            fromParam = "无",
            toParam = currentRole.label
        ))
        Log.i(TAG, "进入干预阶段，初始调控: ${currentRole.label}")
    }

    private suspend fun recordSegment(segmentIndex: Int) {
        // 直接使用5min滑动窗口RMSSD作为段指标
        val segmentRmssd = interventionFeedbackRmssd

        val startSec = (segmentIndex - 1) * SEGMENT_DURATION_SEC
        val endSec = segmentIndex * SEGMENT_DURATION_SEC
        val currentLabel = currentRole.label
        val deviceState = mainActivity.stimulationDevices.state.value.devices.first { it.role == currentRole }
        val actualMode = deviceState.modes.firstOrNull { it.id == deviceState.selectedMode }

        // 记录段数据
        segmentRecords.add(SegmentRecord(
            index = segmentIndex,
            startTimeSec = startSec,
            endTimeSec = endSec,
            avgRmssd = segmentRmssd,
            paramLabel = (segmentRoles + currentRole).joinToString(" / ") { it.label },
            paramFreq = actualMode?.parameters?.get("freq")?.toInt() ?: 0,
            paramPulseWidth = actualMode?.parameters?.get("pw")?.toInt() ?: 0,
            deviceAddress = deviceState.address ?: "未知",
            deviceSn = deviceState.sn ?: "暂不可用",
            modeId = deviceState.status?.modeId,
            intensity = deviceState.status?.intensity
        ))

        Log.i(TAG, "第${segmentIndex}段记录: RMSSD=${String.format("%.2f", segmentRmssd)}ms, 参数=$currentLabel, R_base=${String.format("%.2f", rBase)}")

        // No built-in nerve order. A segment records the actual target; switching is explicit.
        Log.i(TAG, "本段调控=$currentLabel，RMSSD=$segmentRmssd；不自动切换神经目标")

        // 重置干预窗口RMSSD，准备下一段
        interventionFeedbackRmssd = 0.0
        segmentRoles.clear(); segmentRoles += currentRole
        updateSegmentLog()
    }

    private suspend fun transitionToPostBaseline() {
        currentPhase = ExperimentPhase.POST_BASELINE
        elapsedSeconds = 0

        // 停止刺激
        if (!mainActivity.tvnsController.stop().await()) {
            stopExperiment(); return
        }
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
            Toast.makeText(requireContext(), "研究流程完成，数据已保存", Toast.LENGTH_LONG).show()
        }
        btnStart.isEnabled = true
    }

    // ==================== UI 更新 ====================

    private fun updateRmssdDisplay(rmssd: Double) {
        if (rmssd > 0) {
            rmssdText.text = String.format("%.1f", rmssd)
        }
    }

    private fun collectRmssdData(rmssd: Double, feedbackRmssd: Double) {
        if (rmssd <= 0) return

        val now = System.currentTimeMillis()
        val phaseStr = when (currentPhase) {
            ExperimentPhase.PRE_BASELINE -> "baseline"
            ExperimentPhase.INTERVENTION -> "intervention"
            ExperimentPhase.POST_BASELINE -> "post_baseline"
            else -> return
        }
        val paramLabel = if (currentPhase == ExperimentPhase.INTERVENTION)
            currentRole.label else "-"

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
        val (text, color) = when (currentPhase) {
            ExperimentPhase.IDLE -> "等待开始" to "#94A3B8"
            ExperimentPhase.PRE_BASELINE -> "干预前基线 (5min)" to "#2E7D32"
            ExperimentPhase.INTERVENTION -> "干预中 (20min)" to "#6750A4"
            ExperimentPhase.POST_BASELINE -> "干预后基线 (5min)" to "#2E7D32"
            ExperimentPhase.COMPLETE -> "研究流程完成" to "#1565C0"
        }
        phaseText.text = text
        phaseText.setTextColor(android.graphics.Color.parseColor(color))
    }

    private fun updateParamHighlight() {
        val activeStroke = "#C4B5FD"
        val inactiveStroke = "#E2E8F0"

        paramCardA.strokeColor = android.graphics.Color.parseColor(if (currentRole == StimulationRole.TRIGEMINAL) activeStroke else inactiveStroke)
        paramCardB.strokeColor = android.graphics.Color.parseColor(if (currentRole == StimulationRole.VAGUS) activeStroke else inactiveStroke)
        paramCardC.strokeColor = android.graphics.Color.parseColor(if (currentRole == StimulationRole.MEDIAN) activeStroke else inactiveStroke)

        paramAIndicator.visibility = if (currentRole == StimulationRole.TRIGEMINAL && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
        paramBIndicator.visibility = if (currentRole == StimulationRole.VAGUS && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
        paramCIndicator.visibility = if (currentRole == StimulationRole.MEDIAN && currentPhase == ExperimentPhase.INTERVENTION) View.VISIBLE else View.INVISIBLE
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
            val fileName = "PNS_Study_$timeStamp.txt"

            val outputStream: OutputStream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+: 通过 MediaStore 写入公共 Downloads，无需权限
                val contentValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + getString(R.string.export_folder))
                }
                val uri = requireContext().contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues
                )!!
                savedFileUri = uri.toString()
                requireContext().contentResolver.openOutputStream(uri)!!
            } else {
                // Android 9 及以下：直接写 Downloads/tVNS/
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), getString(R.string.export_folder))
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                savedFileUri = file.absolutePath
                file.outputStream()
            }

            outputStream.bufferedWriter().use { writer ->
                writer.write("=== ${getString(R.string.app_name)} · 研究记录 ===\n")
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
                    writer.write("本段目标=${record.paramLabel}, 段末参数=${record.paramFreq}Hz/${record.paramPulseWidth}μs, ")
                    writer.write("设备=${record.deviceAddress}, SN=${record.deviceSn}, 模式=${record.modeId}, 段末档位=${record.intensity}\n")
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
        super.onDestroyView()
        timerJob?.cancel()
    }
}
