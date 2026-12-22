package com.example.platform.logic.heartrate

import android.content.Context
import android.os.Environment
import android.os.SystemClock
import java.io.File
import java.util.UUID

class HeartRateLoopRecorder(context: Context, config: HeartRateLoopConfig, mode: String, level: Int) {
    val file = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir,
        "tVNS/heart-rate-loop/loop_${System.currentTimeMillis()}_${UUID.randomUUID()}.csv")
    private val writer: java.io.BufferedWriter
    private var closed = false
    init {
        check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
        writer = file.bufferedWriter(Charsets.UTF_8)
        writer.write("wall_time_ms,monotonic_ms,event,phase,sequence,ecg_received_ms,hr_bpm,rmssd_60s_ms,baseline_value,trigger_value,trigger_count,quality,detail,rmssd_status,successful_triggers,total_remaining_seconds,end_reason,raw_hr_bpm,observed_rr_ms,hr_estimator_status,latest_beat_sample_200hz,feedback_metric,feedback_value,feedback_updated_ms,nuHF_percent,lf_hf,falling\n")
        write("CONFIG $config; mode=$mode; level=$level", null, HeartRateLoop(config))
    }
    @Synchronized fun write(event: String, sample: TriggerEcgSample?, engine: HeartRateLoop) {
        if (closed) return
        val row = listOf(System.currentTimeMillis(), SystemClock.elapsedRealtime(), event, engine.phase,
            sample?.sequence, sample?.receivedAtMs, sample?.heartRate, sample?.rmssd, engine.baseline,
            engine.triggerThreshold, engine.triggerCount, sample?.qualityIssue, engine.detail, sample?.rmssdStatus,
            engine.successfulTriggers, engine.remainingSeconds(SystemClock.elapsedRealtime()), engine.endReason,
            sample?.rawHeartRate, sample?.observedRrMs?.joinToString(";"), sample?.heartRateStatus, sample?.latestBeatSample, engine.config.metric, sample?.let { engine.config.metric.value(it) },
            sample?.let { engine.config.metric.updatedAt(it) }, sample?.nuHf, sample?.lfHf, engine.config.falling)
        writer.write(row.joinToString(",") { value ->
            "\"" + (value?.toString() ?: "").replace("\"", "\"\"") + "\""
        } + "\n")
        writer.flush()
    }
    @Synchronized fun close() {
        if (!closed) { closed = true; writer.close() }
    }
}
