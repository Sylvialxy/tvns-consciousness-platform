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
    private var loopOwner: Any? = null
    val message = MutableStateFlow("SJ01 设备状态未知")
    val status = bluetoothClient.statusFlow
    val heartbeat = MutableStateFlow(Sj01HeartbeatStatus())
    private val maintenance = Sj01MaintenanceSchedule()
    private var maintenanceGeneration = -1L
    val connectionIssue get() = bluetoothClient.lastConnectionIssue
    var confirmed25LevelFirmware = false
    val maximumLevel get() = if (confirmed25LevelFirmware) 25 else 20

    init {
        scope.launch {
            while (isActive) {
                delay(500)
                if (bluetoothClient.isReady && mutex.tryLock()) {
                    var task: Sj01MaintenanceSchedule.Task? = null
                    try {
                        val generation = bluetoothClient.connectionGeneration
                        if (maintenanceGeneration != generation) {
                            maintenanceGeneration = generation
                            heartbeat.value = Sj01HeartbeatStatus()
                        }
                        task = maintenance.next(android.os.SystemClock.elapsedRealtime(), generation)
                        when (task) {
                            Sj01MaintenanceSchedule.Task.HEARTBEAT -> {
                                request(0x55, length = 0)
                                heartbeat.value = Sj01HeartbeatStatus(
                                    heartbeat.value.confirmations + 1, System.currentTimeMillis())
                                android.util.Log.i("SJ01", "0x55 心跳已确认，次数=${heartbeat.value.confirmations}")
                            }
                            Sj01MaintenanceSchedule.Task.STATUS -> readStatus()
                            null -> {}
                        }
                        if (task != null) maintenance.confirmed(task, android.os.SystemClock.elapsedRealtime())
                    } catch (error: Exception) {
                        val label = if (task == Sj01MaintenanceSchedule.Task.HEARTBEAT) "心跳" else "状态读取"
                        message.value = "${label}失败：${error.message}"
                        if (task == Sj01MaintenanceSchedule.Task.HEARTBEAT)
                            heartbeat.value = heartbeat.value.copy(error = error.message ?: "未收到设备确认")
                        android.util.Log.e("SJ01", message.value, error)
                    }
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
                    check(loopOwner == null) { "心率闭环正在使用设备，请先在闭环页面停止" }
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
    suspend fun readLoopSetup(): Pair<Sj01Status,List<Sj01Mode>> = mutex.withLock {
        readStatus() to modes()
    }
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
        val actual = readStatus()
        check(actual.state == TherapyState.IDLE && actual.intensity == 0) { "停止或零档尚未确认：$actual" }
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
    suspend fun stopAndConfirmManual(): Sj01Status {
        generation++
        return mutex.withLock {
            check(loopOwner == null) { "闭环仍在停止处理中，请等待停止确认" }
            check(bluetoothClient.isReady) { "设备未就绪，无法确认停止，请使用设备停止键" }
            stopLocked()
            val actual = readStatus()
            check(actual.state == TherapyState.IDLE && actual.intensity == 0) { "停止或零档未确认：$actual" }
            message.value = "设备已确认停止，实际 0 档"
            actual
        }
    }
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
    fun disconnected() {
        generation++; selectedId = null; lastParam = null; confirmed25LevelFirmware = false
        heartbeat.value = heartbeat.value.copy(error = bluetoothClient.lastConnectionIssue)
    }
    data class LoopLease(val token: Any, val modeId: Int, val modeDescription: String)

    suspend fun acquireLoop(): LoopLease = mutex.withLock {
        check(loopOwner == null && bluetoothClient.isReady) { "设备正忙或尚未就绪" }
        val state = readStatus()
        check(state.state == TherapyState.IDLE) { "请先停止已有疗程" }
        val mode = modes().firstOrNull { it.id == state.modeId } ?: error("当前设备模式不存在")
        generation++
        val token = Any()
        loopOwner = token
        val p = mode.parameters
        val description = "${mode.label} · 载波 ${p["freq"] ?: 0.0} Hz · 每相 ${p["pw"] ?: 0.0} μs" +
            if (mode.type == 1) " · 每簇 ${p["bn"] ?: 0.0} 周期 · 簇频率 ${p["bfreq"] ?: 0.0} Hz" else ""
        LoopLease(token, mode.id, description)
    }

    /** Claim is held from baseline through recovery so manual commands cannot race the loop. */
    suspend fun startLoopConfirmed(lease: LoopLease, level: Int) {
        val expected = generation
        mutex.withLock {
            check(loopOwner === lease.token && bluetoothClient.isReady) { "闭环连接已失效" }
            require(level in 0..maximumLevel) { "档位须为0～$maximumLevel" }
            try {
                val before = readStatus()
                check(before.state == TherapyState.IDLE && before.modeId == lease.modeId) { "设备模式或运行状态已改变" }
                result(0x11, Sj01Protocol.intensity(0), 2)
                check(expected == generation) { "启动已取消" }
                result(0x12, Sj01Protocol.control(true, lease.modeId), 12)
                check(expected == generation) { "启动已取消" }
                result(0x11, Sj01Protocol.intensity(level), 2)
                check(expected == generation) { "启动已取消" }
                val actual = readStatus()
                check(actual.state == TherapyState.RUNNING && actual.modeId == lease.modeId && actual.intensity == level) {
                    "设备未确认运行状态、模式或档位"
                }
            } catch (error: Exception) {
                runCatching { stopLocked() }
                throw error
            }
        }
    }
    fun cancelLoopStart(lease: LoopLease) { if (loopOwner === lease.token) generation++ }
    /** Firmware requires stopping before selecting a different saved mode. */
    suspend fun applyStrategyConfirmed(lease: LoopLease, param: StimParam) {
        val expected=generation
        mutex.withLock {
            check(loopOwner===lease.token && bluetoothClient.isReady) { "策略连接已失效" }
            require(param.currentIntensity in 0..maximumLevel)
            stopLocked()
            check(expected==generation) { "策略已取消" }
            save(param,lease.modeId)
            check(expected==generation) { "策略已取消" }
        }
        switchLoopModeConfirmed(lease,lease.modeId,param.currentIntensity)
    }
    suspend fun switchLoopModeConfirmed(lease: LoopLease, modeId: Int, level: Int,
        beforeSwitch: (Sj01Status) -> Unit = {}, trace: (String) -> Unit = {}, latestLevel: () -> Int = { level }) {
        val expected = generation
        mutex.withLock {
            check(loopOwner === lease.token && bluetoothClient.isReady) { "闭环连接已失效" }
            fun valid() { check(expected == generation && loopOwner === lease.token) { "切换已取消" } }
            var step = "等待切换"
            suspend fun <T> tracked(label: String, action: suspend () -> T): T {
                step = label
                val started = android.os.SystemClock.elapsedRealtime()
                trace("SWITCH mode=$modeId REQUEST $label")
                android.util.Log.i("SJ01", "SWITCH mode=$modeId REQUEST $label")
                val reply = action()
                val detail = "SWITCH mode=$modeId ACK $label elapsed=${android.os.SystemClock.elapsedRealtime() - started}ms result=$reply"
                trace(detail)
                android.util.Log.i("SJ01", detail)
                return reply
            }
            try {
                valid()
                // Read physical-key changes before selecting the next mode's level.
                beforeSwitch(tracked("切换前状态查询 0x10") { readStatus() })
                valid()
                val target = latestLevel()
                require(target in 0..maximumLevel)
                val stopping = tracked("停止前状态查询 0x10") { readStatus() }
                tracked("停止当前模式 0x12") { result(0x12, Sj01Protocol.control(false, stopping.modeId), 12) }
                check(tracked("停止回读 0x10") { readStatus() }.state == TherapyState.IDLE) { "停止尚未确认" }
                valid()
                tracked("选择模式 0x13") { result(0x13, byteArrayOf(modeId.toByte()), 2) }
                check(tracked("选择模式回读 0x10") { readStatus() }.modeId == modeId) { "模式选择未确认" }
                valid()
                tracked("设置零档 0x11") { result(0x11, Sj01Protocol.intensity(0), 2) }
                valid()
                tracked("启动目标模式 0x12") { result(0x12, Sj01Protocol.control(true, modeId), 12) }
                valid()
                tracked("设置目标档位 $target 0x11") { result(0x11, Sj01Protocol.intensity(target), 2) }
                valid()
                val actual = tracked("最终状态回读 0x10") { readStatus() }
                check(actual.state == TherapyState.RUNNING && actual.modeId == modeId && actual.intensity == target) {
                    "模式切换后的状态、模式或档位未确认"
                }
            } catch (error: Exception) {
                val failure = "切换模式 $modeId 失败，步骤=$step：${error.message}"
                trace("SWITCH FAILED $failure")
                android.util.Log.e("SJ01", failure, error)
                runCatching { tracked("失败后请求停止") { stopLocked() } }
                    .onFailure { trace("SWITCH CLEANUP_STOP_UNCONFIRMED ${it.message}") }
                throw IllegalStateException(failure, error)
            }
        }
    }
    suspend fun adjustLoopIntensityConfirmed(lease: LoopLease, modeId: Int, level: Int, confirmed: () -> Unit) {
        val expected = generation
        mutex.withLock {
            check(loopOwner === lease.token && bluetoothClient.isReady && expected == generation) { "调档已取消或连接失效" }
            require(level in 0..maximumLevel)
            val before = readStatus()
            check(before.state == TherapyState.RUNNING && before.modeId == modeId) { "模式正在切换，请稍后调档" }
            check(expected == generation) { "调档已取消" }
            result(0x11, Sj01Protocol.intensity(level), 2)
            val actual = readStatus()
            check(expected == generation && actual.state == TherapyState.RUNNING &&
                actual.modeId == modeId && actual.intensity == level) { "设备未确认调档，请检查设备" }
            // Update the plan before releasing the mutex to a queued A/B switch.
            confirmed()
        }
    }
    suspend fun stopLoopConfirmed(lease: LoopLease) {
        mutex.withLock {
            check(loopOwner === lease.token) { "闭环设备租约已失效" }
            stopLocked()
        }
    }
    fun releaseLoop(lease: LoopLease) { if (loopOwner === lease.token) loopOwner = null }
    fun destroy() { generation++; scope.cancel() }
}
