package com.example.platform.cateye

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream

/** Called only by the service's single disk worker. Receipt times are not sample times. */
class CatEyeSessionRecorder(root: File, sessionId: String, address: String) : Closeable {
    val directory = File(root, "${sessionId}_${address.replace(":", "")}")
    private val streams = mutableListOf<FileOutputStream>()
    private fun writer(name: String, header: String): java.io.BufferedWriter {
        val stream = FileOutputStream(File(directory, name))
        streams.add(stream)
        return stream.bufferedWriter().apply { write(header); newLine() }
    }
    private val raw: java.io.BufferedWriter
    private val eeg: java.io.BufferedWriter
    private val events: java.io.BufferedWriter
    private var index = 0L
    var savedSamples = 0L
        private set

    init {
        check(directory.mkdirs() || directory.isDirectory) { "无法创建猫眼记录目录" }
        try {
            raw = writer("notify.csv", "received_time_ms,elapsed_realtime_ns,segment,payload_hex")
            eeg = writer("eeg.csv", "sample_index,received_time_ms,elapsed_realtime_ns,segment,protocol_time_seconds,sample_in_frame,eeg_raw")
            events = writer("events.csv", "time_ms,event,details")
        } catch (error: Exception) {
            streams.forEach { runCatching { it.close() } }
            throw error
        }
    }

    fun notification(data: ByteArray, timeMs: Long, elapsedNs: Long, segment: Int) {
        val hex = data.joinToString("") { "%02X".format(it.toInt() and 255) }
        raw.write("$timeMs,$elapsedNs,$segment,$hex\n")
    }

    fun frame(frame: CatEyeEegFrame, timeMs: Long, elapsedNs: Long, segment: Int) {
        frame.samples.forEachIndexed { offset, value ->
            eeg.write("${index++},$timeMs,$elapsedNs,$segment,${frame.protocolTimeSeconds},$offset,$value\n")
        }
    }

    fun event(type: String, details: String, timeMs: Long = System.currentTimeMillis()) {
        events.write("$timeMs,${csv(type)},${csv(details)}\n")
    }

    fun flush() {
        raw.flush()
        eeg.flush()
        events.flush()
        streams.forEach { it.fd.sync() }
        savedSamples = index
    }

    override fun close() {
        try { flush() } finally {
            listOf(raw, eeg, events).forEach { runCatching { it.close() } }
        }
    }

    private fun csv(value: String) = "\"${value.replace("\"", "\"\"")}\""
}
