package com.example.platform.sj01

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.UUID
import java.time.Instant

/** Owns exactly one GATT connection. All callbacks and state are confined to Main. */
@SuppressLint("MissingPermission")
class Sj01BleClient(private val context: Context, private val scope: CoroutineScope,
    private val changed: () -> Unit) : StimulationEndpoint {
    companion object {
        val SERVICE: UUID = UUID.fromString("00001815-0000-1000-8000-00805f9b34fb")
        val CHARACTERISTIC: UUID = UUID.fromString("f0debc9a-7856-3412-f0de-bc9a78563412")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Mutex()
    private val parser = Sj01FrameParser()
    private var gatt: BluetoothGatt? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var connected = CompletableDeferred<Unit>()
    private var services = CompletableDeferred<Unit>()
    private var mtuResult: CompletableDeferred<Int>? = null
    private var descriptorResult: CompletableDeferred<Unit>? = null
    private var writeResult: CompletableDeferred<Unit>? = null
    private var challenge = CompletableDeferred<ByteArray>()
    private var waiting: Pair<(Sj01Frame) -> Boolean, CompletableDeferred<Sj01Frame>>? = null
    private var pollJob: Job? = null
    private var handshakeDone = false
    private var echoQueued = false
    private var lastSyncAt = 0L
    override var ready = false
        private set
    var message = "未连接，设备状态未知"
        private set
    var latestStatus: Sj01Status? = null
        private set
    var statusAt = 0L
        private set
    var sn: String? = null
        private set
    var mtu = 23
        private set
    var modes: List<Sj01Mode> = emptyList()
        private set
    val fresh: Boolean get() = ready && latestStatus != null && SystemClock.elapsedRealtime() - statusAt < 5000

    suspend fun connect(device: BluetoothDevice) {
        close("正在连接，设备状态未知")
        connected = CompletableDeferred(); services = CompletableDeferred(); challenge = CompletableDeferred()
        mtu = 23; handshakeDone = false
        try {
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: error("无法创建 BLE 连接")
            withTimeout(15000) { connected.await(); services.await() }
            lock.withLock {
                val connection = gatt ?: error("连接已断开")
                val ch = connection.getService(SERVICE)?.getCharacteristic(CHARACTERISTIC)
                    ?: error("设备缺少 SJ01 业务服务")
                characteristic = ch
                check(ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0 &&
                    ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) { "设备业务特征不支持写入/通知" }
                mtuResult = CompletableDeferred()
                check(connection.requestMtu(185)) { "无法请求 MTU" }
                mtu = withTimeout(8000) { mtuResult!!.await() }
                mtuResult = null
                val descriptor = ch.getDescriptor(CCCD) ?: error("设备缺少通知描述符")
                check(connection.setCharacteristicNotification(ch, true))
                descriptorResult = CompletableDeferred()
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                check(connection.writeDescriptor(descriptor)) { "无法订阅通知" }
                withTimeout(8000) { descriptorResult!!.await() }; descriptorResult = null
                message = "握手中"; changed()
                val data = withTimeout(20000) { challenge.await() }
                require(data.size == 5) { "握手挑战长度错误" }
                writeLocked(Sj01Protocol.encode(0x0A, data))
                handshakeDone = true
                requestLocked(0x10, byteArrayOf()) { it.command == 0x10 && it.data.size == 11 }
                check(latestStatus != null) { "未获得有效设备状态" }
                ready = true; message = "已就绪"; changed()
                // SN is optional on older firmware. No request waiter and no automatic write.
                if (mtu >= 42) writeLocked(Sj01Protocol.encode(0x57, byteArrayOf(0)))
            }
            syncTime()
            pollJob = scope.launch {
                while (isActive && ready) {
                    delay(1500)
                    runCatching {
                        status()
                        if (SystemClock.elapsedRealtime() - lastSyncAt >= 300000) syncTime()
                    }.onFailure { return@launch }
                }
            }
        } catch (error: Exception) {
            close("连接失败：${error.message ?: "超时"}，设备状态未知")
            throw error
        }
    }

    private fun dispatch(connection: BluetoothGatt, block: () -> Unit) {
        handler.post { if (connection === gatt) block() }
    }
    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) = dispatch(g) {
            if (status == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                connected.complete(Unit)
                if (!g.discoverServices()) close("服务发现失败，设备状态未知")
            } else if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                close("蓝牙已断开，设备状态未知；断线不代表停止")
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = dispatch(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) services.complete(Unit)
            else services.completeExceptionally(IllegalStateException("服务发现失败 $status"))
        }
        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) = dispatch(g) {
            mtuResult?.complete(if (status == BluetoothGatt.GATT_SUCCESS) value else 23)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = dispatch(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) descriptorResult?.complete(Unit)
            else descriptorResult?.completeExceptionally(IllegalStateException("订阅失败 $status"))
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) = dispatch(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) writeResult?.complete(Unit)
            else writeResult?.completeExceptionally(IllegalStateException("GATT写失败 $status"))
        }
        @Deprecated("Android legacy callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val data = ch.value?.clone() ?: return
            if (ch.uuid == CHARACTERISTIC) dispatch(g) { receive(data) }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            if (ch.uuid == CHARACTERISTIC) dispatch(g) { receive(value.clone()) }
        }
    }

    private fun receive(bytes: ByteArray) {
        for (frame in parser.feed(bytes, SystemClock.elapsedRealtime())) {
            try {
                when (frame.command) {
                    0x05 -> {
                        if (frame.data.size != 5) continue
                        challenge.complete(frame.data)
                        if (handshakeDone && !echoQueued) {
                            echoQueued = true
                            scope.launch {
                                try { guarded { writeLocked(Sj01Protocol.encode(0x0A, frame.data)) } }
                                catch (_: Exception) { /* guarded invalidates connection */ }
                                finally { echoQueued = false }
                            }
                        }
                    }
                    0x10 -> if (frame.data.size == 11) updateStatus(frame.data)
                    0x12 -> if (frame.data.size == 12) updateStatus(frame.data.copyOfRange(1, 12))
                    0x57 -> if (frame.data.size in 2..34 && frame.data[0] == 0.toByte() && frame.data[1] == 0.toByte()) {
                        val value = frame.data.drop(2).toByteArray().toString(Charsets.US_ASCII)
                        if (value.isEmpty() || value.matches(Regex("[A-Za-z0-9._-]{1,32}"))) {
                            sn = value.ifEmpty { "未设置" }; changed()
                        }
                    }
                }
                waiting?.let { (matches, result) -> if (matches(frame)) result.complete(frame) }
            } catch (_: IllegalArgumentException) {
                // Malformed state must not satisfy a pending request.
            }
        }
    }
    private fun updateStatus(data: ByteArray) {
        latestStatus = Sj01Status.decode(data)
        statusAt = SystemClock.elapsedRealtime(); changed()
    }
    private suspend fun writeLocked(frame: ByteArray) {
        val connection = gatt ?: error("设备未连接")
        val ch = characteristic ?: error("业务特征未就绪")
        require(frame.size <= mtu - 3) { "MTU不足，不能完整发送此报文" }
        writeResult = CompletableDeferred()
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        ch.value = frame
        check(connection.writeCharacteristic(ch)) { "GATT忙或写入被拒绝" }
        withTimeout(5000) { writeResult!!.await() }
        writeResult = null
    }
    private suspend fun requestLocked(command: Int, data: ByteArray, matches: (Sj01Frame) -> Boolean): Sj01Frame {
        val result = CompletableDeferred<Sj01Frame>()
        check(waiting == null)
        waiting = matches to result
        try {
            writeLocked(Sj01Protocol.encode(command, data))
            return withTimeout(5000) { result.await() }
        } finally { waiting = null }
    }
    private suspend fun <T> guarded(block: suspend () -> T): T = lock.withLock {
        check(ready) { "设备未就绪" }
        try { block() } catch (error: Exception) {
            // No sequence IDs: a late reply must never be assigned to the next operation.
            close("通信结果未知：${error.message ?: "超时"}；请重连读取状态")
            throw error
        }
    }
    override suspend fun status(): Sj01Status = guarded {
        requestLocked(0x10, byteArrayOf()) { it.command == 0x10 && it.data.size == 11 }
        latestStatus ?: error("状态未知")
    }
    private suspend fun syncTime() = guarded {
        val sent = Instant.now()
        val started = SystemClock.elapsedRealtime()
        val frame = requestLocked(0x0F, Sj01Clock.encode(sent)) {
            (it.command == 0x09 && it.data.size == 7) || (it.command == 0x0F && it.data.size == 1)
        }
        check(frame.command == 0x09) { "设备授时被拒绝" }
        val expected = sent.plusMillis(SystemClock.elapsedRealtime() - started)
        val actual = Sj01Clock.decode(frame.data)
        check(kotlin.math.abs(java.time.Duration.between(expected, actual).toMillis()) <= 2000) { "设备授时回读不一致" }
        lastSyncAt = SystemClock.elapsedRealtime()
    }
    private suspend fun resultCommand(command: Int, data: ByteArray, length: Int, echo: Int? = null) {
        val frame = guarded {
            requestLocked(command, data) { it.command == command && it.data.size == length &&
                (echo == null || (it.data[1].toInt() and 255) == echo) }
        }
        check(frame.data[0] == 0.toByte()) { "设备拒绝操作 0x${command.toString(16)}，结果码 ${frame.data[0].toInt() and 255}" }
    }
    override suspend fun stop() = resultCommand(0x12, Sj01Protocol.control(false, latestStatus?.modeId ?: 1), 12)
    override suspend fun start(id: Int) = resultCommand(0x12, Sj01Protocol.control(true, id), 12)
    override suspend fun selectMode(id: Int) = resultCommand(0x13, byteArrayOf(id.toByte()), 2)
    override suspend fun setIntensity(level: Int) = resultCommand(0x11, Sj01Protocol.intensity(level), 2, level)
    override suspend fun pause(paused: Boolean) = resultCommand(0x16, byteArrayOf(if (paused) 1 else 0), 2)

    suspend fun readModes(): List<Sj01Mode> {
        require(mtu >= 184) { "MTU不足184，保留状态与启停功能，模式读取/编辑不可用" }
        val result = guarded {
            val summary = requestLocked(0x34, byteArrayOf()) { it.command == 0x34 }.data
            require(summary.isNotEmpty())
            val count = summary[0].toInt() and 255
            require(count in 1..8 && summary.size == 1 + count * 4) { "模式摘要长度错误" }
            val list = mutableListOf<Sj01Mode>()
            repeat(count) { index ->
                val offset = 1 + index * 4
                fun u(i: Int) = summary[offset + i].toInt() and 255
                require(u(0) in 1..8 && list.none { it.id == u(0) })
                val frame = requestLocked(0x35, byteArrayOf(u(0).toByte())) { it.command == 0x35 }
                require(frame.data.size in 2..176) { "设备模式读取失败" }
                val json = JSONObject(frame.data.toString(Charsets.UTF_8))
                val values = json.keys().asSequence().associateWith { json.getDouble(it) }
                require(values["type"]?.toInt() == u(1)) { "模式类型不一致" }
                list += Sj01Mode(u(0), u(1), u(2), u(3), values)
            }
            list
        }
        modes = result; changed(); return result
    }
    suspend fun saveMode(id: Int, values: Map<String, Double>, duration: Int) {
        require(mtu >= 184 && id in 1..8)
        Sj01ModeValidation.validate(values, duration)
        val json = JSONObject()
        json.put("id", id)
        values.forEach { (key, value) -> json.put(key, if (value == value.toLong().toDouble()) value.toLong() else value) }
        json.put("dur", duration)
        val data = json.toString().toByteArray(Charsets.UTF_8)
        require(data.size in 1..176) { "模式参数超出176字节" }
        resultCommand(0x36, data, 2)
        val actual = readModes().first { it.id == id }
        check(actual.durationMinutes == duration && values.all { (key, value) ->
            val got = if (key == "flags") actual.flags.toDouble() else actual.parameters[key] ?: 0.0
            kotlin.math.abs(got - value) < 0.00001
        }) { "保存后的参数与设备回读不一致" }
    }
    fun close(reason: String = "未连接，设备状态未知") {
        ready = false; handshakeDone = false
        pollJob?.cancel(); pollJob = null
        val error = IllegalStateException(reason)
        connected.completeExceptionally(error); services.completeExceptionally(error)
        challenge.completeExceptionally(error); descriptorResult?.completeExceptionally(error)
        mtuResult?.completeExceptionally(error); writeResult?.completeExceptionally(error)
        waiting?.second?.completeExceptionally(error)
        val previous = gatt; gatt = null
        runCatching { previous?.disconnect(); previous?.close() }
        characteristic = null; parser.reset(); latestStatus = null; statusAt = 0
        modes = emptyList(); sn = null; message = reason; changed()
    }
}
