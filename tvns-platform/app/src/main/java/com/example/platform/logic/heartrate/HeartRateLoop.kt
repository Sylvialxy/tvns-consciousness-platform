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
    val metricFeedback: Boolean = false,
    val metricWarmupSeconds: Int = 0,
    val totalSeconds: Int = 1800
) {
    init {
        require(totalSeconds in 30..86400) { "总运行时长须为30秒～24小时" }
        require(qualityGraceSeconds in 0..30)
        require(baselineSeconds in 30..600) { "基线合格时长须为30～600秒" }
        require(riseBpm.isFinite() && riseBpm in (if(metricFeedback) 0.01 else 1.0)..50.0) { "触发增量须为1～50 bpm" }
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
    val latestBeatSample: Long? = null
)

enum class HeartRateLoopPhase(val label: String) {
    IDLE("未启动"), MANUAL("硬件手动接管，自动策略暂停"), PREPARING("等待基础刺激 A 确认"), RETURNING("等待恢复基础刺激 A"), BASELINE("采集基线"), ARMED("等待心率升高"),
    STARTING("等待刺激启动确认"), STIMULATING("刺激中"),
    STOPPING("等待停止确认"), COOLDOWN("A 模式运行 · 再触发锁定"), RECOVERY("A 模式运行 · 等待心率恢复"),
    STOPPED("已停止"), ERROR("异常，请检查设备")
}

enum class HeartRateLoopAction { START, STOP, BASE }

/** Pure event-time state machine. Only fresh, distinct ECG results advance detection. */
class HeartRateLoop(val config: HeartRateLoopConfig) {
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
    private var endedAtMs: Long? = null
    fun remainingSeconds(nowMs: Long): Long = if (totalDeadlineMs == 0L) config.totalSeconds.toLong()
        else ((totalDeadlineMs - (endedAtMs ?: nowMs)).coerceAtLeast(0) + 999) / 1000
    var detail = "等待开始"
        private set
    var deadlineMs = 0L
        private set
    private var sessionAt = 0L
    private var lastSequence = -1L
    private var lastSampleAt: Long? = null
    private var lastBaselineGoodAt: Long? = null
    private var baselineValidMs = 0L
    private val baselineValues = mutableListOf<Double>()
    private var aboveSince: Long? = null
    private var recoveredSince: Long? = null
    private var failure: String? = null
    private var stoppingSession = false
    private var qualityInvalidSince: Long? = null
    private val votes = ArrayDeque<Pair<Long, Boolean>>()

    fun start(nowMs: Long) {
        check(phase in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED, HeartRateLoopPhase.ERROR))
        phase = if (config.continuousBase) HeartRateLoopPhase.PREPARING else HeartRateLoopPhase.BASELINE
        baseline = null; baselineProgressSeconds = 0; sustainedSeconds = 0; triggerCount = 0
        successfulTriggers = 0; endReason = ""; endedAtMs = null;stopConfirmed=false
        totalDeadlineMs = if (config.continuousBase) 0L else nowMs + config.totalSeconds * 1000L
        baselineValues.clear(); lastBaselineGoodAt = null; baselineValidMs = 0; aboveSince = null; recoveredSince = null
        votes.clear()
        qualityInvalidSince = null
        lastSequence = -1; lastSampleAt = null
        sessionAt = nowMs; deadlineMs = if (config.continuousBase) nowMs + 15000 else 0; failure = null; stoppingSession = false
        detail = "等待至少 5 秒连续 ECG，然后采集静息基线"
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
                phase = HeartRateLoopPhase.COOLDOWN
                deadlineMs = nowMs + config.cooldownSeconds * 1000L
                detail = "基础刺激 A 已恢复，进入冷却"
            }
            else -> {}
        }
    }

    private fun invalid(issue: String) {
        aboveSince = null; sustainedSeconds = 0; recoveredSince = null
        if (phase == HeartRateLoopPhase.BASELINE) {
            lastBaselineGoodAt = null
        }
        detail = if (phase == HeartRateLoopPhase.BASELINE)
            "$issue，基线有效累计 $baselineProgressSeconds / ${config.baselineSeconds} 秒" else issue
    }

    fun sample(sample: TriggerEcgSample, nowMs: Long): List<HeartRateLoopAction> {
        if (totalExpired(nowMs)) return stop(nowMs, "总运行时长到达")
        if (sample.sequence <= lastSequence) return emptyList()
        lastSequence = sample.sequence
        if (sample.receivedAtMs > nowMs || nowMs - sample.receivedAtMs > 1500) {
            invalid("ECG 结果已过期，暂停判断"); return emptyList()
        }
        val previousAt = lastSampleAt
        if (previousAt != null && sample.receivedAtMs <= previousAt) return emptyList()
        if (previousAt != null && sample.receivedAtMs - previousAt > (if(config.metricFeedback) 12000 else 1500)) invalid("ECG 更新中断，重新累计")
        lastSampleAt = sample.receivedAtMs
        val hr = sample.heartRate
        if (sample.qualityIssue != null || hr == null || !hr.isFinite() || (!config.metricFeedback && hr !in 30.0..200.0)) {
            invalid(sample.qualityIssue ?: "心率无效")
            if (qualityInvalidSince == null) qualityInvalidSince = nowMs
            val outputPhase = phase in setOf(HeartRateLoopPhase.STARTING, HeartRateLoopPhase.STIMULATING,
                HeartRateLoopPhase.RETURNING, HeartRateLoopPhase.COOLDOWN, HeartRateLoopPhase.RECOVERY)
            return if (outputPhase && nowMs - qualityInvalidSince!! >= config.qualityGraceSeconds * 1000L)
                fault("ECG 持续质控失败 ${config.qualityGraceSeconds} 秒", nowMs) else emptyList()
        }
        qualityInvalidSince = null
        when (phase) {
            HeartRateLoopPhase.BASELINE -> {
                lastBaselineGoodAt?.let { previous ->
                    baselineValidMs += (sample.receivedAtMs - previous).coerceIn(0, if(config.metricFeedback) 12000 else 1500)
                }
                lastBaselineGoodAt = sample.receivedAtMs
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
                    while (votes.isNotEmpty() && at - votes.first().first >= (config.sustainSeconds + 2) * 1000L) votes.removeFirst()
                    if (votes.isNotEmpty() && at - votes.last().first < 800) return emptyList()
                    val high = hr >= baseline!! + config.riseBpm
                    votes.addLast(at to high)
                    sustainedSeconds = votes.count { it.second }
                    detail = "最近 ${config.sustainSeconds + 2} 秒：合格 ${votes.size} 次，越阈 $sustainedSeconds / ${config.sustainSeconds} 次"
                    if (high && votes.size >= config.sustainSeconds + 1 && sustainedSeconds >= config.sustainSeconds) {
                        votes.clear()
                        phase = HeartRateLoopPhase.STARTING; deadlineMs = nowMs + 15000; triggerCount++
                        detail = "窗口投票满足，第 $triggerCount 次触发，等待设备确认"
                        return listOf(HeartRateLoopAction.START)
                    }
                    return emptyList()
                }
                if (hr >= baseline!! + config.riseBpm) {
                    if (aboveSince == null) aboveSince = sample.receivedAtMs
                    sustainedSeconds = ((sample.receivedAtMs - aboveSince!!) / 1000).toInt()
                    detail = "心率越阈 $sustainedSeconds / ${config.sustainSeconds} 秒"
                    if (sustainedSeconds >= config.sustainSeconds) {
                        phase = HeartRateLoopPhase.STARTING
                        deadlineMs = nowMs + 15000
                        triggerCount++
                        detail = "第 $triggerCount 次触发，等待 SJ01 确认"
                        return listOf(HeartRateLoopAction.START)
                    }
                } else {
                    aboveSince = null; sustainedSeconds = 0
                    detail = "等待心率达到 ${baseline!! + config.riseBpm} bpm"
                }
            }
            HeartRateLoopPhase.RECOVERY -> {
                if (hr <= baseline!! + config.recoveryBpm) {
                    if (recoveredSince == null) recoveredSince = sample.receivedAtMs
                    if (sample.receivedAtMs - recoveredSince!! >= config.recoverySeconds * 1000L) {
                        phase = HeartRateLoopPhase.ARMED
                        votes.clear()
                        aboveSince = null; sustainedSeconds = 0
                        detail = "心率已恢复，允许下一次触发"
                    }
                } else {
                    recoveredSince = null
                    detail = "等待心率降至 ${baseline!! + config.recoveryBpm} bpm"
                }
            }
            else -> {}
        }
        return emptyList()
    }

    fun tick(nowMs: Long): List<HeartRateLoopAction> {
        if (phase in setOf(HeartRateLoopPhase.IDLE, HeartRateLoopPhase.STOPPED, HeartRateLoopPhase.ERROR)) return emptyList()
        if (phase == HeartRateLoopPhase.STOPPING) {
            if (nowMs >= deadlineMs) { phase = HeartRateLoopPhase.ERROR; detail = "未确认停止，设备状态未知，请检查设备" }
            return emptyList()
        }
        if (totalExpired(nowMs)) return stop(nowMs, "总运行时长到达")
        if (phase == HeartRateLoopPhase.MANUAL) return emptyList()
        if (phase in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING)) {
            return if (nowMs >= deadlineMs) fault("基础刺激 A 确认超时", nowMs) else emptyList()
        }
        val freshAt = lastSampleAt
        if ((freshAt == null && nowMs - sessionAt > (if(config.metricFeedback) (config.metricWarmupSeconds + 15L) * 1000 else 12000)) ||
            (freshAt != null && nowMs - freshAt > (if(config.metricFeedback) 12000 else 3000))) return fault("ECG 断流或连续无效", nowMs)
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
            detail = "冷却结束，等待心率恢复"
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
        if (stoppingSession || failure != null) endedAtMs = nowMs
        phase = when { failure != null -> HeartRateLoopPhase.ERROR
            stoppingSession -> HeartRateLoopPhase.STOPPED
            else -> HeartRateLoopPhase.COOLDOWN }
        deadlineMs = if (phase == HeartRateLoopPhase.COOLDOWN) nowMs + config.cooldownSeconds * 1000L else 0
        detail = failure?.let { "$it，设备已确认停止" } ?: if (stoppingSession) "$endReason，设备已确认停止" else "设备已停止，进入冷却"
    }
    private fun totalExpired(nowMs: Long) = totalDeadlineMs > 0 && nowMs >= totalDeadlineMs &&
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
