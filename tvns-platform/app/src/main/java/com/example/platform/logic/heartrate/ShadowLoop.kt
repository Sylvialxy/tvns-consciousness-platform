package com.example.platform.logic.heartrate

/** Logical acknowledgements only. No session, transport, endpoint or hardware actions escape. */
internal class ShadowLoop(private val config: HeartRateLoopConfig, private val start: Long) {
    private val metric = config.metric
    private val engine = HeartRateLoop.SimulationD(config,start)
    private var last = -1L
    private var gaps = 0
    var faultAtMs: Long? = null
        private set
    val faultReason get() = engine.faultReason
    var frames = 0
        private set
    var recovered = 0
        private set
    var crossings = 0
        private set
    val triggers get() = engine.triggerCount
    val baseline get() = engine.baseline
    data class Report(val event: String, val details: String, val message: String, val fresh: Boolean, val crossed: Boolean, val phase: HeartRateLoopPhase)

    fun accept(s: TriggerEcgSample, formal: TriggerEcgSample?, window: Int, spectral: Int, gap: Boolean): Report {
        val t = s.receivedAtMs
        frames++
        if (gap) gaps++
        val at = metric.updatedAt(s)
        val reason = metric.displayIssue(s) ?: if (metric.value(s)==null) "等待有效结果" else null
        val usable = reason==null && at>0 && t-at in 0..(config.metricIntervalSeconds*2000L+1500)
        val fresh = usable && at>last
        if (fresh) last=at
        val rawReason = formal?.qualityIssue ?: when {
            formal==null -> "未对齐"
            metric.value(formal)==null -> "无指标"
            t-metric.updatedAt(formal) !in 0..(config.metricIntervalSeconds*2000L+1500) -> "已过期"
            else -> null
        }
        if (fresh && formal!=null && rawReason!=null) recovered++
        // No fabricated votes from a cached result or a display-only short-window estimate.
        val event = engine.advance(s.copy(sequence=frames.toLong(),qualityIssue=reason))
        if (event == "SHADOW_FAULT") faultAtMs = t - start
        val crossed = fresh && engine.crossed(metric.value(s)!!)
        if (crossed) crossings++
        val duration = if (metric==FeedbackMetric.NUHF || metric==FeedbackMetric.LF_HF) spectral else window
        val progress = "${minOf(duration,config.metricWindowSeconds)}/${config.metricWindowSeconds}s"
        val state = when {
            !usable -> reason ?: "等待更新"
            fresh -> "新结果"
            else -> "等待下次更新"
        }
        val fields = "${metric.name}=${metric.value(s)};${metric.name}_at=$at;formal_${metric.name}=${formal?.let(metric::value)}"
        val details = "simulation_only=true;scheme=D;elapsed_ms=${t-start};frame_ms=$t;metric=$metric;phase=${engine.phase};fault_ms=$faultAtMs;fault_reason=$faultReason;baseline=$baseline;threshold=${engine.triggerThreshold};fresh=$fresh;crossed=$crossed;votes=${engine.sustainedSeconds};trigger_count=$triggers;formal_issue=$rawReason;reason=$state;window=$progress;gap=$gap;gaps=$gaps;recovered=$recovered;$fields"
        val arrow = if (config.falling) "↓" else "↑"
        val status = faultReason?.let { "模拟已停止 · $it" } ?: engine.phase.label
        return Report(event,details,"$arrow${metric.label}  $progress · $state · $status · 模拟触发 $triggers 次",fresh,crossed,engine.phase)
    }
}

internal class ParallelShadow(selected: HeartRateLoopConfig, start: Long) {
    // Absolute deltas cannot be transferred between bpm, milliseconds and ratios.
    val profiles = FeedbackMetric.values().associateWith { m ->
        if (m == selected.metric) selected else selected.copy(
            metric=m, metricWindowSeconds=m.warmupSeconds, metricIntervalSeconds=m.intervalSeconds,
            falling=m==FeedbackMetric.RMSSD || m==FeedbackMetric.NUHF,
            percentageChange=true, riseBpm=if(selected.percentageChange) selected.riseBpm else 10.0,
            recoveryBpm=if(selected.percentageChange) selected.recoveryBpm else 5.0)
    }
    val loops = profiles.mapValues { ShadowLoop(it.value,start) }
    data class Batch(val reports: Map<FeedbackMetric,ShadowLoop.Report>) {
        val message = reports.values.joinToString("\n",prefix="D 并行模拟 · 不控制设备\n") { it.message }
    }
    fun accept(frame: TriggerEcgSample, formal: TriggerEcgSample?, window: Int, spectral: Int, gap: Boolean) =
        Batch(loops.mapValues { it.value.accept(frame,formal,window,spectral,gap) })
}
