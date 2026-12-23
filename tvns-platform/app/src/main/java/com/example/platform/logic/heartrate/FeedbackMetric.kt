package com.example.platform.logic.heartrate

enum class FeedbackMetric(val label: String, val unit: String, var intervalSeconds: Int, var warmupSeconds: Int) {
    HEART_RATE("心率", "bpm", 1, 5), RMSSD("RMSSD", "ms", 5, 60),
    NUHF("nuHF", "%", 5, 60), LF_HF("LF/HF", "", 5, 60);
    fun value(sample: TriggerEcgSample): Double? = when (this) {
        HEART_RATE -> sample.heartRate
        RMSSD -> sample.rmssd
        NUHF -> sample.nuHf
        LF_HF -> sample.lfHf
    }?.takeIf { it.isFinite() && when (this) { HEART_RATE -> it in 30.0..200.0; NUHF -> it in 0.0..100.0; else -> it >= 0.0 } }
    fun updatedAt(sample: TriggerEcgSample): Long = when (this) {
        HEART_RATE -> sample.heartRateUpdatedAtMs
        RMSSD -> sample.rmssdUpdatedAtMs
        NUHF -> sample.frequencyUpdatedAtMs
        LF_HF -> sample.lfHfUpdatedAtMs
    }

    /** Independent display assessment; control continues to use its own strict checks. */
    fun displayIssue(sample: TriggerEcgSample): String? {
        if(!sample.individualQualityAvailable)return sample.qualityIssue
        sample.sourceQualityIssue?.let { return it }
        return when(this) {
            HEART_RATE -> sample.qualityIssue
            RMSSD -> sample.rmssdStatus
            NUHF, LF_HF -> if(value(sample)==null)"等待合格频域窗口" else null
        }
    }
}
