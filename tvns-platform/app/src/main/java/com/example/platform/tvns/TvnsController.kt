package com.example.platform.tvns

import com.example.platform.bluetooth.BluetoothClient
import com.example.platform.sj01.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Complete SJ01 transactions are serialized across UI and feedback callers. */
class TvnsController(private val bluetoothClient: BluetoothClient, private val isDeviceConnected: () -> Boolean) {
    var channel: Byte = 1
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var generation = 0L
    private var selectedId: Int? = null
    private var lastParam: StimParam? = null
    val message = MutableStateFlow("SJ01 设备状态未知")
    val status = bluetoothClient.statusFlow
    var confirmed25LevelFirmware = false
    val maximumLevel get() = if (confirmed25LevelFirmware) 25 else 20

    init {
        scope.launch {
            while (isActive) {
                delay(2000)
                if (bluetoothClient.isReady && mutex.tryLock()) {
                    try { readStatus() }
                    catch (error: Exception) { message.value = "状态读取失败：${error.message}" }
                    finally { mutex.unlock() }
                }
            }
        }
    }

    private suspend fun request(cmd: Int, data: ByteArray = byteArrayOf(), length: Int = -1): ByteArray =
        suspendCancellableCoroutine { continuation ->
            bluetoothClient.request(cmd, data, length).whenComplete { value, error ->
                if (continuation.isActive) {
                    if (error != null) continuation.resumeWithException(error) else continuation.resume(value)
                }
            }
        }
    private fun operation(label: String, action: suspend () -> Unit) {
        val expected = generation
        scope.launch {
            mutex.withLock {
                if (expected != generation) return@withLock
                message.value = "$label，等待设备确认"
                try {
                    check(bluetoothClient.isReady) { "SJ01 未就绪，请完成蓝牙连接和握手" }
                    action()
                    message.value = "$label，设备回读已确认"
                } catch (error: Exception) {
                    message.value = "${label}失败：${error.message}"
                }
            }
        }
    }
    private suspend fun readStatus() = Sj01Status.decode(request(0x10, length = 11))
    private suspend fun result(cmd: Int, data: ByteArray, length: Int) {
        val reply = request(cmd, data, length)
        check(reply[0].toInt() == 0) { "命令 0x${cmd.toString(16)} 被拒绝，结果码 ${reply[0].toInt() and 255}" }
    }
    suspend fun readModes(): List<Sj01Mode> = mutex.withLock { modes() }
    private suspend fun modes(): List<Sj01Mode> {
        require(bluetoothClient.mtu >= 184) { "模式操作需要 MTU≥184，请重新连接" }
        val summary = request(0x34)
        require(summary.isNotEmpty())
        val count = summary[0].toInt() and 255
        require(count in 1..8 && summary.size == 1 + count * 4) { "模式摘要错误" }
        val modes = mutableListOf<Sj01Mode>()
        repeat(count) { index ->
            val offset = 1 + index * 4
            fun u(i: Int) = summary[offset + i].toInt() and 255
            require(u(0) in 1..8 && modes.none { it.id == u(0) })
            val data = request(0x35, byteArrayOf(u(0).toByte()))
            require(data.size in 2..176) { "模式读取失败" }
            val json = JSONObject(data.toString(Charsets.UTF_8))
            val values = json.keys().asSequence().associateWith { json.getDouble(it) }.toMutableMap()
            require(values["type"]?.toInt() == u(1))
            values["flags"] = u(2).toDouble()
            modes += Sj01Mode(u(0), u(1), u(2), u(3), values)
        }
        return modes
    }
    private suspend fun save(param: StimParam, targetId: Int? = null): Int {
        val list = modes()
        val id = targetId ?: selectedId ?: readStatus().modeId
        val original = list.firstOrNull { it.id == id } ?: error("所选模式已不存在")
        val values = original.parameters.toMutableMap()
        values["type"] = if (param.mode == StimMode.TONIC) 0.0 else 1.0
        values["freq"] = param.freq.toDouble()
        values["pw"] = param.pulseWidth.toDouble()
        values["bn"] = if (param.isBurstMode) param.burstCount.toDouble() else 0.0
        values["bfreq"] = if (param.isBurstMode) param.burstFreq.toDouble() else 0.0
        values["on"] = param.blockOnTime * 1_000_000.0
        values["off"] = param.blockOffTime * 1_000_000.0
        return saveValues(id, values, param.durationMinutes)
    }
    private suspend fun saveValues(id: Int, values: Map<String, Double>, duration: Int): Int {
        Sj01ModeValidation.validate(values, duration)
        val json = JSONObject()
        json.put("id", id)
        values.forEach { (key, value) ->
            json.put(key, if (value == value.toLong().toDouble()) value.toLong() else value)
        }
        json.put("dur", duration)
        val encoded = json.toString().toByteArray(Charsets.UTF_8)
        require(encoded.size <= 176) { "完整模式超过 176 字节" }
        result(0x36, encoded, 2)
        val actual = modes().first { it.id == id }
        check(actual.durationMinutes == duration && values.all { (key, value) ->
            kotlin.math.abs((actual.parameters[key] ?: 0.0) - value) < 0.00001
        }) { "模式保存后回读不一致" }
        selectedId = id
        return id
    }
    private suspend fun stopLocked() {
        val state = readStatus()
        result(0x12, Sj01Protocol.control(false, state.modeId), 12)
        check(readStatus().state == TherapyState.IDLE) { "停止尚未确认" }
    }
    fun start(param: StimParam, modeId: Int? = null) {
        val expected = generation
        val snapshot = param.copy()
        operation("应用参数并启动") {
            require(snapshot.currentIntensity in 0..maximumLevel) { "档位范围为 0～$maximumLevel" }
            stopLocked()
            check(expected == generation) { "操作已被停止取消" }
            val id = save(snapshot, modeId)
            result(0x13, byteArrayOf(id.toByte()), 2)
            val before = readStatus()
            check(before.state == TherapyState.IDLE && before.modeId == id)
            result(0x11, Sj01Protocol.intensity(0), 2)
            check(expected == generation) { "操作已被停止取消" }
            result(0x12, Sj01Protocol.control(true, id), 12)
            check(expected == generation) { "操作已被停止取消" }
            result(0x11, Sj01Protocol.intensity(snapshot.currentIntensity), 2)
            val after = readStatus()
            check(after.modeId == id && after.intensity == snapshot.currentIntensity &&
                (after.state == TherapyState.RUNNING || snapshot.currentIntensity == 0)) { "启动或档位未确认" }
            lastParam = snapshot
        }
    }
    fun stop() { generation++; operation("停止刺激") { stopLocked() } }
    fun startSelectedMode(level: Int) {
        val expected = generation
        operation("启动设备当前模式") {
            require(level in 0..maximumLevel) { "档位范围为 0～$maximumLevel" }
            val before = readStatus()
            check(before.state == TherapyState.IDLE) { "当前已有疗程，请先停止，暂停疗程请使用恢复" }
            result(0x11, Sj01Protocol.intensity(0), 2)
            check(expected == generation) { "操作已被停止取消" }
            result(0x12, Sj01Protocol.control(true, before.modeId), 12)
            check(expected == generation) { "操作已被停止取消" }
            result(0x11, Sj01Protocol.intensity(level), 2)
            val after = readStatus()
            check(after.modeId == before.modeId && after.intensity == level &&
                (after.state == TherapyState.RUNNING || level == 0)) { "设备尚未确认启动" }
        }
    }
    fun updateParameters(param: StimParam) = start(param)
    fun updateFrequency(value: Int) {
        val param = lastParam ?: run { message.value = "请先应用完整参数"; return }
        start(param.copy(freq = value))
    }
    fun updateIntensity(value: Int) = operation("设置档位") {
        require(value in 0..maximumLevel) { "档位范围为 0～$maximumLevel，请核对固件能力" }
        result(0x11, Sj01Protocol.intensity(value), 2)
        check(readStatus().intensity == value) { "设备接受档位与请求不同" }
        lastParam = lastParam?.copy(currentIntensity = value)
    }
    fun pause(paused: Boolean) = operation(if (paused) "暂停" else "恢复") {
        val before = readStatus()
        check(before.state == if (paused) TherapyState.RUNNING else TherapyState.PAUSED) { "当前状态不允许此操作" }
        result(0x16, byteArrayOf(if (paused) 1 else 0), 2)
        check(readStatus().state == if (paused) TherapyState.PAUSED else TherapyState.RUNNING)
    }
    fun selectMode(id: Int) = operation("选择模式") {
        check(readStatus().state == TherapyState.IDLE) { "请先停止刺激" }
        check(modes().any { it.id == id })
        result(0x13, byteArrayOf(id.toByte()), 2)
        check(readStatus().modeId == id)
        selectedId = id
    }
    fun refresh() = operation("读取状态") { readStatus() }
    fun editDeviceMode(mode: Sj01Mode, changes: Map<String, Double>, duration: Int, start: Boolean, intensity: Int) {
        val expected = generation
        operation(if (start) "保存并启动" else "保存模式") {
            require(intensity in 0..maximumLevel) { "档位范围为 0～$maximumLevel" }
            val current = readStatus()
            if (start) stopLocked() else check(current.state == TherapyState.IDLE) { "请先停止刺激" }
            val fresh = modes().firstOrNull { it.id == mode.id } ?: error("模式已不存在")
            val values = fresh.parameters + changes
            saveValues(mode.id, values, duration)
            if (start) {
                check(expected == generation) { "操作已被停止取消" }
                result(0x13, byteArrayOf(mode.id.toByte()), 2)
                check(readStatus().modeId == mode.id)
                result(0x11, Sj01Protocol.intensity(0), 2)
                check(expected == generation) { "操作已被停止取消" }
                result(0x12, Sj01Protocol.control(true, mode.id), 12)
                check(expected == generation) { "操作已被停止取消" }
                result(0x11, Sj01Protocol.intensity(intensity), 2)
                check(readStatus().intensity == intensity)
            }
        }
    }
    fun saveConfiguration(param: StimParam, modeId: Int? = null) = operation("保存模式参数") {
        check(readStatus().state == TherapyState.IDLE) { "请先停止刺激" }
        save(param.copy(), modeId)
    }
    fun disconnected() { generation++; selectedId = null; lastParam = null; confirmed25LevelFirmware = false }
    fun destroy() { generation++; scope.cancel() }
}
