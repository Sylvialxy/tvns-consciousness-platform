package com.example.platform.ui

import android.os.Handler
import android.os.Looper
import com.example.platform.ui.widgets.EcgView
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 心电图展示管理器
 * 负责维护原始 ECG 数据队列，处理直流去除(DC Removal)，并驱动 EcgView 绘制。
 */
class EcgDisplayManager(
    private val ecgView: EcgView
) {
    // --- 配置参数 ---
    private val sampleRate = 200 // 采样率
    private val refreshIntervalMs = 40L // UI 刷新频率 (约 25fps)

    // 缓存设置：为了支持 HRV 分析，我们需要保留较长时间的数据
    // 例如保留 10 分钟数据: 200Hz * 60s * 10 = 120,000 点
    private val maxHistorySize = 120_000

    // --- 内部组件 ---
    private val mainHandler = Handler(Looper.getMainLooper())

    // 1. 历史原始数据队列 (存储 Int 类型的 ADC 值)
    // 使用 Deque 以便高效地从头部移除旧数据，从尾部添加新数据
    private val rawDataDeque = LinkedBlockingDeque<Int>()

    // 2. 待绘制缓冲区 (用于线程间传递给 View)
    private val pendingDrawQueue = LinkedBlockingDeque<Int>()

    // 调度器
    private var scheduler: ScheduledExecutorService? = null

    @Volatile
    private var isRunning = false

    /**
     * 启动绘制任务
     */
    fun start() {
        if (isRunning) return
        isRunning = true

        scheduler = Executors.newSingleThreadScheduledExecutor()
        // 定时从 pendingQueue 取数据，处理后交给 View
        scheduler?.scheduleWithFixedDelay({
            processAndDraw()
        }, 0, refreshIntervalMs, TimeUnit.MILLISECONDS)
    }

    /**
     * 停止绘制任务
     */
    fun stop() {
        isRunning = false
        scheduler?.shutdownNow()
        scheduler = null
    }

    /**
     * 销毁并清理资源
     */
    fun destroy() {
        stop()
        rawDataDeque.clear()
        pendingDrawQueue.clear()
        mainHandler.removeCallbacksAndMessages(null)
    }

    /**
     * 添加单个原始数据点 (ADC值)
     */
    fun addData(rawAdcValue: Int) {
        addToQueues(listOf(rawAdcValue))
    }

    /**
     * 批量添加原始数据点
     */
    fun addDataList(rawAdcValues: List<Int>) {
        addToQueues(rawAdcValues)
    }

    private fun addToQueues(values: List<Int>) {
        // 1. 存入历史队列 (用于 HRV 计算)
        val overflow = (rawDataDeque.size + values.size) - maxHistorySize
        if (overflow > 0) {
            repeat(overflow) { rawDataDeque.pollFirst() }
        }
        rawDataDeque.addAll(values)

        // 2. 存入待绘制队列 (用于实时显示)
        // 限制待绘制队列大小，防止 UI 卡顿时积压太多导致瞬间快进
        if (pendingDrawQueue.size + values.size > sampleRate * 2) {
            pendingDrawQueue.clear() // 极端情况丢帧保实时性
        }
        pendingDrawQueue.addAll(values)
    }

    // --- 核心逻辑：数据处理与绘制 ---

    private fun processAndDraw() {
        if (pendingDrawQueue.isEmpty()) return

        // 取出所有待绘制的数据
        val tempRawList = ArrayList<Int>()
        pendingDrawQueue.drainTo(tempRawList)

        if (tempRawList.isEmpty()) return

        // 【实时显示处理逻辑】
        // 这里我们需要一个基准值来去除 DC。
        // 为了实时显示的流畅性，我们通常使用最近一段数据的平均值，或者直接计算这批数据的平均值。
        // 使用 1000.0 作为缩放因子 (对应您的 removeDCWithMovingAverage 逻辑)

        // 计算当前批次的平均值作为局部基线 (简单去直流)
        // 注意：更严谨的做法是使用高通滤波器，但这里为了匹配您的逻辑，使用平均值减法
        val batchAvg = tempRawList.average()

        // 转换为 View 需要的 Double (mV)
        val processedForView = tempRawList.map { raw ->
            // (原始值 - 基线) / 1000.0
            (raw - batchAvg) / 1000.0
        }

        // 主线程更新 View
        mainHandler.post {
            ecgView.addDataList(processedForView)
        }
    }

    // =========================================================================
    //  您要求的必备数据处理函数 (用于业务逻辑/HRV分析)
    // =========================================================================

    /**
     * 获取全部缓存数据的处理结果 (去除 DC / 1000.0)
     * 对应您提供的 removeDCWithMovingAverage 逻辑
     */
    fun getEcgData(): DoubleArray {
        // 线程安全地获取当前所有数据的快照
        val copy = rawDataDeque.toList()
        return removeDCWithMovingAverage(copy)
    }

    /**
     * 获取最近 N 秒的数据 (去除 DC / 6727.4)
     * 专门用于 HRV 计算
     */
    fun getLastEcgData(seconds: Int): DoubleArray {
        val samplesNeeded = seconds * sampleRate
        // 从队尾截取所需长度
        val fullList = rawDataDeque.toList()
        val copy = if (fullList.size > samplesNeeded) {
            fullList.takeLast(samplesNeeded)
        } else {
            fullList // 数据不足时返回所有
        }

        if (copy.isEmpty()) return DoubleArray(0)

        // 【关键】HRV 分析使用特定的转换系数 6727.4
        val avg = copy.average()
        return copy.map { (it - avg) / 6727.4 }.toDoubleArray()
    }

    /**
     * 内部复用的通用处理逻辑
     */
    private fun removeDCWithMovingAverage(data: List<Int>): DoubleArray {
        if (data.isEmpty()) return DoubleArray(0)

        val avg = data.average()
        // 【关键】普通获取数据使用 1000.0 系数
        return data.map { (it - avg) / 1000.0 }.toDoubleArray()
    }

    /**
     * 获取当前缓冲区的原始数据量
     */
    fun getDataSize(): Int {
        return rawDataDeque.size
    }

    /**
     * 清空所有数据
     */
    fun clearData() {
        rawDataDeque.clear()
        pendingDrawQueue.clear()
        // 可以在这里调用 view.clear() 如果 view 支持
    }
}