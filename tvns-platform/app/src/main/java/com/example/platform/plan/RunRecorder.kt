package com.example.platform.plan

import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

/** Each run contains an immutable plan, ordered events, metric samples and acquisition links. */
class RunRecorder(val directory: File, val plan: StimulationPlan, val runId: String,
    val subjectCode: String, val operator: String) {
    private val gson = Gson()
    init {
        check(directory.mkdirs()) { "无法创建执行记录" }
        durable(File(directory, "plan.json"), PlanCodec.encode(plan))
        durable(File(directory, "summary.json"), gson.toJson(mapOf("schema" to 1, "runId" to runId,
            "planId" to plan.id, "revision" to plan.revision, "group" to plan.group.name,
            "study" to plan.group.studyLabel, "subjectCode" to subjectCode, "operator" to operator,
            "startedAt" to Instant.now().toString(), "result" to "IN_PROGRESS", "stopConfirmed" to null)))
        File(directory, "metrics.csv").writeText("utc_time,elapsed_ms,stage_index,role,phase,metrics_fresh,heart_rate,rmssd,lf,hf,lf_hf,ecg_recording,eeg_recordings\n")
    }
    @Synchronized fun event(value: PlanEvent, snapshot: Any? = null) {
        append(File(directory, "events.jsonl"), gson.toJson(mapOf("utcTime" to Instant.now().toString(),
            "type" to value.type, "stageIndex" to value.stageIndex, "elapsedMs" to value.elapsedMs,
            "details" to value.details, "deviceSnapshot" to snapshot)))
    }
    @Synchronized fun links(value: Any) { append(File(directory, "recording_links.jsonl"), gson.toJson(mapOf("utcTime" to Instant.now().toString(), "links" to value))) }
    @Synchronized fun metric(line: String) { append(File(directory, "metrics.csv"), line) }
    @Synchronized fun finish(state: PlanRunState) {
        val previous = com.google.gson.JsonParser().parse(File(directory, "summary.json").readText()).asJsonObject
        previous.addProperty("endedAt", Instant.now().toString()); previous.addProperty("result", state.phase.name)
        previous.addProperty("message", state.message); previous.addProperty("elapsedMs", state.totalElapsedMs)
        previous.add("stopConfirmed", gson.toJsonTree(state.stopConfirmed))
        durable(File(directory, "summary.json"), previous.toString())
    }
    companion object {
        fun durable(file: File, value: String) { FileOutputStream(file).use { it.write(value.toByteArray(Charsets.UTF_8)); it.fd.sync() } }
        private fun append(file: File, value: String) { FileOutputStream(file, true).use { it.write((value + "\n").toByteArray(Charsets.UTF_8)); it.fd.sync() } }
        fun markInterrupted(root: File) {
            root.listFiles()?.filter { it.isDirectory }?.forEach { directory ->
                val file = File(directory, "summary.json")
                runCatching {
                    val data = com.google.gson.JsonParser().parse(file.readText()).asJsonObject
                    if (data.get("result")?.asString == "IN_PROGRESS") {
                        data.addProperty("result", "INTERRUPTED")
                        data.addProperty("message", "进程中断，设备停止状态未知；未自动恢复")
                        data.addProperty("stopConfirmed", false); durable(file, data.toString())
                    }
                }
            }
        }
    }
}
