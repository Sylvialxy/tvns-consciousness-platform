package com.example.platform.ecg

import android.util.Log
import com.example.platform.logic.heartrate.FeedbackMetric
import com.example.platform.bluetooth.ByteUtil
import com.example.platform.logic.AppMode
import com.example.platform.logic.heartrate.ParallelShadow
import com.example.platform.logic.strategy.InterventionStrategy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.ArrayDeque


class EcgDataRepository private constructor() {
    companion object {
        val instance by lazy { EcgDataRepository() }
        private const val TAG = "EcgDataRepository"
        private const val VOLTAGE_SCALE = 6727.4
        private const val SAMPLE_RATE = 200 // 200Hz
        const val FEEDBACK_WINDOW_SECONDS = 60
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val wristbandAlgorithmNotch = WristControlNotch()
    private val wristbandResampler = StreamingEcgResampler(inputRateHz = 250, outputRateHz = 200)
    private val triggerAnalyzer = TriggerEcgAnalyzer()
    private class Audit(val loop: ParallelShadow, val send: (ParallelShadow.Batch)->Unit) {
        var gapPending = false
    }
    @Volatile private var audit: Audit? = null
    internal fun startAudit(loop: ParallelShadow, send: (ParallelShadow.Batch)->Unit) { audit=Audit(loop,send) }
    internal fun stopAudit() { audit=null }
    @Volatile internal var filteredPreview = FilteredPreview()
        private set
    private val analysis = OrderedEcgWorker("ECG-control") { Log.e(TAG, "ECG 分析失败", it) }
    private val previewWorker = OrderedEcgWorker("ECG-preview") { Log.e(TAG, "滤波参考计算失败", it) }
    @Volatile private var collectionEpoch = 0L
    @Volatile private var packetAt = -1L
    @Volatile private var resultAt = -1L
    @Volatile private var gapAt = -1L
    @Volatile private var gapCause = ""

    fun timeoutDetail(now: Long): String = when {
        packetAt < 0 -> "未收到腕表心电包"
        now - packetAt > 3000 -> "腕表心电包已中断 ${(now-packetAt)/1000} 秒"
        resultAt >= 0 && now-resultAt in 0..1500 -> "分析结果已生成，闭环未及时接收"
        gapAt > resultAt && gapAt >= 0 -> "$gapCause，连续窗口重建中"
        else -> "腕表仍在收包，分析结果未及时更新"
    }
    @Volatile private var liveSampleCount = 0L
    val liveWindowSeconds: Int get() = (liveSampleCount / 200).toInt()
    private val spectrumWindow = ControlSpectrumWindow()
    @Volatile private var lfHfUpdatedAtMs = 0L
    @Volatile private var nuHfValue: Double? = null
    @Volatile private var lfHfValue: Double? = null
    @Volatile private var frequencyGeneration = 0L
    @Volatile private var frequencyUpdatedAtMs = 0L
    private val _liveFrequency = MutableStateFlow<Pair<Double, Double>?>(null)
    val liveFrequency = _liveFrequency.asStateFlow()
    private val calculationMutex = Mutex()
    @Volatile private var dataGeneration = 0L
    @Volatile var liveDataGeneration = 0L
        private set
    private val qualityStats=com.example.platform.logic.heartrate.MetricQualityStats()
    fun metricQualitySummary(metric:com.example.platform.logic.heartrate.FeedbackMetric,now:Long):String=qualityStats.summary(metric,now)
    private val wristIntegrity = WristEcgIntegrity()
    private val _triggerFlow = MutableStateFlow<com.example.platform.logic.heartrate.TriggerEcgSample?>(null)
    val triggerFlow = _triggerFlow.asStateFlow()

    // --- 状态控制 ---
    @Volatile private var currentMode = AppMode.IDLE
    private var currentStrategy = InterventionStrategy.NONE
    private var baselineWindowSeconds = 300

    // 洗脱期控制 (用于预测模式)
    private var washoutEndTime: Long = 0
    private val WASHOUT_DURATION_MS = 3 * 60 * 1000L // 3分钟洗脱期

    // 实验模式子阶段控制
    private var experimentIsBaseline = true // true=基线阶段(2.5min窗口), false=干预阶段(5min窗口)

    // --- 输出流 ---
    // 实时波形 (始终活跃，除非 IDLE)
    private val _waveformFlow = MutableSharedFlow<DoubleArray>(replay = 0)
    val waveformFlow = _waveformFlow.asSharedFlow()

    // 指标流 (根据模式输出)
    private val _metricsFlow = MutableStateFlow(EcgMetricsState())
    val metricsFlow = _metricsFlow.asStateFlow()

    // --- 数据缓存 ---
    // 原始数据循环队列，最大存储 5分钟 + 冗余
    private val MAX_BUFFER_SIZE = 200 * 60 * 5 + 2000
    private val rawDataBuffer = ArrayDeque<Int>(MAX_BUFFER_SIZE)

    val bufferedWindowSeconds:Int get()=synchronized(rawDataBuffer) { (rawDataBuffer.size/SAMPLE_RATE).coerceAtMost(300) }

    // 基线模式专用缓存 (用于存储整个基线期的 RMSSD 序列或其他特征)
    private val baselineRmssdList = ArrayList<Double>()

    // 计数器
    private var processCounter = 0
    private val CALC_INTERVAL = 200 // 1秒计算一次

    private var hrvbIntervalCounter = 0

    // 实验模式 UI 更新计数器 (每30秒更新一次UI显示)
    private var experimentUiUpdateCounter = 0
    private val EXPERIMENT_UI_UPDATE_INTERVAL = 30 // 30秒

    // 实验模式心率计数器 (每3秒计算一次)
    private var experimentHrCounter = 0
    private val HR_CALC_INTERVAL = 3 // 3秒

    /**
     * 切换模式
     */
    fun switchMode(mode: AppMode, strategy: InterventionStrategy = InterventionStrategy.NONE, baselineSeconds: Int = 300) {
        synchronized(this) {
            this.currentMode = mode
            this.currentStrategy = strategy
            baselineWindowSeconds = baselineSeconds.coerceAtLeast(30)

            // 模式切换时清理部分状态
            if (mode == AppMode.BASE) {
                baselineRmssdList.clear()
            }
            if (mode == AppMode.IDLE) {
                clearData()
            }
            // 重置 HRVB 计数器
            if (mode == AppMode.HRVB) hrvbIntervalCounter = 0
            // 重置实验模式 UI 更新计数器
            if (mode == AppMode.EXPERIMENT) experimentUiUpdateCounter = 0

            Log.i(TAG, "模式切换: $mode, 策略: $strategy")
        }
    }

    /**
     * 通知参数已发生改变 (用于触发洗脱期)
     * 在 PREDICTION 模式下调用
     */
    fun notifyParamChanged() {
        if (currentStrategy == InterventionStrategy.PREDICTION) {
            washoutEndTime = System.currentTimeMillis() + WASHOUT_DURATION_MS
            Log.i(TAG, "参数改变，进入洗脱期，持续 3分钟")
        }
    }

    /**
     * 切换实验模式子阶段
     * @param isBaseline true=基线阶段(2.5min窗口RMSSD), false=干预阶段(5min窗口RMSSD)
     */
    fun switchExperimentPhase(isBaseline: Boolean) {
        experimentIsBaseline = isBaseline
        Log.i(TAG, "实验模式子阶段切换: ${if (isBaseline) "基线(2.5min窗口)" else "干预(5min窗口)"}")
    }

    /**
     * 结束基线采集并获取结果
     */
    fun finishBaselineAndGetResult(preserveBuffer: Boolean = false): Double {
        if (baselineRmssdList.isEmpty()) return 0.0
        val avgRmssd = baselineRmssdList.average()
        Log.i(TAG, "基线采集结束，平均 RMSSD: $avgRmssd")
        if (!preserveBuffer) switchMode(AppMode.IDLE)
        return avgRmssd
    }

    // --- 数据入口 ---

    fun onRawBytesReceived(bytes: ByteArray) {
        // IDLE 模式下完全不处理，节省资源
        if (currentMode == AppMode.IDLE) return

        scope.launch {
            val ecgDataList = try {
                ByteUtil.parseEcgDataPacket(bytes)
            } catch (e: Exception) {
                return@launch
            }
            if (ecgDataList.isEmpty()) return@launch

            val rawValues = ecgDataList.map { it.ecg1 }

            // 1. 发送波形 (所有非 IDLE 模式都需要)
            // 【修复】不再每个 batch 单独减均值，batch 级去均值会导致包边界基线跳跃，
            // 基线漂移由显示端（EcgView）的专用高通滤波器统一处理。
            val cleanBatch = rawValues.map { it / VOLTAGE_SCALE }.toDoubleArray()
            _waveformFlow.emit(cleanBatch)

            // 2. 存入缓存
            synchronized(rawDataBuffer) {
                rawDataBuffer.addAll(rawValues)
                while (rawDataBuffer.size > MAX_BUFFER_SIZE) {
                    rawDataBuffer.removeFirst()
                }
            }

            // 3. 触发计算逻辑 (1秒一次)
            processCounter += rawValues.size
            if (processCounter >= CALC_INTERVAL) {
                processCounter = 0
                dispatchCalculation()
            }
        }
    }

    /**
     * 分级计算调度中心
     */
    private suspend fun dispatchCalculation() {
        // 获取当前数据的快照（转为 Double）
        val snapshot: DoubleArray
        synchronized(rawDataBuffer) {
            if (rawDataBuffer.isEmpty()) return
            snapshot = rawDataBuffer.map { it.toDouble() }.toDoubleArray()
        }

        // 去直流预处理 (全量数据的预处理比较耗时，实际应根据所需窗口截取后再处理)
        // 这里为了简化逻辑，在具体计算方法里截取

        when (currentMode) {
            AppMode.BASE -> calculateForBase(snapshot)
            AppMode.tVNS -> calculateForTvns(snapshot)
            AppMode.HRVB -> calculateForHrvb(snapshot)
            AppMode.EXPERIMENT -> calculateForExperiment(snapshot)
            else -> {} // IDLE 不进这里
        }
    }

    // --- 模式具体计算逻辑 ---
    /**
     * HRVB 模式专用计算逻辑
     * 1. 平均心率：1s 计算一次 (使用 30s 滑动窗口)
     * 2. RMSSD：1s 计算一次 (使用 5min 滑动窗口)
     * 3. Coherence：2min 数据后，每 5s 计算一次
     */
    private suspend fun calculateForHrvb(buffer: DoubleArray) {
        val winSize30s = 30 * SAMPLE_RATE
        val winSize5min = 5 * 60 * SAMPLE_RATE
        val winSize2min = 2 * 60 * SAMPLE_RATE

        // 1. 计算平滑平均心率 (30s 窗口)
        var smoothHr = 0
        if (buffer.size >= winSize30s) {
            val data30s = removeDcAndScale(buffer.takeLast(winSize30s).toDoubleArray())
            smoothHr = EcgProcessor.calculateHeartRate(data30s)
        } else if (buffer.size > SAMPLE_RATE * 5) {
            val tempBuffer = removeDcAndScale(buffer.takeLast(buffer.size).toDoubleArray())
            smoothHr = EcgProcessor.calculateHeartRate(tempBuffer)
        }

        // 2. 计算 RMSSD (5min 窗口)
        var uiRmssd = 0.0
        if (buffer.size >= winSize5min) {
            val data5min = removeDcAndScale(buffer.takeLast(winSize5min).toDoubleArray())
            uiRmssd = EcgProcessor.calculateRMSSD(data5min)
        }

        // 2. 计算 Coherence (每 5秒 执行一次，且需要 2min 数据)
        hrvbIntervalCounter++

        // 获取当前状态中的 coherence，默认保持不变
        var currentCoherence = _metricsFlow.value.coherence

        if (hrvbIntervalCounter >= 5) {
            hrvbIntervalCounter = 0 // 重置计数器

            if (buffer.size >= winSize2min) {
                val data2min = removeDcAndScale(buffer.takeLast(winSize2min).toDoubleArray())
                val newCoherence = EcgProcessor.calculateCoherence(data2min)

                if (!newCoherence.isNaN()) {
                    currentCoherence = newCoherence
                    Log.d(TAG, "HRVB Coherence 更新: $currentCoherence")
                }
            }
        }

        // 发送数据
        _metricsFlow.emit(EcgMetricsState(
            heartRate = smoothHr.toDouble(),
            rmssd = uiRmssd,
            coherence = currentCoherence, // 注意：如果不足 2min，这里发的是 0.0 或上一次的值

            // HRVB 模式下，不需要 strategyFeedbackValue
            strategyFeedbackValue = 0.0,
            isValidForFeedback = true
        ))
    }

    /**
     * 基线模式：按调用方指定窗口计算 RMSSD，默认保留原有 5 分钟窗口
     */
    private suspend fun calculateForBase(buffer: DoubleArray) {
        val winSize5min = baselineWindowSeconds * SAMPLE_RATE
        if (buffer.size < winSize5min) return

        val data5min = buffer.takeLast(winSize5min).toDoubleArray()
        val processed = removeDcAndScale(data5min)
        val rmssd = EcgProcessor.calculateRMSSD(processed)

        if (rmssd > 0) {
            baselineRmssdList.add(rmssd)
            // 发送给 UI 实时看
            _metricsFlow.emit(EcgMetricsState(rmssd = rmssd, calculatedAtMs = android.os.SystemClock.elapsedRealtime()))
        }
    }

    /**
     * 干预模式：RMSSD 使用 60 秒窗口，频域指标使用 5 分钟窗口
     */
    private suspend fun calculateForTvns(buffer: DoubleArray) {
        val winSize30s = 30 * SAMPLE_RATE
        val rmssdWindow = FEEDBACK_WINDOW_SECONDS * SAMPLE_RATE
        val winSize5min = 5 * 60 * SAMPLE_RATE

        // 1. 心率 (30s 窗口，快速响应)
        var hr = 0
        if (buffer.size >= winSize30s) {
            val data = removeDcAndScale(buffer.takeLast(winSize30s).toDoubleArray())
            hr = EcgProcessor.calculateHeartRate(data)
        }

        // RMSSD 使用 60 秒滚动窗口；频域指标仍需 5 分钟。
        var uiRmssd = 0.0
        if (buffer.size >= rmssdWindow) {
            val data = removeDcAndScale(buffer.takeLast(rmssdWindow).toDoubleArray())
            uiRmssd = EcgProcessor.calculateRMSSD(data)
        }

        // 3. 频域指标 (5min 窗口)
        var lf = 0.0
        var hf = 0.0
        var ratio = 0.0
        if (buffer.size >= winSize5min) {
            val data = removeDcAndScale(buffer.takeLast(winSize5min).toDoubleArray())
            val freqMetrics = EcgProcessor.calculateHrvFrequencyMetrics(data)
            lf = freqMetrics.lf
            hf = freqMetrics.hf
            ratio = freqMetrics.lfHfRatio ?: 0.0
        }

        // 4. 策略专用计算 (Feedback Value，与当前 RMSSD 窗口一致)
        var feedbackValue = 0.0
        var isValid = uiRmssd.isFinite() && uiRmssd > 0

        when (currentStrategy) {
            InterventionStrategy.FIXED, InterventionStrategy.LOOP -> {
                // 不需要额外计算
            }

            InterventionStrategy.THRESHOLD -> {
                feedbackValue = uiRmssd
            }

            InterventionStrategy.TREND -> {
                feedbackValue = uiRmssd
            }

            InterventionStrategy.PREDICTION -> {
                val isInWashout = System.currentTimeMillis() < washoutEndTime
                if (isInWashout) {
                    isValid = false
                } else {
                    feedbackValue = uiRmssd
                }
            }
            else -> {}
        }

        // 发送综合数据包
        _metricsFlow.emit(EcgMetricsState(
            heartRate = hr.toDouble(),
            rmssd = uiRmssd,
            lf = lf,
            hf = hf,
            lfHfRatio = ratio,
            strategyFeedbackValue = feedbackValue,
            calculatedAtMs = android.os.SystemClock.elapsedRealtime(),
            isValidForFeedback = isValid
        ))
    }

    /**
     * 实验模式：统一使用 5min 滑动窗口计算 RMSSD
     * UI 显示: 每30s更新一次，值来自5min滑动窗口
     * 策略反馈: 每1s更新，值来自5min滑动窗口
     * 心率: 每3s计算一次 (30s滑动窗口 + 中位数平滑)
     *
     * 【容错】buffer 不足 5min 但 >= 30s 时，退而使用已有数据计算 RMSSD，
     * 避免阶段转换后（clearData）前5分钟完全无 RMSSD 输出。
     */
    private suspend fun calculateForExperiment(buffer: DoubleArray) {
        val winSize5min = 5 * 60 * SAMPLE_RATE
        val winSize30s = 30 * SAMPLE_RATE

        // 5min 滑动窗口 RMSSD（优先），不足时用已有数据计算
        var feedbackRmssd = 0.0
        if (buffer.size >= winSize5min) {
            val data = removeDcAndScale(buffer.takeLast(winSize5min).toDoubleArray())
            feedbackRmssd = EcgProcessor.calculateRMSSD(data)
        } else if (buffer.size >= winSize30s) {
            // buffer 不足 5min 但已有 30s 以上数据，用全部可用数据计算
            val data = removeDcAndScale(buffer)
            feedbackRmssd = EcgProcessor.calculateRMSSD(data)
        }

        // UI RMSSD: 每30s更新一次，值来自5min滑动窗口
        experimentUiUpdateCounter++
        var uiRmssd = _metricsFlow.value.rmssd // 保持上次UI值
        if (experimentUiUpdateCounter >= EXPERIMENT_UI_UPDATE_INTERVAL) {
            experimentUiUpdateCounter = 0
            uiRmssd = feedbackRmssd
        } else if (uiRmssd == 0.0 && feedbackRmssd > 0.0) {
            // 首次有有效数据时立即更新
            uiRmssd = feedbackRmssd
        }

        // 心率: 每3秒计算一次 (30s滑动窗口，EcgProcessor内部使用中位数RR间期，天然抗异常值)
        experimentHrCounter++
        var uiHeartRate = _metricsFlow.value.heartRate
        if (experimentHrCounter >= HR_CALC_INTERVAL) {
            experimentHrCounter = 0
            if (buffer.size >= winSize30s) {
                val hrData = removeDcAndScale(buffer.takeLast(winSize30s).toDoubleArray())
                uiHeartRate = EcgProcessor.calculateHeartRate(hrData).toDouble()
            } else if (buffer.size > SAMPLE_RATE * 5) {
                // 数据不足30s但有5s以上时也尝试计算
                val hrData = removeDcAndScale(buffer)
                uiHeartRate = EcgProcessor.calculateHeartRate(hrData).toDouble()
            }
        }

        _metricsFlow.emit(EcgMetricsState(
            heartRate = uiHeartRate,
            rmssd = uiRmssd,
            strategyFeedbackValue = feedbackRmssd,
            isValidForFeedback = feedbackRmssd > 0
        ))
    }

    /**
     * 腕带数据在 BLE 层已经完成拆包和 24 位有符号数到 mV 的换算。
     * 显示和 CSV 保持腕带原生 250 Hz；算法分支经 50 Hz 陷波和 250→200 Hz
     * 重采样后送入旧指标算法。
     */
    fun onWristbandSamplesReceived(samplesMv: DoubleArray, continuous: Boolean = true) {
        if (samplesMv.isEmpty()) return
        val epoch = collectionEpoch
        val at = android.os.SystemClock.elapsedRealtime()
        packetAt = at
        val packet = samplesMv.copyOf()
        analysis.submit { gap ->
            synchronized(this) {
                if (epoch != collectionEpoch) return@synchronized
                val wait = android.os.SystemClock.elapsedRealtime() - at
                if (gap || !continuous) {
                    gapCause = if (gap) "分析队列溢出或任务失败" else "腕表包序号不连续"
                    gapAt = at
                }
                processPacket(packet, continuous && !gap, at)
                val total = android.os.SystemClock.elapsedRealtime() - at
                if (gap || total >= 250) Log.w(TAG, "ECG 排队=${wait}ms 处理=${total-wait}ms 队列丢包=$gap")
            }
        }
    }

    private fun processPacket(samplesMv: DoubleArray, continuous: Boolean, frameAt: Long) {
        if (!continuous) {
            // Never join RR intervals across a packet gap or a collection restart.
            com.example.platform.logic.heartrate.FeedbackMetric.values().forEach {
                qualityStats.observe(it,android.os.SystemClock.elapsedRealtime(),"采集包不连续，计算窗口重建")
            }
            clearData(resetQuality=false)
        }
        // BLE 回调按包到达顺序执行；滤波与重采样在此同步完成，避免多个协程改变包顺序。
        val algorithmInputMv = wristbandAlgorithmNotch.process(samplesMv)
        val resampledMv = wristbandResampler.process(algorithmInputMv)
        liveSampleCount += resampledMv.size
        val integrityIssue=wristIntegrity.accept(samplesMv)
        val recoveryOnly = wristIntegrity.mainsRecoveryOnly
        val liveResult = triggerAnalyzer.acceptControl(resampledMv, frameAt, integrityIssue, algorithmInputMv, recoveryOnly, wristIntegrity)
        val artifact = triggerAnalyzer.artifactAtFrame
        if (integrityIssue != null || artifact) {
            frequencyGeneration++
            frequencyUpdatedAtMs=0L; lfHfUpdatedAtMs=0L; nuHfValue=null;lfHfValue=null; _liveFrequency.value = null
        }
        val batches = spectrumWindow.acceptControl(resampledMv, integrityIssue, recoveryOnly,
            liveResult != null, triggerAnalyzer.verifiedTailSamples, artifact)
        for (batch in batches) {
            val snapshot = batch.samples
            val targets = batch.targets
            val epoch = frequencyGeneration
            val generation = dataGeneration
            scope.launch {
                calculationMutex.withLock {
                    if (generation != dataGeneration || epoch != frequencyGeneration) return@withLock
                    val metrics = EcgProcessor.controlSpectrum(snapshot)
                    val sum = metrics.lf + metrics.hf
                    val valid = sum.isFinite() && sum > 0 && metrics.hf > 0 && metrics.lf >= 0
                    // Same monitor as processPacket and clearData. Never hold it during FFT.
                    synchronized(this@EcgDataRepository) {
                        if (generation != dataGeneration || epoch != frequencyGeneration) return@synchronized
                        if (FeedbackMetric.NUHF in targets && frameAt > frequencyUpdatedAtMs) {
                            nuHfValue = if (valid) 100 * (metrics.hf / sum) else null
                            frequencyUpdatedAtMs = frameAt
                            spectrumWindow.completed(FeedbackMetric.NUHF, nuHfValue != null)
                        }
                        if (FeedbackMetric.LF_HF in targets && frameAt > lfHfUpdatedAtMs) {
                            lfHfValue = if (valid) (metrics.lf / metrics.hf).takeIf { it.isFinite() } else null
                            lfHfUpdatedAtMs = frameAt
                            spectrumWindow.completed(FeedbackMetric.LF_HF, lfHfValue != null)
                        }
                        _liveFrequency.value = nuHfValue?.let { nu -> lfHfValue?.let { nu to it } }
                    }
                }
            }
        }

        // Reuse the real-time HR estimator for acquisition feedback in every page.
        // RMSSD 策略使用独立的滚动窗口计算。
        val mainsOnly = wristIntegrity.mainsOnly
        val generationAtReceipt = dataGeneration
        val preview = filteredPreview
        val observer = audit
        val formal = liveResult?.copy(nuHf=nuHfValue, lfHf=lfHfValue, frequencyUpdatedAtMs=frequencyUpdatedAtMs, lfHfUpdatedAtMs=lfHfUpdatedAtMs)
        val seconds = liveWindowSeconds
        previewWorker.submit { gap ->
            if (generationAtReceipt == dataGeneration) {
                if (gap) preview.reset()
                if (gap || !continuous) observer?.gapPending=true
                preview.accept(algorithmInputMv,resampledMv,frameAt,mainsOnly,integrityIssue,observer!=null)
                val frame=preview.comparison
                if (observer!=null && observer===audit && frame!=null && generationAtReceipt==dataGeneration) {
                    val report=observer.loop.accept(frame,formal,seconds,preview.spectralSeconds,observer.gapPending)
                    observer.gapPending=false
                    scope.launch(Dispatchers.Main) {
                        if (observer===audit) runCatching { observer.send(report) }
                            .onFailure { Log.e(TAG,"对照记录失败",it) }
                    }
                }
            }
        }
        if(formal!=null) {
            val result=formal
            com.example.platform.logic.heartrate.FeedbackMetric.values().forEach { metric ->
                val issue=metric.displayIssue(result) ?: when {
                    metric.value(result)==null -> "等待有效指标"
                    result.receivedAtMs-metric.updatedAt(result) !in 0..(metric.intervalSeconds*2000L+1500) -> "结果已过期"
                    else -> null
                }
                qualityStats.observe(metric,result.receivedAtMs,issue)
            }
            if (android.os.SystemClock.elapsedRealtime() - frameAt <= 1500) {
                resultAt = frameAt
                _triggerFlow.value=result.copy(publishedAtMs=android.os.SystemClock.elapsedRealtime())
            }
            else Log.w(TAG, "ECG 分析结果过期，已丢弃")
        }
        if (currentMode == AppMode.HEART_RATE_TRIGGER || currentMode == AppMode.IDLE) {
            scope.launch { _waveformFlow.emit(samplesMv.copyOf()) }
            return
        }
        if (integrityIssue != null) {
            clearData(resetQuality=false)
            scope.launch { _waveformFlow.emit(samplesMv.copyOf()) }
            return
        }
        val rawEquivalent = resampledMv.map { (it * VOLTAGE_SCALE).toInt() }
        synchronized(rawDataBuffer) {
            rawDataBuffer.addAll(rawEquivalent)
            while (rawDataBuffer.size > MAX_BUFFER_SIZE) rawDataBuffer.removeFirst()
        }
        processCounter += rawEquivalent.size
        val shouldCalculate = processCounter >= CALC_INTERVAL
        if (shouldCalculate) processCounter %= CALC_INTERVAL

        val generation = dataGeneration
        scope.launch {
            // 显示保持腕带原始 250 Hz；EcgView 使用独立显示滤波，CSV 不受影响。
            _waveformFlow.emit(samplesMv.copyOf())
            if (shouldCalculate) calculationMutex.withLock {
                if (generation == dataGeneration) dispatchCalculation()
                // A reset during calculation must not resurrect stale measurements.
                if (generation != dataGeneration) _metricsFlow.value = EcgMetricsState()
            }
        }
    }

    /**
     * 数据预处理：归一化到标准幅度范围
     * 只做缩放，不再减均值——去基线由 EcgProcessor 内部的带通滤波器负责。
     * 全局去均值在长窗口(5min)上会因基线漂移而产生偏差。
     */
    private fun removeDcAndScale(data: DoubleArray): DoubleArray {
        if (data.isEmpty()) return DoubleArray(0)
        return DoubleArray(data.size) { i ->
            data[i] / VOLTAGE_SCALE
        }
    }

    @Synchronized fun clearData(resetQuality:Boolean=true) {
        if(resetQuality) {
            analysis.discardPending()
            packetAt = -1L; resultAt = -1L; gapAt = -1L
            collectionEpoch++; qualityStats.reset();liveDataGeneration++
        }
        previewWorker.discardPending()
        dataGeneration++
        triggerAnalyzer.reset()
        filteredPreview = FilteredPreview()
        liveSampleCount = 0
        frequencyGeneration++
        spectrumWindow.reset(); frequencyUpdatedAtMs=0L; lfHfUpdatedAtMs=0L; nuHfValue=null;lfHfValue=null; _liveFrequency.value = null
        wristIntegrity.reset()
        _triggerFlow.value = null
        synchronized(rawDataBuffer) { rawDataBuffer.clear() }
        processCounter = 0
        experimentUiUpdateCounter = 0
        experimentHrCounter = 0
        baselineRmssdList.clear()
        wristbandAlgorithmNotch.reset()
        wristbandResampler.reset()
        _metricsFlow.tryEmit(EcgMetricsState())
    }
}
