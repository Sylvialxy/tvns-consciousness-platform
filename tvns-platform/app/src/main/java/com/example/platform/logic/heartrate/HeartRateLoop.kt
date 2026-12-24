package com.example.platform.logic.heartrate

data class HeartRateLoopConfig(
    val baselineSeconds: Int = 60,
    val riseBpm: Double = 10.0,
    val sustainSeconds: Int = 3,
    val stimulationSeconds: Int = 5,
    val cooldownSeconds: Int = 60,
    val recoveryBpm: Double = 5.0,
    val recoverySeconds: Int = 5,
    val continuousBase: Boolean = false,
    val windowVoting: Boolean = false,
    val qualityGraceSeconds: Int = 0,
    val totalSeconds: Int = 1800,
    val metric: FeedbackMetric = FeedbackMetric.HEART_RATE,
    val falling: Boolean = false,
    val initialWindowBaseline: Boolean = false,
    val metricWindowSeconds: Int = metric.warmupSeconds,
    val metricIntervalSeconds: Int = metric.intervalSeconds,
    val percentageChange: Boolean = false
) {
    init {
        require(totalSeconds in 30..86400) { "总运行时长须为30秒～24小时" }
        require(qualityGraceSeconds in 0..30)
        require(baselineSeconds in 30..600) { "基线合格时长须为30～600秒" }
        require(riseBpm.isFinite() && riseBpm > 0 && (if (percentageChange) riseBpm <= 100.0 && kotlin.math.abs(riseBpm * 10 - kotlin.math.round(riseBpm * 10)) < 0.000001 else metric != FeedbackMetric.HEART_RATE || riseBpm in 1.0..50.0)) { "百分比须为0.1～100%，最多一位小数；心率绝对变化为1～50 bpm" }
        require(sustainSeconds in 1..30) { "越阈次数须为1～30" }
        require(stimulationSeconds in 1..totalSeconds) { "B刺激时长须大于0，且不超过总运行时长" }
        require(cooldownSeconds in 1..600 && recoverySeconds in 1..60) { "冷却时长须为1～600秒，恢复持续时长须为1～60秒" }
        require(recoveryBpm.isFinite() && recoveryBpm >= 0 && recoveryBpm < riseBpm) { "恢复增量必须小于触发增量；触发为5时，恢复可设为2，不能同为5" }
    }
}

data class TriggerEcgSample(
    val sequence: Long,
    val receivedAtMs: Long,
    val heartRate: Double?,
    val rmssd: Double?,
    val qualityIssue: String? = null,
    val rmssdStatus: String? = null,
    val rawHeartRate: Double? = heartRate,
    val observedRrMs: List<Double> = emptyList(),
    val heartRateStatus: String? = null,
    val latestBeatSample: Long? = null,
    val rmssdUpdatedAtMs: Long = 0,
    val nuHf: Double? = null,
    val lfHf: Double? = null,
    val frequencyUpdatedAtMs: Long = 0,
    val lfHfUpdatedAtMs: Long = frequencyUpdatedAtMs,
    val heartRateUpdatedAtMs: Long = receivedAtMs,
    val sourceQualityIssue: String? = null,
    val individualQualityAvailable: Boolean = false,
    val publishedAtMs: Long = 0,
    // Only the HR estimator is warming up. Shared ECG/RR checks still apply.
    val hrEstimatorPending: Boolean = false,
    val postArtifactSamples: Int = Int.MAX_VALUE,
    val recoveredMains: Boolean = false,
    val segmentedRmssdPairs: Int = 0
) {
    fun disturbanceWarning(windowSeconds: Int): String? = sourceQualityIssue ?:
        if (postArtifactSamples < windowSeconds * 200)
            "大幅扰动后重建窗口 ${postArtifactSamples/200}/${windowSeconds}秒" else null
}

enum class HeartRateLoopPhase(val label: String) {
    IDLE("未启动"), MANUAL("硬件手动接管，自动策略暂停"), PREPARING("等待基础刺激 A 确认"), RETURNING("等待恢复基础刺激 A"), BASELINE("采集基线"), ARMED("等待指标越阈"),
    STARTING("等待刺激启动确认"), STIMULATING("刺激中"),
    QUALITY_PAUSED("质控暂停"), STOPPING("等待停止确认"), COOLDOWN("A 模式运行 · 再触发锁定"), RECOVERY("A 模式运行 · 等待指标恢复"),
    STOPPED("已停止"), ERROR("异常，请检查设备")
}

enum class HeartRateLoopAction { START, STOP, BASE }

/** Pure event-time state machine. Only fresh, distinct ECG results advance detection. */
class HeartRateLoop private constructor(val config: HeartRateLoopConfig, private val timeoutDetail: (Long) -> String, private val simulationD: Boolean) {
    constructor(config: HeartRateLoopConfig, timeoutDetail: (Long) -> String = { "" }) : this(config, timeoutDetail, false)

    // Only this isolated adapter can select D. Neither engine nor device actions escape.
    internal class SimulationD(config: HeartRateLoopConfig, startMs: Long) {
        private val loop = HeartRateLoop(config.copy(continuousBase=true, windowVoting=true), { "" }, true)
        init { loop.start(startMs); loop.baseConfirmed(startMs) }
        val phase get() = loop.phase
        val faultReason get() = if (phase == HeartRateLoopPhase.ERROR) loop.stopReason else null
        val baseline get() = loop.baseline
        val triggerThreshold get() = loop.triggerThreshold
        val triggerCount get() = loop.triggerCount
        val sustainedSeconds get() = loop.sustainedSeconds
        fun crossed(value: Double) = loop.isBeyond(value, loop.config.riseBpm)
        fun advance(frame: TriggerEcgSample): String {
            val t = frame.receivedAtMs
            if (phase == HeartRateLoopPhase.ERROR || phase == HeartRateLoopPhase.STOPPED) return "SHADOW_METRIC"
            val before = phase
            val actions = loop.sample(frame,t)
            val event = when {
                HeartRateLoopAction.START in actions -> { loop.started(t); "SHADOW_TRIGGER" }
                HeartRateLoopAction.BASE in loop.tick(t) -> { loop.baseConfirmed(t); "SHADOW_RETURN" }
                before != phase -> "SHADOW_PHASE"
                else -> "SHADOW_METRIC"
            }
            if (phase == HeartRateLoopPhase.STOPPING) loop.stopped(t)
            return if (faultReason != null) "SHADOW_FAULT" else event
        }
    }

    var phase = HeartRateLoopPhase.IDLE
        private set
    var baseline: Double? = null
        private set
    var baselineProgressSeconds = 0
        private set
    var sustainedSeconds = 0
        private set
    var triggerCount = 0
        private set
    var successfulTriggers = 0
        private set
    var totalDeadlineMs = 0L
        private set
    var endReason = ""
        private set
    val stopReason: String get() = failure ?: endReason.ifEmpty { "闭环已结束" }
    var stopConfirmed = false
        private set
    private var pauseRequested = false
    private var frozenAt: Long? = null
    private var recoveryAt = -1L
    private var recoveryFrame = -1L
    var pauseReason = ""
        private set
    val resuming get() = frozenAt != null && phase == HeartRateLoopPhase.RETURNING
    internal fun recoveryFresh(now: Long) = recoveryAt >= 0 && now-recoveryFrame in 0..1500L &&
        now-recoveryAt in 0..(config.metricIntervalSeconds*2000L+1500)
    fun canContinue(now: Long) = phase == HeartRateLoopPhase.QUALITY_PAUSED && stopConfirmed &&
        remainingSeconds(now)>0 && recoveryFresh(now)

    internal fun continueAfterQuality(now: Long): List<HeartRateLoopAction> {
        if (!canContinue(now)) return emptyList()
        phase = HeartRateLoopPhase.RETURNING
        stopConfirmed = false
        deadlineMs = now + 15000
        detail = "已确认继续，等待基础刺激 A 回读"
        return listOf(HeartRateLoopAction.BASE)
    }

    private var endedAtMs: Long? = null
    fun remainingSeconds(nowMs: Long): Long = if (totalDeadlineMs == 0L) config.totalSeconds.toLong()
        else ((totalDeadlineMs - (frozenAt ?: endedAtMs ?: nowMs)).coerceAtLeast(0) + 999) / 1000
    var detail = "等待开始"
        private set
    var deadlineMs = 0L
        private set
    private var sessionAt = 0L
    private var lastSequence = -1L
    private var lastMetricAt = -1L
    fun thresholdFor(delta: Double): Double? = baseline?.let { ref ->
        if (config.percentageChange && ref <= 0) return@let null
        val amount = if (config.percentageChange) ref * delta / 100.0 else delta
        val target = ref + (if (config.falling) -1 else 1) * amount
        if (config.metric == FeedbackMetric.NUHF) target.coerceIn(0.0, 100.0) else target
    }
    val triggerThreshold: Double? get() = thresholdFor(config.riseBpm)
    fun isBeyond(value: Double, delta: Double) = thresholdFor(delta)?.let { if(config.falling) value <= it else value >= it } ?: false
    private var lastSampleAt: Long? = null

    internal fun isContinuousFrame(at: Long): Boolean =
        phase == HeartRateLoopPhase.QUALITY_PAUSED || (lastSampleAt?.let { at-it in 1..3000 } ?: true)
    private var lastBaselineGoodAt: Long? = null
    private var baselineValidMs = 0L
    private val baselineValues = mutableListOf<Double>()
    private var aboveSince: Long? = null
    private var recoveredSince: Long? = null
    private var failure: String? = null
    private var stoppingSession = false
    // A reason change must never restart the overall loss-of-feedback deadline.
    private var qualityInvalidSince: Long? = null
    private var sourceInvalidSince: Long? = null
    private var rejectedThrough = -1L
    private val votes = ArrayDeque<Pair<Long, Boolean>>()

    fun start(nowMs: Long) {
        check(phase in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED, HeartRateLoopPhase.ERROR))
        phase = if (config.continuousBase) HeartRateLoopPhase.PREPARING else HeartRateLoopPhase.BASELINE
        pauseRequested=false; frozenAt=null; recoveryAt=-1L; recoveryFrame=-1L; pauseReason=""
        baseline = null; baselineProgressSeconds = 0; sustainedSeconds = 0; triggerCount = 0
        successfulTriggers = 0; endReason = ""; endedAtMs = null;stopConfirmed=false
        totalDeadlineMs = if (config.continuousBase) 0L else nowMs + config.totalSeconds * 1000L
        baselineValues.clear(); lastBaselineGoodAt = null; baselineValidMs = 0; aboveSince = null; recoveredSince = null
        votes.clear()
        qualityInvalidSince = null
        sourceInvalidSince = null
        rejectedThrough = -1L
        lastSequence = -1; lastMetricAt = -1; lastSampleAt = null
        sessionAt = nowMs; deadlineMs = if (config.continuousBase) nowMs + 15000 else 0; failure = null; stoppingSession = false
        detail = "等待约${config.metricWindowSeconds}秒有效 ECG 窗口，然后累计${config.metric.label}基线"
    }

    fun baseConfirmed(nowMs: Long) {
        if(phase in setOf(HeartRateLoopPhase.PREPARING,HeartRateLoopPhase.RETURNING))stopConfirmed=false
        when (phase) {
            HeartRateLoopPhase.PREPARING -> {
                totalDeadlineMs = nowMs + config.totalSeconds * 1000L
                phase = HeartRateLoopPhase.BASELINE
                sessionAt = nowMs; lastSampleAt = null; deadlineMs = 0
                detail = "基础刺激 A 已确认，累计刺激期间的合格基线"
            }
            HeartRateLoopPhase.RETURNING -> {
                frozenAt?.let { paused ->
                    totalDeadlineMs += nowMs - paused
                    frozenAt = null
                    lastMetricAt = nowMs
                    qualityInvalidSince = null
                    sourceInvalidSince = null
                    recoveryAt = -1L
                    if (baseline == null) {
                        phase = HeartRateLoopPhase.BASELINE
                        sessionAt = nowMs
                        lastSampleAt = null
                        lastBaselineGoodAt = null
                        deadlineMs = 0L
                        detail = "基础刺激 A 已恢复，继续采集基线"
                        return
                    }
                }
                phase = HeartRateLoopPhase.COOLDOWN
                deadlineMs = nowMs + config.cooldownSeconds * 1000L
                detail = "基础刺激 A 已恢复，进入冷却"
            }
            else -> {}
        }
    }

    private fun invalid(issue: String) {
        if (!simulationD && config.windowVoting) votes.clear()
        aboveSince = null; sustainedSeconds = 0; recoveredSince = null
        if (phase == HeartRateLoopPhase.BASELINE) {
            lastBaselineGoodAt = null
        }
        detail = if (phase == HeartRateLoopPhase.BASELINE)
            "$issue，基线有效累计 $baselineProgressSeconds / ${config.baselineSeconds} 秒" else issue
    }

    fun sample(sample: TriggerEcgSample, nowMs: Long): List<HeartRateLoopAction> {
        if (totalExpired(nowMs)) return stop(nowMs, "总运行时长到达")
        if (phase in setOf(HeartRateLoopPhase.STOPPING,HeartRateLoopPhase.STOPPED,HeartRateLoopPhase.ERROR)) return emptyList()
        if (sample.sequence <= lastSequence) return emptyList()
        val skippedFrame = lastSequence >= 0 && sample.sequence != lastSequence + 1
        lastSequence = sample.sequence
        if (sample.receivedAtMs > nowMs || nowMs - sample.receivedAtMs > 1500) {
            if (resuming) return fault("恢复期间分析结果过期",nowMs)
            recoveryAt = -1L
            invalid("ECG 结果已过期，暂停判断"); return emptyList()
        }
        val previousAt = lastSampleAt
        if (previousAt != null && sample.receivedAtMs <= previousAt) return emptyList()
        // BLE batching can delay a consecutive one-second analysis frame.
        // Use the analyzer sequence for dropped frames, not arrival jitter alone.
        if (previousAt != null) {
            val elapsed = sample.receivedAtMs - previousAt
            val gap = if (sample.individualQualityAvailable) skippedFrame || elapsed > 3000L
                else elapsed > config.metricIntervalSeconds * 1000L + 500L
            if (gap) {
                if (resuming) return fault("恢复期间分析帧中断",nowMs)
                recoveryAt = -1L
                invalid("ECG 更新中断，重新累计")
            }
        }
        lastSampleAt = sample.receivedAtMs
        val hr = config.metric.value(sample)
        val metricAt = config.metric.updatedAt(sample)
        val rejected = if (simulationD) sample.qualityIssue else config.metric.controlIssue(sample)
        val sourceFault = !simulationD && sample.sourceQualityIssue != null
        if (!sourceFault) sourceInvalidSince = null
        else if (sourceInvalidSince == null) sourceInvalidSince = nowMs
        val cause = when {
            rejected != null -> rejected
            baseline == null && sample.postArtifactSamples < config.metricWindowSeconds*200 ->
                "基线重建 ${sample.postArtifactSamples/200}/${config.metricWindowSeconds}秒"
            hr == null || !hr.isFinite() || (config.metric != FeedbackMetric.HEART_RATE && metricAt <= 0) ->
                "等待有效${config.metric.label}（约${config.metricWindowSeconds}秒窗口）"
            metricAt > nowMs -> "指标时间戳超前"
            nowMs - metricAt > config.metricIntervalSeconds * 2000L + 1500 ->
                "${config.metric.label}结果已过期（${nowMs-metricAt}ms）"
            !simulationD && qualityInvalidSince != null && metricAt <= maxOf(lastMetricAt, rejectedThrough) ->
                "等待新的${config.metric.label}结果"
            else -> null
        }
        if (phase == HeartRateLoopPhase.QUALITY_PAUSED || resuming) {
            if (cause != null) {
                recoveryAt = -1L
                rejectedThrough = maxOf(rejectedThrough, sample.receivedAtMs)
                if (resuming && rejected != null)
                    return requestQualityStop("恢复期间反馈失效 · $cause", nowMs)
                if (resuming) return fault("恢复期间反馈失效 · $cause",nowMs)
                detail = cause
            } else if (metricAt > rejectedThrough && metricAt > lastMetricAt) {
                recoveryFrame = sample.receivedAtMs
                recoveryAt = metricAt
                if (!resuming) detail = "${config.metric.label}已恢复，请手动确认继续"
            } else if (!resuming) detail = "等待停机后的新${config.metric.label}结果"
            return emptyList()
        }
        if (cause != null) {
            if (rejected != null) rejectedThrough = maxOf(rejectedThrough, sample.receivedAtMs)
            invalid(cause)
            val baselineFault = config.continuousBase && !simulationD && phase == HeartRateLoopPhase.BASELINE &&
                (sourceFault || nowMs-sessionAt >= config.metricWindowSeconds*1000L)
            val outputPhase = baselineFault || (config.continuousBase && !simulationD && phase == HeartRateLoopPhase.ARMED) ||
                phase == HeartRateLoopPhase.STARTING || phase == HeartRateLoopPhase.STIMULATING ||
                phase == HeartRateLoopPhase.RETURNING || phase == HeartRateLoopPhase.COOLDOWN ||
                phase == HeartRateLoopPhase.RECOVERY
            if (!outputPhase) {
                qualityInvalidSince = null
                return emptyList()
            }
            if (qualityInvalidSince == null) qualityInvalidSince = nowMs
            return checkQualityDeadline(nowMs)
        }
        if (metricAt <= lastMetricAt || (!simulationD && metricAt <= rejectedThrough)) return emptyList()
        qualityInvalidSince = null
        requireNotNull(hr)
        lastMetricAt = metricAt
        when (phase) {
            HeartRateLoopPhase.BASELINE -> {
                // The first qualified HR result already covers its calculation window.
                // Count that same window toward baseline instead of starting a second timer.
                if(config.initialWindowBaseline && config.metric==FeedbackMetric.HEART_RATE && baselineValues.isEmpty()) {
                    baselineValidMs=minOf(config.metricWindowSeconds*1000L,(metricAt-sessionAt).coerceAtLeast(0))
                }
                lastBaselineGoodAt?.let { previous ->
                    baselineValidMs += (metricAt - previous).coerceIn(0, config.metricIntervalSeconds * 1500L)
                }
                lastBaselineGoodAt = metricAt
                if (config.initialWindowBaseline && config.metric != FeedbackMetric.HEART_RATE) {
                    baseline = hr
                    baselineProgressSeconds = config.baselineSeconds
                    phase = HeartRateLoopPhase.ARMED
                    detail = "首个合格${config.metric.label}窗口已建立基线，等待后续新结果越阈"
                    return emptyList()
                }
                baselineValues += hr
                baselineProgressSeconds = (baselineValidMs / 1000).toInt()
                if (baselineProgressSeconds >= config.baselineSeconds) {
                    val sorted = baselineValues.sorted()
                    baseline = sorted[sorted.size / 2]
                    phase = HeartRateLoopPhase.ARMED
                    detail = "基线已确认，等待持续越阈"
                } else detail = "静息基线有效累计 $baselineProgressSeconds / ${config.baselineSeconds} 秒"
            }
            HeartRateLoopPhase.ARMED -> {
                if (config.windowVoting) {
                    val at = sample.receivedAtMs
                    while (votes.isNotEmpty() && at - votes.first().first >= (config.sustainSeconds + 2) * config.metricIntervalSeconds * 1000L) votes.removeFirst()
                    if (votes.isNotEmpty() && at - votes.last().first < config.metricIntervalSeconds * 800L) return emptyList()
                    val high = isBeyond(hr, config.riseBpm)
                    votes.addLast(at to high)
                    sustainedSeconds = votes.count { it.second }
                    detail = "最近 ${(config.sustainSeconds + 2) * config.metricIntervalSeconds} 秒：合格 ${votes.size} 次，越阈 $sustainedSeconds / ${config.sustainSeconds} 次"
                    if (high && (simulationD || votes.size >= config.sustainSeconds + 1) && sustainedSeconds >= config.sustainSeconds) {
                        votes.clear()
                        phase = HeartRateLoopPhase.STARTING; deadlineMs = nowMs + 15000; triggerCount++
                        detail = "窗口投票满足，第 $triggerCount 次触发，等待设备确认"
                        return listOf(HeartRateLoopAction.START)
                    }
                    return emptyList()
                }
                if (isBeyond(hr, config.riseBpm)) {
                    if (aboveSince == null) aboveSince = sample.receivedAtMs
                    sustainedSeconds = ((sample.receivedAtMs - aboveSince!!) / 1000).toInt()
                    detail = "${config.metric.label}越阈 $sustainedSeconds / ${config.sustainSeconds} 秒"
                    if (sustainedSeconds >= config.sustainSeconds) {
                        phase = HeartRateLoopPhase.STARTING
                        deadlineMs = nowMs + 15000
                        triggerCount++
                        detail = "第 $triggerCount 次触发，等待 SJ01 确认"
                        return listOf(HeartRateLoopAction.START)
                    }
                } else {
                    aboveSince = null; sustainedSeconds = 0
                    detail = "等待${config.metric.label}达到 ${triggerThreshold} ${config.metric.unit}"
                }
            }
            HeartRateLoopPhase.RECOVERY -> {
                if (!isBeyond(hr, config.recoveryBpm) || hr == thresholdFor(config.recoveryBpm)) {
                    if (recoveredSince == null) recoveredSince = sample.receivedAtMs
                    if (sample.receivedAtMs - recoveredSince!! >= config.recoverySeconds * 1000L) {
                        phase = HeartRateLoopPhase.ARMED
                        votes.clear()
                        aboveSince = null; sustainedSeconds = 0
                        detail = "${config.metric.label}已恢复，允许下一次触发"
                    }
                } else {
                    recoveredSince = null
                    detail = "等待${config.metric.label}恢复至基线附近"
                }
            }
            else -> {}
        }
        return emptyList()
    }

    fun feedbackCountdown(nowMs: Long): Long? {
        val since = qualityInvalidSince ?: return null
        return ((since + config.qualityGraceSeconds*1000L - nowMs).coerceAtLeast(0L)+999)/1000
    }

    private fun checkQualityDeadline(nowMs: Long): List<HeartRateLoopAction> {
        val since = qualityInvalidSince ?: return emptyList()
        val limit = config.qualityGraceSeconds * 1000L
        if (nowMs - since < limit) return emptyList()
        val reason = if (sourceInvalidSince?.let { nowMs-it >= limit } == true)
            "ECG 持续质控失败" else "${config.metric.label}连续无可用反馈"
        val message = "$reason ${config.qualityGraceSeconds} 秒 · $detail"
        if (!config.continuousBase || simulationD) return fault(message,nowMs)
        return requestQualityStop(message, nowMs)
    }

    private fun requestQualityStop(message: String, nowMs: Long): List<HeartRateLoopAction> {
        pauseReason = message
        pauseRequested = true
        phase = HeartRateLoopPhase.STOPPING
        deadlineMs = nowMs + 15000
        detail = "$message，等待停机确认"
        return listOf(HeartRateLoopAction.STOP)
    }

    fun tick(nowMs: Long): List<HeartRateLoopAction> {
        if (phase in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED, HeartRateLoopPhase.ERROR)) return emptyList()
        if (phase == HeartRateLoopPhase.STOPPING) {
            if (nowMs >= deadlineMs) { phase = HeartRateLoopPhase.ERROR; detail = "未确认停止，设备状态未知，请检查设备" }
            return emptyList()
        }
        if (phase == HeartRateLoopPhase.QUALITY_PAUSED) {
            if (lastSampleAt?.let { nowMs-it > 1500 } != false) {
                recoveryAt = -1L
                rejectedThrough = maxOf(rejectedThrough, lastSampleAt ?: -1L)
                detail = "等待腕表新分析帧"
            } else if (recoveryAt >= 0 && !recoveryFresh(nowMs)) detail = "等待新的${config.metric.label}结果"
            return emptyList()
        }
        if (resuming && !recoveryFresh(nowMs)) return fault("恢复期间分析结果过期",nowMs)
        if (totalExpired(nowMs)) return stop(nowMs, "总运行时长到达")
        if (phase == HeartRateLoopPhase.MANUAL) return emptyList()
        if (!simulationD && config.continuousBase && qualityInvalidSince != null &&
            lastSampleAt?.let { nowMs-it <= 3000L } == true) {
            val actions = checkQualityDeadline(nowMs)
            if (actions.isNotEmpty()) return actions
        }
        if (phase in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING)) {
            return if (nowMs >= deadlineMs) fault("基础刺激 A 确认超时", nowMs) else emptyList()
        }
        val freshAt = lastSampleAt
        if ((freshAt == null && nowMs - sessionAt > 12000) ||
            (freshAt != null && nowMs - freshAt > 3000)) {
            val label = if (freshAt == null) "ECG 首帧超时（12秒）" else "ECG 分析帧中断超过3秒"
            val detail = timeoutDetail(nowMs)
            return fault(if (detail.isBlank()) label else "$label，$detail", nowMs)
        }
        if (phase == HeartRateLoopPhase.STARTING && nowMs >= deadlineMs) return fault("刺激启动确认超时", nowMs)
        if (phase == HeartRateLoopPhase.STIMULATING && nowMs >= deadlineMs) {
            if (config.continuousBase) {
                phase = HeartRateLoopPhase.RETURNING; deadlineMs = nowMs + 15000
                detail = "触发刺激 B 时长到达，恢复基础刺激 A"
                return listOf(HeartRateLoopAction.BASE)
            }
            phase = HeartRateLoopPhase.STOPPING; deadlineMs = nowMs + 15000
            detail = "刺激时长到达，等待停止确认"
            return listOf(HeartRateLoopAction.STOP)
        }
        if (phase == HeartRateLoopPhase.COOLDOWN && nowMs >= deadlineMs) {
            phase = HeartRateLoopPhase.RECOVERY
            recoveredSince = null
            detail = "冷却结束，等待指标恢复"
        }
        return emptyList()
    }

    fun started(nowMs: Long) {
        if (phase != HeartRateLoopPhase.STARTING) return
        stopConfirmed=false
        successfulTriggers++
        phase = HeartRateLoopPhase.STIMULATING
        deadlineMs = nowMs + config.stimulationSeconds * 1000L
        detail = "设备已确认启动，计时 ${config.stimulationSeconds} 秒"
    }
    fun stopped(nowMs: Long) {
        if (phase != HeartRateLoopPhase.STOPPING) return
        stopConfirmed=true
        if (pauseRequested && !stoppingSession && failure == null) {
            pauseRequested = false
            if ((frozenAt ?: nowMs) < totalDeadlineMs && nowMs < deadlineMs) {
                if (frozenAt == null) frozenAt = nowMs
                rejectedThrough = nowMs
                recoveryAt = -1L
                qualityInvalidSince = null
                sourceInvalidSince = null
                deadlineMs = 0
                phase = HeartRateLoopPhase.QUALITY_PAUSED
                detail = "等待停机后的新${config.metric.label}结果"
                return
            }
            stoppingSession = true
            endReason = "疗程或停机确认期限已到"
        }
        if (stoppingSession || failure != null) endedAtMs = nowMs
        phase = when { failure != null -> HeartRateLoopPhase.ERROR
            stoppingSession -> HeartRateLoopPhase.STOPPED
            else -> HeartRateLoopPhase.COOLDOWN }
        deadlineMs = if (phase == HeartRateLoopPhase.COOLDOWN) nowMs + config.cooldownSeconds * 1000L else 0
        detail = failure?.let { "$it，设备已确认停止" } ?: if (stoppingSession) "$endReason，设备已确认停止" else "设备已停止，进入冷却"
    }
    private fun totalExpired(nowMs: Long) = frozenAt == null && totalDeadlineMs > 0 && nowMs >= totalDeadlineMs &&
        phase !in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED, HeartRateLoopPhase.ERROR, HeartRateLoopPhase.STOPPING)

    fun stop(nowMs: Long, reason: String = "手动结束"): List<HeartRateLoopAction> {
        if (phase in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED)) return emptyList()
        stopConfirmed=false
        stoppingSession = true
        endReason = reason
        if (phase == HeartRateLoopPhase.STOPPING) return emptyList()
        phase = HeartRateLoopPhase.STOPPING; deadlineMs = nowMs + 15000
        detail = "等待设备停止确认"
        return listOf(HeartRateLoopAction.STOP)
    }
    fun fault(reason: String, nowMs: Long): List<HeartRateLoopAction> {
        stopConfirmed=false
        endReason=reason
        if (phase == HeartRateLoopPhase.STOPPING) { failure = reason; return emptyList() }
        failure = reason; phase = HeartRateLoopPhase.STOPPING
        deadlineMs = nowMs + 15000
        detail = "$reason，正在请求停止"
        return listOf(HeartRateLoopAction.STOP)
    }
    fun stopFailed(reason: String) {
        stopConfirmed=false
        phase = HeartRateLoopPhase.ERROR
        detail = "停止未确认，设备状态未知：$reason"
    }
    fun confirmStopRetry() {
        check(phase==HeartRateLoopPhase.ERROR)
        stopConfirmed=true
        detail="$stopReason，重试后设备已确认停止"
    }
    fun manualMode(modeId: Int) {
        phase = HeartRateLoopPhase.MANUAL
        deadlineMs = 0
        detail = "硬件已切换模式 $modeId，自动策略暂停，保留人工刺激；结束请点击停止"
    }
}
