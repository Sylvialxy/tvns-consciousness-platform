package com.example.platform.ui.fragments

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.TextView
import android.widget.Toast
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.RadioGroup
import android.widget.Spinner
import android.graphics.Color
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cn.iwgang.countdownview.CountdownView
import com.example.platform.R
import com.example.platform.viewmodel.MainViewModel
import com.example.platform.ui.widgets.EcgView
import com.example.platform.ui.widgets.EegView
import com.example.platform.ui.widgets.EegWindowStats
import com.example.platform.cateye.CatEyeAcquisitionService
import com.example.platform.cateye.CatEyeDeviceStatus
import com.example.platform.viewmodel.DeviceViewModel
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import androidx.fragment.app.activityViewModels

class BaseFragment : Fragment() {

    // 视图控件
    private var ecgView: EcgView? = null
    private var eegView: EegView? = null
    private var sourceGroup: RadioGroup? = null
    private var deviceSelector: Spinner? = null
    private var deviceStatus: TextView? = null
    private var eegScaleNote: TextView? = null
    private var eegQualityText: TextView? = null
    private var lastEegStats: EegWindowStats? = null
    private var source = SignalSource.ECG
    private var eegDevices: List<CatEyeDeviceStatus> = emptyList()
    private var eegAddresses: List<String> = emptyList()
    private var selectedEegAddress: String? = null
    private var displayedEegRecording = false
    private val deviceViewModel: DeviceViewModel by activityViewModels()
    private enum class SignalSource { ECG, EEG }
    private var countdownView: CountdownView? = null
    private var btnReturn: MaterialButton? = null
    private var restText: TextView? = null
    private var breathText: TextView? = null

    // 动画对象 (持有引用以便销毁时取消)
    private var restAnimator: ObjectAnimator? = null
    private var breathAnimator: ObjectAnimator? = null

    // 采集时长 (5分钟)
    private val COLLECTION_DURATION = 5 * 60 * 1000L

    // Handler 用于处理倒计时结束后的逻辑
    private val handler = Handler(Looper.getMainLooper())
    private val finishRunnable = Runnable {
        // 采集结束逻辑
        onCollectionFinished()
    }

    private val viewModel: MainViewModel by activityViewModels()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // 加载布局 (请确保 XML 文件名正确，例如 fragment_baseline.xml 或复用 dialog_relax.xml)
        return inflater.inflate(R.layout.fragment_base, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        initView(view)

        deviceViewModel.device1Connected.observe(viewLifecycleOwner) {
            if (it != true && source == SignalSource.ECG) ecgView?.clearData()
            updateSourceStatus()
        }
        deviceViewModel.device1Name.observe(viewLifecycleOwner) { updateSourceStatus() }
        CatEyeAcquisitionService.devices.observe(viewLifecycleOwner) { devices ->
            eegDevices = devices
            updateDeviceSelector(devices)
            updateSourceStatus()
        }

        // Each collector is active only while this page is visible. The EEG stream is for display only;
        // the foreground service writes every received frame independently of page visibility.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.liveWaveform.collect { voltageArray ->
                        if (source == SignalSource.ECG && deviceViewModel.device1Connected.value == true) {
                            ecgView?.addDataList(voltageArray.toList())
                        }
                    }
                }
                launch {
                    CatEyeAcquisitionService.waveforms.collect { batch ->
                        if (source == SignalSource.EEG && batch.address == selectedEegAddress) {
                            eegView?.addSamples(batch.samples)
                        }
                    }
                }
            }
        }
    }

    private fun initView(view: View) {
        countdownView = view.findViewById(R.id.count_down_view)
        restText = view.findViewById(R.id.rest_text)
        breathText = view.findViewById(R.id.breath_text)
        btnReturn = view.findViewById(R.id.btn_return) // 假设你的布局里加了这个ID
        sourceGroup = view.findViewById(R.id.wave_source_group)
        deviceSelector = view.findViewById(R.id.eeg_device_selector)
        deviceStatus = view.findViewById(R.id.wave_device_status)
        eegScaleNote = view.findViewById(R.id.eeg_scale_note)
        eegQualityText = view.findViewById(R.id.eeg_quality_text)
        eegView = view.findViewById(R.id.eegView)
        eegView?.onWindowStats = { stats ->
            lastEegStats = stats
            updateQualityText()
        }

        // --- 初始化心电图控件 ---
        ecgView = view.findViewById(R.id.ecgView)
        ecgView?.setSampleRate(250)
        ecgView?.setRange(-0.3f, 0.7f)
        sourceGroup?.setOnCheckedChangeListener { _, checkedId ->
            val nextSource = if (checkedId == R.id.source_eeg) SignalSource.EEG else SignalSource.ECG
            if (nextSource != source) {
                source = nextSource
                ecgView?.clearData()
                eegView?.clearData()
                lastEegStats = null
                displayedEegRecording = false
            }
            renderSource()
        }
        sourceGroup?.check(if (source == SignalSource.EEG) R.id.source_eeg else R.id.source_ecg)
        renderSource()
        deviceSelector?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val address = eegAddresses.getOrNull(position)
                if (address != selectedEegAddress) {
                    selectedEegAddress = address
                    eegView?.clearData()
                    lastEegStats = null
                    displayedEegRecording = false
                }
                updateSourceStatus()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        // --- 设置倒计时监听 ---
        countdownView?.setOnCountdownEndListener {
            onCollectionFinished()
        }

        // --- 返回按钮逻辑 ---
        btnReturn?.setOnClickListener {
            // 退出 Fragment
            parentFragmentManager.popBackStack()
        }
    }

    private fun renderSource() {
        val showingEeg = source == SignalSource.EEG
        ecgView?.visibility = if (showingEeg) View.GONE else View.VISIBLE
        eegView?.visibility = if (showingEeg) View.VISIBLE else View.GONE
        deviceSelector?.visibility = if (showingEeg && eegDevices.size > 1) View.VISIBLE else View.GONE
        eegScaleNote?.visibility = if (showingEeg) View.VISIBLE else View.GONE
        eegQualityText?.visibility = if (showingEeg) View.VISIBLE else View.GONE
        updateSourceStatus()
    }

    private fun updateDeviceSelector(devices: List<CatEyeDeviceStatus>) {
        val addresses = devices.map { it.address }
        if (addresses != eegAddresses) {
            val oldAddress = selectedEegAddress
            eegAddresses = addresses
            selectedEegAddress = oldAddress?.takeIf { it in addresses }
                ?: devices.firstOrNull { it.recording }?.address
                ?: devices.firstOrNull { it.ready }?.address
                ?: devices.firstOrNull()?.address
            eegView?.clearData()
            lastEegStats = null
            displayedEegRecording = false
            val labels = devices.map { "${it.name} · ${it.address}" }
            deviceSelector?.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, labels)
            val position = addresses.indexOf(selectedEegAddress)
            if (position >= 0) deviceSelector?.setSelection(position)
        }
        deviceSelector?.visibility = if (source == SignalSource.EEG && devices.size > 1) View.VISIBLE else View.GONE
    }

    private fun updateSourceStatus() {
        if (source == SignalSource.ECG) {
            val connected = deviceViewModel.device1Connected.value == true
            val name = deviceViewModel.device1Name.value ?: "腕带"
            deviceStatus?.text = if (connected) "ECG · $name · 已连接" else "ECG · 腕带未连接，请先到设备管理连接"
            return
        }
        val selected = eegDevices.firstOrNull { it.address == selectedEegAddress }
        if (selected == null) {
            deviceStatus?.text = "EEG · 猫眼未连接，请先到设备管理连接并开始采集"
            eegView?.clearData()
            lastEegStats = null
            displayedEegRecording = false
            updateQualityText()
            return
        }
        deviceStatus?.text = if (eegDevices.size > 1) "EEG · ${selected.state}"
            else "EEG · ${selected.name} · ${selected.address}\n${selected.state}"
        // A disconnected source must not leave its last trace looking live.
        if (displayedEegRecording && (!selected.recording || !selected.ready)) {
            eegView?.clearData()
            lastEegStats = null
        }
        displayedEegRecording = selected.recording
        updateQualityText()
    }

    private fun updateQualityText() {
        val selected = eegDevices.firstOrNull { it.address == selectedEegAddress }
        val stats = lastEegStats
        val transport = selected?.let { "校验错 ${it.errors} · 重连 ${it.reconnects} · 无数据 ${it.silenceSeconds}秒" }
        eegQualityText?.text = when {
            selected == null -> "等待猫眼连接和采集"
            !selected.recording -> "采集未开始 · $transport"
            stats == null -> "$transport\n等待 5 秒原始数据以显示信号波动"
            else -> "$transport\n近5秒原始值：波动 ${stats.robustSpanRaw}，基线移动 ${stats.baselineShiftRaw}，" +
                "大跳变 ${stats.largeJumps}，近量程端点 ${stats.nearRailSamples}"
        }
        val warn = stats != null && (stats.largeJumps > 0 || stats.nearRailSamples > 0)
        eegQualityText?.setTextColor(Color.parseColor(if (warn) "#B3261E" else "#475569"))
    }

    override fun onDestroyView() {
        ecgView = null
        eegView = null
        sourceGroup = null
        deviceSelector = null
        deviceStatus = null
        eegScaleNote = null
        eegQualityText = null
        super.onDestroyView()
    }

    /**
     * Fragment 可见时调用 (每次进入或切回来都会触发)
     * 在这里重置计时和状态
     */
    override fun onResume() {
        super.onResume()
        startCollection()
    }

    /**
     * Fragment 不可见时调用
     * 在这里暂停/停止动画和逻辑
     */
    override fun onPause() {
        super.onPause()
        stopCollection()
    }

    private fun startCollection() {
        // 1. 重置并启动倒计时
        // 增加 300ms 缓冲，防止 UI 跳变
        countdownView?.start(COLLECTION_DURATION + 300L)

        // 2. 启动呼吸动画
        startBreathAnimation()

        // 3. 移除之前的结束回调 (防止重复)
        handler.removeCallbacks(finishRunnable)
        // 设定新的结束回调 (双重保险，防止 CountdownView 回调失效)
        handler.postDelayed(finishRunnable, COLLECTION_DURATION)

        // 4. 清空波形，准备接收新数据
        // ecgView?.clearData()
    }

    private fun stopCollection() {
        // 1. 停止倒计时
        countdownView?.stop()

        // 2. 移除 Handler 回调
        handler.removeCallbacks(finishRunnable)

        // 3. 停止动画
        restAnimator?.cancel()
        breathAnimator?.cancel()

    }

    private fun onCollectionFinished() {
        // 防止在 Fragment 销毁后调用 UI
        if (!isAdded) return

        Toast.makeText(context, "基线采集完成", Toast.LENGTH_SHORT).show()

        // 可以在这里跳转到报告页面，或者自动退出
        parentFragmentManager.popBackStack()
    }

    private fun startBreathAnimation() {
        restText?.let {
            restAnimator = createBreathingAnimator(it, 6000)
            restAnimator?.start()
        }
        breathText?.let {
            breathAnimator = createBreathingAnimator(it, 8000)
            breathAnimator?.start()
        }
    }

    private fun createBreathingAnimator(target: View, duration: Long): ObjectAnimator {
        val animator = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.05f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.05f, 1f)
        )
        animator.duration = duration
        animator.repeatCount = ObjectAnimator.INFINITE
        animator.interpolator = LinearInterpolator()
        return animator
    }

}
