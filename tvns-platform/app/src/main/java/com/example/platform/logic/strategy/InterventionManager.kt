package com.example.platform.logic.strategy

import android.util.Log
import com.example.platform.ecg.EcgDataRepository
import com.example.platform.tvns.TvnsController
import com.example.platform.logic.AppMode
import com.example.platform.logic.algorithm.BayesianOptimizer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * 干预管理器 (闭环反馈核心)
 */
class InterventionManager(
    private val tvnsController: TvnsController,
    private val ecgRepository: EcgDataRepository, // 注入数据仓库
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
) {
    private var currentConfig: InterventionConfig? = null

    // 专门用于闭环反馈监听的 Job
    private var feedbackJob: Job? = null

    // 趋势分析的历史数据缓存
    private val trendHistory = ArrayDeque<Double>()

    /**
     * 设置配置
     */
    fun applyConfig(config: InterventionConfig) {
        currentConfig = config
        Log.d("InterventionManager", "策略配置已更新: $config")
    }

    /**
     * 启动干预
     */
    fun startIntervention(intensity: Int? = null) {
        if (intensity != null) currentConfig = currentConfig?.withIntensity(intensity)
        val config = currentConfig
        if (config == null) {
            stopFeedbackJob()
            ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.FIXED)
            tvnsController.startSelectedMode(intensity ?: 0)
            return
        }

        // 1. 清理旧任务
        stopFeedbackJob()
        trendHistory.clear()

        // 2. 根据策略类型，通知数据层切换模式，并执行逻辑
        when (config) {
            is InterventionConfig.Fixed -> {
                ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.FIXED)
                executeFixed(config)
            }
            is InterventionConfig.Loop -> {
                ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.LOOP)
                executeLoop(config)
            }
            is InterventionConfig.Threshold -> {
                ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.THRESHOLD)
                executeThreshold(config)
            }
            is InterventionConfig.Trend -> {
                ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.TREND)
                executeTrend(config)
            }
            is InterventionConfig.Bayes -> {
                ecgRepository.switchMode(AppMode.tVNS, InterventionStrategy.PREDICTION)
                executeBayes(config)
            }
        }
    }

    /**
     * 停止干预
     */
    fun stopIntervention() {
        stopFeedbackJob()
        // 停止设备
        tvnsController.stop()
        // 数据层切回 IDLE，停止计算
        ecgRepository.switchMode(AppMode.IDLE)
        Log.i("InterventionManager", "干预已停止")
    }

    private fun stopFeedbackJob() {
        feedbackJob?.cancel()
        feedbackJob = null
    }

    fun updateIntensity(level: Int) {
        currentConfig = currentConfig?.withIntensity(level)
        tvnsController.updateIntensity(level)
    }

    // --- 简单开环策略 ---

    private fun executeFixed(config: InterventionConfig.Fixed) {
        tvnsController.start(config.param)
    }

    private fun executeLoop(config: InterventionConfig.Loop) {
        if (config.params.isEmpty()) return

        // 这里的 loopJob 可以复用 feedbackJob 变量，或者单独开一个
        feedbackJob = scope.launch {
            Log.i("InterventionManager", "开始多参数轮询")
            for ((index, param) in config.params.withIndex()) {
                if (!isActive) break
                tvnsController.updateParameters(param)
                // 轮询间隔
                delay(config.interval * 60 * 1000L)
            }
            if (isActive) {
                tvnsController.stop()
                ecgRepository.switchMode(AppMode.IDLE)
            }
        }
    }

    // --- 闭环反馈策略 (核心实现) ---

    /**
     * 阈值策略
     * 逻辑：实时(5min窗口) > 基线 * 1.2 -> 维持型；否则 -> 增强型
     */
    private fun executeThreshold(config: InterventionConfig.Threshold) {
        // 1. 获取基线 (如果没有基线，降级为直接运行增强型)
        val baselineMetrics = ecgRepository.finishBaselineAndGetResult()
        if (baselineMetrics == null || baselineMetrics <= 0) {
            Log.w("InterventionManager", "无基线数据，阈值策略降级为[固定增强型]")
            tvnsController.start(config.enhancedParam)
            return
        }

        val targetRmssd = baselineMetrics * 1.2
        Log.i("InterventionManager", "启动阈值策略。基线:${baselineMetrics}, 目标: > $targetRmssd")

        // 2. 初始动作：默认先增强
        tvnsController.start(config.enhancedParam)
        var isMaintenance = false

        // 3. 监听反馈
        feedbackJob = scope.launch(Dispatchers.Default) {
            ecgRepository.metricsFlow.collectLatest { state ->
                // strategyFeedbackValue 在 Threshold 模式下是 5min RMSSD
                val currentVal = state.strategyFeedbackValue
                if (currentVal <= 0) return@collectLatest

                if (currentVal > targetRmssd) {
                    // 状态达标 -> 切换维持型
                    if (!isMaintenance) {
                        Log.i("InterventionManager", "状态达标($currentVal), 切换至[维持型]")
                        tvnsController.updateParameters(config.maintenanceParam)
                        isMaintenance = true
                    }
                } else {
                    // 状态未达标/回落 -> 切换增强型
                    if (isMaintenance) {
                        Log.i("InterventionManager", "状态回落($currentVal), 切换至[增强型]")
                        tvnsController.updateParameters(config.enhancedParam)
                        isMaintenance = false
                    }
                }
            }
        }
    }

    /**
     * 趋势策略：基于双均线交叉 (Dual Moving Average Crossover)
     * 逻辑：
     * - 短期均线 上穿 长期均线 (趋势上升) -> 说明当前状态良好，切换为 [维持型] 避免过度刺激
     * - 短期均线 下穿 长期均线 (趋势下降) -> 说明状态回落或低迷，切换为 [增强型] 提升干预力度
     */
    private fun executeTrend(config: InterventionConfig.Trend) {
        Log.i("InterventionManager", ">>> 启动双均线交叉趋势策略")

        // 初始状态默认开启增强型刺激
        tvnsController.start(config.enhancedParam)
        var isMaintenance = false

        // 定义长短均线的滑动窗口大小 (假设 Repo 以 1Hz 的频率发送数据)
        val shortWindowSize = 10  // 快线窗口：反映最近 10 次的即时变化
        val longWindowSize = 60   // 慢线窗口：反映最近 60 次的整体基线趋势

        // 迟滞死区阈值 (Deadband)，防止数据在临界点微小波动导致设备频繁切档
        // 注意：需根据真实 RMSSD 数据的波动量级进行调试 (例如 1.0 或 2.0)
        val threshold = 0.5

        feedbackJob = scope.launch(Dispatchers.Default) {
            ecgRepository.metricsFlow.collectLatest { state ->
                val currentVal = state.strategyFeedbackValue
                if (currentVal <= 0) return@collectLatest

                // 1. 收集历史数据
                trendHistory.addLast(currentVal)

                // 维持队列长度不超过长期窗口的大小
                if (trendHistory.size > longWindowSize) {
                    trendHistory.removeFirst()
                }

                // 2. 只有当数据填满长期窗口后，才开始进行均线交叉判定
                if (trendHistory.size == longWindowSize) {

                    // 计算短期均线 (取队列尾部的 shortWindowSize 个数据)
                    val fastMa = trendHistory.takeLast(shortWindowSize).average()
                    // 计算长期均线 (整个队列的平均值)
                    val slowMa = trendHistory.average()

                    // 3. 策略判定执行
                    if (fastMa > slowMa + threshold) {
                        // 黄金交叉：快线显著高于慢线 -> 迷走张力上升
                        if (!isMaintenance) {
                            Log.i("InterventionManager", "趋势上升 (Fast=${String.format("%.2f", fastMa)}, Slow=${String.format("%.2f", slowMa)}), 切换至 [维持型]")
                            tvnsController.updateParameters(config.maintenanceParam)
                            isMaintenance = true
                        }
                    } else if (fastMa < slowMa - threshold) {
                        // 死亡交叉：快线显著低于慢线 -> 迷走张力下降或低迷
                        if (isMaintenance) {
                            Log.i("InterventionManager", "趋势下降 (Fast=${String.format("%.2f", fastMa)}, Slow=${String.format("%.2f", slowMa)}), 切换至 [增强型]")
                            tvnsController.updateParameters(config.enhancedParam)
                            isMaintenance = false
                        }
                    }
                    // 若 |fastMa - slowMa| <= threshold，则处于死区，保持当前刺激模式不变
                }
            }
        }
    }

    /**
     * 贝叶斯/参数预测策略 (基于 BayesianOptimizer)
     * 逻辑：设置参数 -> 收集指定时间窗口内的 RMSSD -> 输入优化器 -> 获取新参数 -> 循环
     */
    private fun executeBayes(config: InterventionConfig.Bayes) {
        Log.i("InterventionManager", ">>> 启动贝叶斯参数寻优策略 (优化目标: 刺激频率)")

        // 1. 初始化贝叶斯优化器
        // 假设我们在优化刺激频率 (Frequency)，tVNS 常用的频率范围一般在 10Hz 到 30Hz 之间
        // 注意：具体范围请根据您的硬件协议和实验设计进行调整
        val minFrequency = 10.0   // 10 Hz
        val maxFrequency = 30.0   // 30 Hz
        val optimizer = BayesianOptimizer(
            minParam = minFrequency,
            maxParam = maxFrequency,
            explorationRate = 0.5 // 探索率，可根据需要调整
        )

        // 2. 初始参数设定：获取配置的初始频率
        var currentParam = config.initialParam.freq.toDouble()
        // 确保初始值在优化器的搜索范围内
        currentParam = currentParam.coerceIn(minFrequency, maxFrequency)

        tvnsController.start(config.initialParam) // 启动设备
        tvnsController.updateFrequency(currentParam.toInt()) // 下发初始频率指令

        // 3. 定义评估窗口相关变量
        val evaluationWindowMillis = 2 * 60 * 1000L // 例如：每 2 分钟评估一次当前频率的效果
        var windowStartTime = System.currentTimeMillis()
        val currentWindowRmssdList = mutableListOf<Double>()

        feedbackJob = scope.launch(Dispatchers.Default) {
            ecgRepository.metricsFlow.collectLatest { state ->
                // 获取当前实时的 RMSSD
                val currentRmssd = state.strategyFeedbackValue
                if (currentRmssd <= 0) return@collectLatest

                val currentTime = System.currentTimeMillis()

                // 4. 收集当前窗口内的数据
                currentWindowRmssdList.add(currentRmssd)

                // 5. 检查评估窗口是否结束
                if (currentTime - windowStartTime >= evaluationWindowMillis) {

                    // --- 窗口结束，开始执行贝叶斯优化 ---

                    // 5.1 计算当前窗口内 RMSSD 的平均值作为最终得分 (Score)
                    val averageScore = currentWindowRmssdList.average()
                    Log.i("InterventionManager", "评估窗口结束. 频率: ${String.format("%.1f", currentParam)} Hz, 平均RMSSD得分: ${String.format("%.2f", averageScore)}")

                    // 5.2 将观测结果输入优化器
                    optimizer.addObservation(currentParam, averageScore)

                    // 5.3 检查是否已收敛
                    if (optimizer.isConverged()) {
                        Log.i("InterventionManager", "贝叶斯优化已收敛！保持当前最优频率: ${String.format("%.1f", currentParam)} Hz")
                        // 收敛后，可以选择停止反馈循环，或者降低检查频率
                        // 为了演示，这里我们继续使用当前的最优参数，但不再进行新的搜索
                        return@collectLatest
                    }

                    // 5.4 从优化器获取下一个建议的参数
                    val nextParam = optimizer.suggestNextParameter()

                    Log.i("InterventionManager", "贝叶斯优化建议下一次频率: ${String.format("%.1f", nextParam)} Hz")

                    // 5.5 执行参数更新
                    currentParam = nextParam
                    tvnsController.updateFrequency(currentParam.toInt())

                    // 5.6 重置评估窗口，为下一轮准备
                    currentWindowRmssdList.clear()
                    windowStartTime = System.currentTimeMillis()

                    // 如果未来加入洗脱期，在这里调用 ecgRepository.notifyParamChanged()
                }
            }
        }
    }

}
