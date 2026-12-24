package com.example.platform.logic.heartrate

import java.util.Locale

/** Presentation only: cached HR is never returned to the control session. */
internal object HeartRateThresholdPresentation {
    data class BaselineProgress(val completedSeconds: Int, val totalSeconds: Int, val paused: Boolean) {
        val remainingSeconds: Int get() = (totalSeconds-completedSeconds).coerceAtLeast(0)
    }
    data class Display(val heartRate: Double?, val threshold: Double?, val status: String,
        val updating: Boolean, val accent: String, val baselineProgress: BaselineProgress? = null,
        val historyAgeSeconds:Long? = null)

    fun present(engine: HeartRateLoop?, sample: TriggerEcgSample?, now: Long,
        lastGood: Pair<Long, Double>?, metric: FeedbackMetric = engine?.config?.metric ?: FeedbackMetric.HEART_RATE): Display {
        val fresh = sample?.let { metric.value(it) }?.takeIf { metric.displayIssue(sample!!) == null &&
            now - metric.updatedAt(sample) in 0..(metric.intervalSeconds * 2000L + 1500) &&
            now - sample.receivedAtMs in 0..1500 }
        val cached = lastGood?.takeIf { now >= it.first }?.second
        val historyAge=if(fresh==null && cached!=null)lastGood?.let { (now-it.first)/1000 } else null
        val rate = fresh ?: cached
        val target = engine?.triggerThreshold
        val updating = fresh == null
        val controlIssue=sample?.let(metric::controlIssue)
        val controlUpdating=updating || controlIssue!=null
        val progress = engine?.takeIf { it.phase == HeartRateLoopPhase.BASELINE }?.let {
            BaselineProgress(it.baselineProgressSeconds.coerceIn(0,it.config.baselineSeconds),it.config.baselineSeconds,controlUpdating)
        }
        if (engine == null) return Display(rate, null,
            if(updating) "等待腕表${metric.label}" else "开始闭环后建立触发阈值", updating, "#2563EB", historyAgeSeconds=historyAge)
        val remaining = engine?.let { ((it.deadlineMs-now).coerceAtLeast(0)+999)/1000 } ?: 0
        fun n(v: Double) = String.format(Locale.US,"%.1f",v)
        var accent = "#2563EB"
        val status = when (engine.phase) {
            HeartRateLoopPhase.IDLE -> if(updating) "等待腕表${metric.label}" else "开始闭环后建立触发阈值"
            HeartRateLoopPhase.PREPARING -> "写入 A 参数并启动疗程"
            HeartRateLoopPhase.BASELINE -> "${if(controlUpdating) "基线采集暂停" else "基线采集中"} · 还需 ${progress!!.remainingSeconds} 秒有效数据"
            HeartRateLoopPhase.ARMED -> when {
                !updating && controlIssue!=null -> "触发暂停 · 等待合格心搏"
                updating -> when {
                    sample==null || now-sample.receivedAtMs !in 0..1500 -> "采集更新中断 · 等待新数据"
                    metric.displayIssue(sample)?.contains("RR")==true -> "心搏识别未通过 · 查看质量原因"
                    metric.displayIssue(sample)?.contains("心搏")==true -> "等待新心搏 · 历史值不参与判断"
                    metric.displayIssue(sample)?.contains("工频")==true -> metric.displayIssue(sample)!!
                    metric.displayIssue(sample)?.contains("原始")==true -> "原始采样异常 · 查看质量原因"
                    else -> "等待有效${metric.label} · ${metric.displayIssue(sample) ?: "尚无新结果"}"
                }
                engine.config.percentageChange && (engine.baseline ?: 0.0) <= 0.0 -> "基线≤0，百分比触发禁用"
                target == null -> "正在建立触发阈值"
                !engine.isBeyond(fresh!!, engine.config.riseBpm) -> "距触发阈值 ${n(kotlin.math.abs(target-fresh))} ${metric.unit}"
                else -> {
                    accent = "#D97706"
                    "越阈 ${engine.sustainedSeconds.coerceAtMost(engine.config.sustainSeconds)}/${engine.config.sustainSeconds}" +
                        (if(engine.config.windowVoting) " 次" else " 秒") + " · 确认中"
                }
            }
            HeartRateLoopPhase.STARTING -> { accent = "#D97706"; "已满足条件 · 正在写入 B 参数" }
            HeartRateLoopPhase.STIMULATING -> { accent = "#7C3AED"; "B 参数已回读 · 剩余 $remaining 秒" }
            HeartRateLoopPhase.RETURNING -> "正在写回 A 参数"
            HeartRateLoopPhase.COOLDOWN -> "再触发锁定中 · 剩余 $remaining 秒"
            HeartRateLoopPhase.RECOVERY -> "等待${metric.label}恢复后再次触发"
            HeartRateLoopPhase.MANUAL -> "手动控制中 · 自动触发暂停"
            HeartRateLoopPhase.QUALITY_PAUSED -> engine.detail
            HeartRateLoopPhase.STOPPING -> "正在停止刺激"
            HeartRateLoopPhase.STOPPED -> "本次闭环已结束"
            HeartRateLoopPhase.ERROR -> { accent = "#BE123C"; "自动触发已结束 · 请查看设备状态" }
        }
        return Display(rate, target, status, updating, if(controlUpdating && engine?.phase == HeartRateLoopPhase.ARMED) "#64748B" else accent, progress,historyAge)
    }
}
