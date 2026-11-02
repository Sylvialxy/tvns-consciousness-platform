package com.example.platform.cateye

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import com.example.platform.controller.MainActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

data class CatEyeDeviceStatus(
    val address: String, val name: String, val state: String,
    val ready: Boolean, val recording: Boolean, val packets: Long,
    val samples: Long, val savedSamples: Long, val errors: Long,
    val reconnects: Int, val silenceSeconds: Long, val directory: String,
    val finalized: Boolean
)

/** Display-only stream. Disk recording uses its own ordered queue and never reads this flow. */
data class CatEyeWaveform(val address: String, val samples: ShortArray, val receivedTimeMs: Long)

/** The service owns GATTs; Activity recreation must never close a recording. */
@SuppressLint("MissingPermission", "WakelockTimeout")
class CatEyeAcquisitionService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val entries = linkedMapOf<String, Entry>()
    // Bounded FIFO. Overflow is a visible recording failure, never silent DROP_OLDEST.
    private val disk = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(4096))
    private lateinit var wakeLock: PowerManager.WakeLock
    private var destroyed = false

    private inner class Entry(val device: BluetoothDevice) {
        val address = device.address
        val name = device.name ?: address
        lateinit var client: CatEyeBleClient
        var state = "正在连接"
        var ready = false
        var recording = false
        var connecting = false
        var packets = 0L
        var samples = 0L
        var errors = 0L
        var segmentErrors = 0L
        var generation = 0L
        var reconnects = 0
        var attempt = 0
        var segment = 0
        var lastData = 0L
        var deadline = 0L
        var retryAt = 0L
        var directory = ""
        // Read/write only on the disk worker, except volatile durable counters.
        var recorder: CatEyeSessionRecorder? = null
        @Volatile var savedSamples = 0L
        @Volatile var finalized = true
        @Volatile var storageFailed = false
    }

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "猫眼持续采集", NotificationManager.IMPORTANCE_LOW))
        startForeground(4102, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvns:cateye-acquisition")
        wakeLock.setReferenceCounted(false)
        main.post(tick)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val address = intent?.getStringExtra("address")
        when (intent?.action) {
            CONNECT -> if (address != null) {
                val existing = entries[address]
                if (existing == null) {
                    val device = getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
                    val entry = Entry(device)
                    entries[address] = entry
                    entry.client = CatEyeBleClient(this, callback(entry))
                    connect(entry)
                } else if (!existing.ready && !existing.connecting && !existing.recording) connect(existing)
            }
            START -> selected(address).filter { it.ready && !it.recording && it.finalized }.forEach(::start)
            STOP -> selected(address).forEach { stop(it, "USER_STOP") }
            DISCONNECT -> selected(address).forEach {
                stop(it, "USER_DISCONNECT")
                it.client.close()
                entries.remove(it.address)
            }
            SHUTDOWN -> {
                entries.values.forEach { stop(it, "USER_END_ALL"); it.client.close() }
                entries.clear()
            }
        }
        publish()
        updateWakeLock()
        if (entries.isEmpty()) stopSelf()
        // Process death is a data gap; do not pretend a new process continued the session.
        return START_NOT_STICKY
    }

    private fun selected(address: String?) = entries.values.filter { address == null || it.address == address }

    private fun connect(entry: Entry) {
        entry.connecting = true
        entry.ready = false
        entry.retryAt = 0
        entry.deadline = SystemClock.elapsedRealtime() + 30_000
        entry.state = "正在连接 ${entry.name}"
        try { entry.client.connect(entry.device) } catch (error: Exception) { failed(entry, error.message ?: "连接异常") }
    }

    private fun start(entry: Entry) {
        if (entry.storageFailed) { entry.state = "存储异常，请断开后重新连接"; return }
        entry.generation++
        val generation = entry.generation
        entry.recording = true
        entry.packets = 0
        entry.samples = 0
        entry.savedSamples = 0
        entry.finalized = false
        entry.directory = ""
        entry.errors = 0
        entry.segmentErrors = 0
        entry.reconnects = 0
        entry.attempt = 0
        entry.segment = 0
        entry.lastData = SystemClock.elapsedRealtime()
        entry.state = "正在创建采集文件"
        val sessionId = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        enqueue(entry) {
            val root = File(getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: filesDir, "tVNS/cateye")
            entry.recorder = CatEyeSessionRecorder(root, sessionId, entry.address)
            val path = entry.recorder!!.directory.absolutePath
            entry.recorder!!.event("START_REQUEST", "device=${entry.name};address=${entry.address};sample_rate_approx=256;unit=raw")
            entry.recorder!!.flush()
            main.post {
                if (entry.generation != generation || destroyed) return@post
                entry.directory = path
                if (entry.recording) {
                    if (!entry.client.startCollection()) failed(entry, "启动命令提交失败")
                    updateWakeLock()
                }
            }
        }
    }

    private fun stop(entry: Entry, reason: String) {
        val wasRecording = entry.recording
        val receivedSamples = entry.samples
        val checksumErrors = entry.errors
        val reconnects = entry.reconnects
        entry.recording = false
        entry.retryAt = 0
        if (!entry.ready && entry.connecting) {
            entry.client.close()
            entry.connecting = false
        }
        if (entry.ready && wasRecording) runCatching { entry.client.stopCollection() }
        if (wasRecording) {
            enqueue(entry, true) {
                entry.recorder?.let {
                    it.event(reason, "received_samples=$receivedSamples;checksum_errors=$checksumErrors;reconnects=$reconnects")
                    try {
                        it.close()
                        entry.savedSamples = it.savedSamples
                        entry.finalized = true
                        main.post { if (!destroyed) publish() }
                    } finally { entry.recorder = null }
                }
            }
        }
        entry.state = if (entry.storageFailed) "存储失败，采集已停止" else "采集已停止，保留本次汇总"
        updateWakeLock()
    }

    private fun failed(entry: Entry, message: String) {
        if (destroyed || entries[entry.address] !== entry) return
        entry.client.close()
        entry.ready = false
        entry.connecting = false
        entry.state = message
        if (entry.recording && entry.retryAt == 0L) {
            val now = System.currentTimeMillis()
            enqueue(entry) { entry.recorder?.event("INTERRUPTION", message, now) }
            // Only reconnect the explicitly selected address. Never substitute another unit.
            entry.retryAt = SystemClock.elapsedRealtime() + (2_000L shl entry.attempt.coerceAtMost(4))
            entry.attempt++
            entry.state = "$message；等待重连"
        }
    }

    private fun callback(entry: Entry) = object : CatEyeCallback {
        override fun onCatEyeFound(device: BluetoothDevice, rssi: Int) = Unit
        override fun onCatEyeStateChanged(state: String, ready: Boolean) {
            entry.state = state
            entry.ready = ready
            if (state == "猫眼已断开" || state == "连接失败") failed(entry, state)
        }
        override fun onCatEyeReady(device: BluetoothDevice) {
            entry.connecting = false
            entry.ready = true
            entry.state = "已就绪"
            if (entry.recording) {
                entry.segment++
                entry.segmentErrors = 0
                entry.lastData = SystemClock.elapsedRealtime()
                val segment = entry.segment
                val now = System.currentTimeMillis()
                enqueue(entry) { entry.recorder?.event("RECONNECTED", "segment=$segment;gap_not_recoverable", now) }
                if (!entry.client.startCollection()) failed(entry, "恢复采集失败")
            }
        }
        override fun onCatEyeData(data: ByteArray, packetCount: Long, byteCount: Long) {
            if (!entry.recording) return
            entry.packets++
            val wall = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtimeNanos()
            val segment = entry.segment
            enqueue(entry) { entry.recorder?.notification(data, wall, elapsed, segment) }
        }
        override fun onCatEyeEegStatistics(validFrames: Long, checksumErrors: Long, sampleCount: Long, latestRaw: Short?) {
            if (checksumErrors > 0) entry.state = "采集中，当前连接校验异常 $checksumErrors"
            entry.errors += (checksumErrors - entry.segmentErrors).coerceAtLeast(0)
            entry.segmentErrors = checksumErrors
        }
        override fun onCatEyeEegFrame(frame: CatEyeEegFrame, receivedTimeMs: Long) {
            if (!entry.recording) return
            entry.lastData = SystemClock.elapsedRealtime()
            entry.attempt = 0
            entry.samples += frame.samples.size
            entry.state = "采集中 · 实时保存"
            if (waveformStream.subscriptionCount.value > 0) {
                waveformStream.tryEmit(CatEyeWaveform(entry.address, frame.samples.copyOf(), receivedTimeMs))
            }
            val elapsed = SystemClock.elapsedRealtimeNanos()
            val segment = entry.segment
            enqueue(entry) { entry.recorder?.frame(frame, receivedTimeMs, elapsed, segment) }
        }
        override fun onCatEyeError(message: String) {
            val incompatible = message.contains("未找到") || message.contains("缺少") || message.contains("不兼容")
            if (incompatible) stop(entry, "INCOMPATIBLE_DEVICE")
            failed(entry, message)
        }
    }

    private fun enqueue(entry: Entry, cleanup: Boolean = false, work: () -> Unit) {
        try {
            disk.execute {
                if (entry.storageFailed && !cleanup) {
                    closeFailedRecorder(entry)
                    return@execute
                }
                try { work() } catch (error: Exception) {
                    storageFailure(entry, error.message ?: "磁盘写入失败")
                    closeFailedRecorder(entry)
                }
            }
        } catch (_: RejectedExecutionException) {
            storageFailure(entry, "写盘队列已满，数据完整性受损")
        }
    }

    private fun closeFailedRecorder(entry: Entry) {
        entry.recorder?.let { recorder ->
            runCatching { recorder.event("STORAGE_ERROR", "recording_incomplete"); recorder.close() }
            entry.recorder = null
            entry.finalized = true
            main.post { if (!destroyed) publish() }
        }
    }

    private fun storageFailure(entry: Entry, message: String) {
        if (entry.storageFailed) return
        entry.storageFailed = true
        // An overflow still leaves queued tasks: the last accepted tasks release files.
        main.post {
            if (destroyed) return@post
            stop(entry, "STORAGE_ERROR")
            entry.client.close()
            entry.ready = false
            entry.connecting = false
            entry.state = "采集失败：$message"
            publish()
        }
    }

    private var tickCount = 0
    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            entries.values.toList().forEach { entry ->
                if (entry.connecting && now > entry.deadline) failed(entry, "连接初始化超时")
                if (entry.recording && entry.ready && now - entry.lastData > 15_000) failed(entry, "15 秒未收到有效 EEG")
                if (entry.recording && entry.retryAt != 0L && now >= entry.retryAt) {
                    entry.reconnects++
                    connect(entry)
                }
                if (entry.recording && tickCount % 5 == 0) enqueue(entry) {
                    entry.recorder?.let { it.flush(); entry.savedSamples = it.savedSamples }
                }
            }
            tickCount++
            publish()
            updateWakeLock()
            if (tickCount % 5 == 0) getSystemService(NotificationManager::class.java).notify(4102, notification())
            main.postDelayed(this, 1_000)
        }
    }

    private fun updateWakeLock() {
        if (entries.values.any { it.recording } || disk.activeCount > 0 || disk.queue.isNotEmpty()) {
            if (!wakeLock.isHeld) wakeLock.acquire()
        } else if (wakeLock.isHeld) wakeLock.release()
    }

    private fun publish() {
        status.value = entries.values.map {
            CatEyeDeviceStatus(it.address, it.name, it.state, it.ready, it.recording,
                if (it.recording) it.packets else 0, it.samples, it.savedSamples, it.errors, it.reconnects,
                if (it.recording) (SystemClock.elapsedRealtime() - it.lastData) / 1000 else 0, it.directory,
                it.finalized)
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, CatEyeAcquisitionService::class.java).setAction(SHUTDOWN), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("猫眼持续采集")
            .setContentText("${entries.values.count { it.recording }} 台采集中 / ${entries.size} 台设备；点击返回")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "结束并断开全部", stop).build()
    }

    override fun onDestroy() {
        entries.values.forEach { stop(it, "SERVICE_DESTROYED"); it.client.close() }
        destroyed = true
        main.removeCallbacksAndMessages(null)
        entries.clear()
        val finalRelease = Runnable { if (wakeLock.isHeld) wakeLock.release() }
        try { disk.execute(finalRelease) } catch (_: RejectedExecutionException) {
            // Reserved shutdown helper waits off-main until the existing disk queue drains.
            Thread {
                disk.awaitTermination(30, TimeUnit.SECONDS)
                finalRelease.run()
            }.start()
        }
        disk.shutdown() // Drain accepted writes; never wait on the UI thread.
        status.value = emptyList()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "cateye_acquisition"
        const val CONNECT = "cateye.CONNECT"
        const val START = "cateye.START"
        const val STOP = "cateye.STOP"
        const val DISCONNECT = "cateye.DISCONNECT"
        const val SHUTDOWN = "cateye.SHUTDOWN"
        private val status = MutableLiveData<List<CatEyeDeviceStatus>>(emptyList())
        val devices: LiveData<List<CatEyeDeviceStatus>> = status
        private val waveformStream = MutableSharedFlow<CatEyeWaveform>(
            extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val waveforms: SharedFlow<CatEyeWaveform> = waveformStream
        fun command(context: Context, action: String, address: String? = null) {
            val intent = Intent(context, CatEyeAcquisitionService::class.java).setAction(action)
            if (address != null) intent.putExtra("address", address)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
