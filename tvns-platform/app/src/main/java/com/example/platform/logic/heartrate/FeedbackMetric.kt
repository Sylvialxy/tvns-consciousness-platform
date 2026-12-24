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

    // A frequency calculation can finish on the packet after its window closes.
    // RMSSD is synchronous. Never reuse a prior RMSSD during HR recovery.
    fun controlIssue(sample: TriggerEcgSample): String? {
        sample.sourceQualityIssue?.let { return it }
        val at = updatedAt(sample)
        if ((this == NUHF || this == LF_HF) && sample.postArtifactSamples < warmupSeconds*200)
            return "扰动后重建 $label 窗口 ${sample.postArtifactSamples/200}/${warmupSeconds}秒"
        val independent = sample.individualQualityAvailable && sample.hrEstimatorPending &&
            when (this) {
                HEART_RATE -> false
                RMSSD -> at == sample.receivedAtMs
                NUHF, LF_HF -> at > 0 && sample.receivedAtMs - at in 0L..1500L
            }
        val segmented = this == RMSSD && sample.segmentedRmssdPairs >= 20 &&
            sample.individualQualityAvailable && at == sample.receivedAtMs
        if (!independent && !segmented) sample.qualityIssue?.let { return it }
        return when (this) {
            HEART_RATE -> null
            RMSSD -> sample.rmssdStatus
            NUHF, LF_HF -> if (value(sample)==null && at>0) "$label 频域窗口未通过质控，正在复核" else null
        }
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
