package com.example.platform.viewmodel

import androidx.lifecycle.ViewModel

import com.example.platform.ecg.EcgDataRepository
import com.example.platform.logic.strategy.InterventionConfig
import com.example.platform.logic.strategy.InterventionManager
import com.example.platform.tvns.TvnsController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainViewModel : ViewModel() {

    // 1. 获取 Repository 单例 (核心数据源)
    val repository = EcgDataRepository.instance

    // --- 依赖注入 ---
    // InterventionManager 需要 TvnsController (蓝牙操作) 和 Repository (数据反馈)
    //由于 TvnsController 通常在 Activity/Service 中创建，我们这里延迟初始化
    lateinit var interventionManager: InterventionManager
        set // 外部只读

    // 用于检查设备连接状态 (由 Activity 注入)
    lateinit var deviceViewModel: DeviceViewModel

    /**
     * 初始化管理器 (务必在 Activity onCreate 中调用)
     */
    fun initManager(controller: TvnsController) {
        if (!::interventionManager.isInitialized) {
            // 将 Repository 注入给 Manager，实现闭环反馈
            interventionManager = InterventionManager(controller, repository)
        }
    }

    // ============================================================================================
    //  Data Streams (供各个 Fragment 订阅)
    // ============================================================================================

    // 1. 实时波形流 (给 BaselineFragment / MonitorFragment)
    // 直接转发 SharedFlow，用于绘制心电图
    val liveWaveform = repository.waveformFlow

    // 2. HRVB 模式数据 (给 HRVBFragment)
    // 只关心：心率 (HeartRate) 和 协调度 (Coherence)
    // distinctUntilChanged: 只有当这两个值发生变化时才通知 UI，防止画面闪烁
    val hrvbData: Flow<Pair<Int, Double>> = repository.metricsFlow
        .map { Pair(it.heartRate.toInt(), it.coherence) }
        .distinctUntilChanged()

    // 3. tVNS 干预数据 (给 TVNSFragment)
    // 关心：RMSSD(30s窗口用于画图), LF, HF
    val tvnsData: Flow<Triple<Double, Double, Double>> = repository.metricsFlow
        .map { Triple(it.rmssd, it.lf, it.hf) }
        .distinctUntilChanged()

    // 4. 基线结果 (给 BaselineFragment)
    // 关心：是否在采集中，以及当前的 RMSSD
    val baselineData: Flow<Double> = repository.metricsFlow
        .map { it.rmssd }
        .distinctUntilChanged()

    // 5. 实验模式数据 (给 ExperimentFragment)
    // 关心：30s RMSSD (UI显示) + 长窗口 RMSSD (策略反馈)
    // 不使用 distinctUntilChanged：RMSSD 恢复时（从 0 变为非零）需要立即通知 UI，
    // 且反馈值每秒都在变化，去重会导致恢复延迟或丢失更新
    val experimentData: Flow<Pair<Double, Double>> = repository.metricsFlow
        .map { Pair(it.rmssd, it.strategyFeedbackValue) }

    // ============================================================================================
    //  Business Logic (干预控制)
    // ============================================================================================

    /**
     * 设置干预策略
     */
    fun setConfig(config: InterventionConfig) {
        if (checkManager()) {
            interventionManager.applyConfig(config)
        }
    }

    /**
     * 开始干预
     */
    fun startIntervention() {
        if (checkManager() && checkConnection()) {
            interventionManager.startIntervention()
        }
    }

    /**
     * 停止干预
     */
    fun stopIntervention() {
        if (checkManager()) {
            interventionManager.stopIntervention()
        }
    }

    /**
     * 手动/算法 触发的参数更新通知
     * (主要用于预测模式下，通知 Repository 进入洗脱期)
     */
    fun notifyParamChanged() {
        repository.notifyParamChanged()
    }

    // ============================================================================================
    //  Bluetooth Bridge (数据入口)
    // ============================================================================================

    /**
     * 核心入口：接收蓝牙原始数据包
     * 由 Activity 的 BluetoothCallback 调用
     */
    fun pushRawBluetoothData(bytes: ByteArray) {
        // ViewModel 不做耗时解析，直接扔给 Repository 的协程处理
        repository.onRawBytesReceived(bytes)
    }

    /** 将腕带 BLE 层已经解析并换算为 mV 的 ECG 样本送入实时波形。 */
    fun pushWristbandWaveform(samplesMv: DoubleArray, continuous: Boolean = true) {
        repository.onWristbandSamplesReceived(samplesMv, continuous)
    }

    /**
     * 清除缓存数据 (例如用户点击"重新采集"时)
     */
    fun clearData() {
        repository.clearData()
    }

    // --- 内部辅助方法 ---

    private fun checkManager(): Boolean {
        return if (::interventionManager.isInitialized) {
            true
        } else {
            // Log.e("MainViewModel", "InterventionManager 未初始化")
            false
        }
    }

    private fun checkConnection(): Boolean {
        // 假设 DeviceViewModel 有一个 Boolean LiveData/StateFlow
        return if (::deviceViewModel.isInitialized && deviceViewModel.device2Connected.value == true) {
            true
        } else {
            // Log.w("MainViewModel", "设备未连接")
            false
        }
    }
}
