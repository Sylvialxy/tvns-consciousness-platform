package com.example.platform.wristband

import android.content.Context
import android.os.Environment
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WristbandSessionFiles(
    val sessionId: String,
    val ecgFile: File,
    val eventsFile: File
)

class WristbandSessionRecorder(private val context: Context) {
    private var files: WristbandSessionFiles? = null
    private var ecgWriter: BufferedWriter? = null
    private var eventWriter: BufferedWriter? = null
    private var startTimeMs = 0L
    private var sampleIndex = 0L

    @Synchronized
    fun start(): WristbandSessionFiles {
        stopInternal()
        val now = System.currentTimeMillis()
        val sessionId = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now))
        val root = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir,
            "tVNS/sessions/$sessionId"
        )
        check(root.mkdirs() || root.isDirectory) { "无法创建采集目录：${root.absolutePath}" }
        val sessionFiles = WristbandSessionFiles(
            sessionId,
            File(root, "session_${sessionId}_ecg.csv"),
            File(root, "session_${sessionId}_events.csv")
        )
        ecgWriter = BufferedWriter(FileWriter(sessionFiles.ecgFile)).apply {
            write("session_id,sample_index,estimated_time_ms,phone_received_time_ms,packet_sequence,sample_in_packet,ecg_raw,ecg_mv\n")
        }
        eventWriter = BufferedWriter(FileWriter(sessionFiles.eventsFile)).apply {
            write("session_id,event_time_ms,event_type,device,result,details\n")
        }
        files = sessionFiles
        startTimeMs = now
        sampleIndex = 0
        return sessionFiles
    }

    @Synchronized
    fun appendFrame(frame: WristbandEcgFrame, receivedTimeMs: Long = System.currentTimeMillis()) {
        val session = files ?: return
        val writer = ecgWriter ?: return
        for (indexInPacket in frame.rawSamples.indices) {
            val raw = frame.rawSamples[indexInPacket]
            val mv = frame.millivoltSamples[indexInPacket]
            val estimatedTimeMs = startTimeMs + sampleIndex * 1000L / SAMPLING_RATE_HZ
            writer.write(
                "${session.sessionId},$sampleIndex,$estimatedTimeMs,$receivedTimeMs,${frame.sequence}," +
                    "$indexInPacket,$raw,${String.format(Locale.US, "%.9f", mv)}\n"
            )
            sampleIndex++
        }
        if (sampleIndex % SAMPLING_RATE_HZ == 0L) writer.flush()
    }

    @Synchronized
    fun writeEvent(eventType: String, device: String, result: String, details: String) {
        val session = files ?: return
        eventWriter?.apply {
            write(
                "${session.sessionId},${System.currentTimeMillis()},${csv(eventType)},${csv(device)}," +
                    "${csv(result)},${csv(details)}\n"
            )
            flush()
        }
    }

    @Synchronized
    fun stop(result: String = "COMMAND_SUBMITTED"): WristbandSessionFiles? {
        val completed = files ?: return null
        writeEvent("COLLECTION_STOP", "WRISTBAND", result, "samples=$sampleIndex")
        stopInternal()
        return completed
    }

    @Synchronized
    fun close() = stopInternal()

    private fun stopInternal() {
        ecgWriter?.flush()
        eventWriter?.flush()
        ecgWriter?.close()
        eventWriter?.close()
        ecgWriter = null
        eventWriter = null
        files = null
    }

    private fun csv(value: String): String = "\"${value.replace("\"", "\"\"")}\""

    companion object {
        private const val SAMPLING_RATE_HZ = 250L
    }
}
