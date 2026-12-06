package com.example.platform.ecg

// 统计指标数据 (给 HRVBFragment, TVNSFragment)
data class EcgMetricsState(
    val heartRate: Double = 0.0,
    val coherence: Double = 0.0,
    val rmssd: Double = 0.0,
    val lf: Double = 0.0,
    val hf: Double = 0.0,
    val lfHfRatio: Double = 0.0,
    val isSignalStable: Boolean = true , // 用于标记心率是否异常
    // 策略反馈专用值 (根据策略不同，可能是 2min RMSSD 或 5min RMSSD)
    val strategyFeedbackValue: Double = 0.0,
    // 数据是否有效 (例如在洗脱期内为 false)
    val isValidForFeedback: Boolean = true,
    val calculatedAtMs: Long = 0L
) { val nuHf: Double? get() = if (lf.isFinite() && hf.isFinite() && lf >= 0 && hf > 0 && lf + hf > 0) 100.0 * hf / (lf + hf) else null }