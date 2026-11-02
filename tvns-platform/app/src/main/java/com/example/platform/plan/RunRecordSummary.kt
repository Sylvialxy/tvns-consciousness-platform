package com.example.platform.plan

import com.google.gson.JsonParser
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Read-only record projection shared by card and table views. */
data class RunRecordSummary(
    val directory: File, val plan: StimulationPlan?, val result: String?, val stopped: Boolean?,
    val startedAt: String, val subject: String, val operator: String, val message: String,
    val ecg: Set<String>, val eeg: Set<Pair<String, String>>
) {
    val title get() = plan?.name?.takeIf { it.isNotBlank() } ?: "记录待核对"
    val resultLabel get() = when (result) {
        "COMPLETED" -> "已完成"
        "ABORTED" -> "已中止"
        "FAULTED" -> "异常中止"
        "INTERRUPTED" -> "进程中断"
        "IN_PROGRESS" -> "执行中"
        else -> "记录待核对"
    }
    val stopLabel get() = when {
        result == "IN_PROGRESS" -> "执行中待确认"
        stopped == true -> "已确认停止"
        stopped == false -> "停止未确认"
        else -> "停止待核对"
    }
    val needsReview get() = result != "IN_PROGRESS" &&
        (result !in setOf("COMPLETED", "ABORTED") || stopped != true)
    fun time(compact: Boolean = false): String = runCatching {
        Instant.parse(startedAt).atZone(ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern(if (compact) "MM-dd HH:mm" else "yyyy-MM-dd HH:mm:ss"))
    }.getOrDefault(directory.name)

    companion object {
        fun read(directory: File): RunRecordSummary {
            val summary = runCatching { JsonParser().parse(File(directory, "summary.json").readText()).asJsonObject }.getOrNull()
            fun field(key: String) = runCatching { summary?.get(key)?.takeUnless { it.isJsonNull }?.asString }.getOrNull().orEmpty()
            val ecg = linkedSetOf<String>()
            val eeg = linkedSetOf<Pair<String, String>>()
            val linksFile = File(directory, "recording_links.jsonl")
            if (linksFile.isFile) runCatching { linksFile.useLines { lines -> lines.forEach { line ->
                runCatching {
                    val links = JsonParser().parse(line).asJsonObject.getAsJsonObject("links")
                    links?.get("ecgDirectory")?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }?.let(ecg::add)
                    links?.getAsJsonArray("eeg")?.forEach { item ->
                        val device = item.asJsonObject
                        val path = device.get("directory")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
                        if (path.isNotBlank()) eeg.add(device.get("address")?.takeUnless { it.isJsonNull }?.asString.orEmpty() to path)
                    }
                }
            } } }
            return RunRecordSummary(directory,
                runCatching { PlanCodec.decode(File(directory, "plan.json").readText()) }.getOrNull(),
                field("result").takeIf { it.isNotEmpty() },
                runCatching { summary?.get("stopConfirmed")?.takeUnless { it.isJsonNull }?.asBoolean }.getOrNull(),
                field("startedAt"), field("subjectCode"), field("operator"), field("message"), ecg, eeg)
        }
    }
}
