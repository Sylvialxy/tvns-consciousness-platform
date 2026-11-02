package com.example.platform.sj01

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import com.example.platform.tvns.StimMode
import com.example.platform.tvns.StimParam
import com.example.platform.plan.PlanStage
import com.example.platform.plan.StimulationPlan
import com.example.platform.plan.StudyGroup
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Sj01DeviceState(val role: StimulationRole, val address: String?, val selectedMode: Int?,
    val desiredIntensity: Int, val ready: Boolean, val message: String, val status: Sj01Status?,
    val modes: List<Sj01Mode>, val sn: String?, val mtu: Int)
data class Sj01UiState(val selectedRole: StimulationRole, val devices: List<Sj01DeviceState>,
    val busy: Boolean = false, val controlOwner: String? = null, val emergencyRevision: Long = 0, val message: String = "请分别绑定三叉、迷走、正中设备") {
    val selected get() = devices.first { it.role == selectedRole }
}

/** Application-scoped owner; foreground service preserves connections across screens. */
@SuppressLint("MissingPermission")
class Sj01Manager private constructor(context: Context) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("sj01_devices", Context.MODE_PRIVATE)
    private val clients = linkedMapOf<StimulationRole, Sj01BleClient>()
    private val addresses = StimulationRole.values().associateWith { prefs.getString("${it.name}.address", null) }.toMutableMap()
    private val modes = StimulationRole.values().associateWith { prefs.getInt("${it.name}.mode", 0).takeIf { id -> id in 1..8 } }.toMutableMap()
    private val levels = StimulationRole.values().associateWith { 0 }.toMutableMap()
    private var selected = runCatching { StimulationRole.valueOf(prefs.getString("selected", "VAGUS")!!) }.getOrDefault(StimulationRole.VAGUS)
    private var activeOperations = 0
    private var controlOwner: String? = null
    private var emergencyRevision = 0L
    private var manualAuditSequence = 0L
    private var message = "请分别绑定三叉、迷走、正中设备"
    private val operationLock = Mutex()
    private var faultHandling = false
    private val mutableState = MutableStateFlow(snapshot())
    val state = mutableState.asStateFlow()
    private val coordinator = StimulationCoordinator(
        { addresses.filterValues { it != null }.keys.associateWith { role ->
            clients[role] ?: object : StimulationEndpoint {
                override val ready = false
                override suspend fun status(): Sj01Status = error("设备状态未知")
                override suspend fun stop() = error("设备状态未知")
                override suspend fun start(id: Int) = error("设备状态未知")
                override suspend fun selectMode(id: Int) = error("设备状态未知")
                override suspend fun setIntensity(level: Int) = error("设备状态未知")
                override suspend fun pause(paused: Boolean) = error("设备状态未知")
            }
        } }, { modes[it] }, { levels.getValue(it) }, {
            selected = it; prefs.edit().putString("selected", it.name).apply(); publish()
        })
    init {
        scope.launch { while (isActive) { delay(1000); if (addresses.values.any { it != null }) publish() } }
    }

    private fun snapshot() = Sj01UiState(selected, StimulationRole.values().map { role ->
        val client = clients[role]
        Sj01DeviceState(role, addresses[role], modes[role], levels.getValue(role), client?.fresh == true,
            client?.message ?: if (addresses[role] == null) "未绑定" else "未连接，设备状态未知",
            client?.latestStatus?.takeIf { client.fresh }, client?.modes ?: emptyList(), client?.sn, client?.mtu ?: 23)
    }, activeOperations > 0, controlOwner, emergencyRevision, message)
    private fun publish() { mutableState.value = snapshot() }
    private fun changed() {
        publish()
        if (!faultHandling && clients.values.count { it.fresh && it.latestStatus?.state != TherapyState.IDLE } > 1) {
            faultHandling = true
            val stop = stopAll()
            scope.launch { stop.await(); message = "检测到多个设备有活动会话，已发送停止；请核对各设备状态"; faultHandling = false; publish() }
        }
    }
    private fun operation(label: String, allowAfterStop: Boolean = false, urgent: Boolean = false, owner: String? = null, readOnly: Boolean = false, block: suspend () -> Unit): Deferred<Boolean> {
        val epoch = coordinator.generation
        val action: suspend () -> Boolean = action@{
            if (!allowAfterStop && epoch != coordinator.generation) return@action false
            activeOperations++; message = "$label…"; publish()
            try {
                check(urgent || readOnly || controlOwner == null || controlOwner == owner) { "方案执行期间请先结束方案再手动操作" }
                block(); message = "$label：设备已确认"; audit(label, true, owner); true }
            catch (error: Exception) { message = "${label}失败：${error.message ?: "通信超时"}"; audit(label, false, owner); false }
            finally { activeOperations--; publish() }
        }
        return scope.async {
            if (urgent) action() else operationLock.withLock { action() }
        }
    }
    private fun audit(label: String, success: Boolean, owner: String?) {
        if (owner != null || controlOwner != null) return
        val event = mapOf("utcTime" to java.time.Instant.now().toString(), "sequence" to ++manualAuditSequence,
            "operation" to label, "success" to success, "deviceSnapshot" to snapshot())
        scope.launch(Dispatchers.IO) {
            runCatching { com.example.platform.plan.ControlAudit.append(java.io.File(app.filesDir, "stimulation"), event) }
                .onFailure { withContext(Dispatchers.Main) { message = "手动调试记录写入失败，请核对存储"; publish() } }
        }
    }
    fun connect(role: StimulationRole, device: BluetoothDevice): Deferred<Boolean> = operation("连接${role.label}设备") {
        val connectingEpoch = coordinator.generation
        require(addresses.none { it.key != role && it.value == device.address }) { "同一设备不能绑定到两种调控" }
        val oldAddress = addresses[role]
        if (oldAddress == device.address && clients[role]?.ready == true) {
            clients.getValue(role).status()
            return@operation
        }
        if (oldAddress != null && oldAddress != device.address) {
            val old = clients[role] ?: error("原设备状态未知，须先重连并确认停止后更换绑定")
            check(old.status().state == TherapyState.IDLE) { "原设备有活动会话，请先停止" }
        }
        Sj01ConnectionService.ensureStarted(app)
        clients.remove(role)?.close()
        if (oldAddress != device.address) {
            modes[role] = null; levels[role] = 0
            prefs.edit().remove("${role.name}.mode").apply()
        }
        addresses[role] = device.address
        prefs.edit().putString("${role.name}.address", device.address).apply()
        val client = Sj01BleClient(app, scope, ::changed)
        clients[role] = client; publish()
        client.connect(device)
        if (connectingEpoch != coordinator.generation) {
            client.stop()
            check(client.status().state == TherapyState.IDLE) { "连接期间的停止请求尚未确认" }
        }
        if (client.mtu >= 184) client.readModes()
        if (modes[role] != null && client.modes.none { it.id == modes[role] } && client.mtu >= 184) {
            modes[role] = null; prefs.edit().remove("${role.name}.mode").apply()
        }
    }
    fun disconnect(role: StimulationRole) = operation("断开${role.label}设备") {
        val client = client(role)
        check(client.status().state == TherapyState.IDLE) { "请先停止疗程，再断开连接" }
        client.close("已断开；再次控制前须重连确认状态")
    }
    fun unbind(role: StimulationRole) = operation("解除${role.label}设备绑定") {
        val client = clients[role]
        // If the link is healthy, verify the device is idle before removing it.
        // If the link is lost, there is no trustworthy status to query; allow the
        // operator to clear the stale local binding, then require a fresh bind for
        // any further operation.
        if (client?.ready == true) {
            check(client.status().state == TherapyState.IDLE) { "请先停止疗程再解除绑定" }
        }
        addresses[role] = null; modes[role] = null; levels[role] = 0
        prefs.edit().remove("${role.name}.address").remove("${role.name}.mode").apply()
        clients.remove(role)
        client?.close("已解除绑定")
    }
    fun chooseMode(role: StimulationRole, id: Int) = operation("设置${role.label}模式") {
        val client = client(role)
        check(client.status().state == TherapyState.IDLE) { "请先停止疗程再选择模式" }
        check(client.readModes().any { it.id == id && it.type in 0..1 }) { "设备模式不存在或不支持" }
        client.selectMode(id)
        check(client.status().modeId == id)
        modes[role] = id; prefs.edit().putInt("${role.name}.mode", id).apply()
    }
    fun refreshModes(role: StimulationRole) = operation("读取${role.label}模式", readOnly = true) { client(role).readModes() }
    fun refreshState(roles: Set<StimulationRole>) = operation("读取方案设备状态", readOnly = true) {
        roles.forEach { role -> client(role).status(); client(role).readModes() }
    }
    fun select(role: StimulationRole) = operation("选择${role.label}调控") { coordinator.select(role) }
    fun start(role: StimulationRole = selected, params: StimParam? = null): Deferred<Boolean> = operation("启动${role.label}调控") {
        val client = client(role)
        val id = modes[role] ?: error("请先选择设备模式")
        check(client.modes.any { it.id == id && it.type in 0..1 }) { "请重新读取并选择设备模式" }
        if (params != null) {
            require(params.currentIntensity in 0..20) { "强度必须为0～20档" }
            val values = mergedParameters(client, id, params)
            Sj01ModeValidation.validate(values, params.durationMinutes)
            coordinator.activate(role) { client.saveMode(id, values, params.durationMinutes) }
        } else coordinator.activate(role)
    }
    fun setIntensity(value: Int, role: StimulationRole = selected, owner: String? = null) = operation("调整${role.label}档位", owner = owner) {
        coordinator.adjust(role, value); levels[role] = value
    }
    fun pause(paused: Boolean, role: StimulationRole = selected, owner: String? = null) = operation(if (paused) "暂停${role.label}" else "恢复${role.label}", owner = owner) {
        coordinator.pause(role, paused)
    }
    fun stopAll(owner: String? = null): Deferred<Boolean> {
        if (controlOwner != null && controlOwner != owner) emergencyRevision++
        coordinator.invalidate()
        levels.keys.forEach { levels[it] = 0 }
        return operation("停止全部刺激", allowAfterStop = true, urgent = true) { coordinator.stopAll() }
    }
    fun updateFrequency(frequency: Int): Deferred<Boolean> = operation("修改频率") {
        val client = client(selected)
        check(client.status().state == TherapyState.IDLE) { "SJ01参数编辑需先停止；运行中的自动寻优已禁用" }
        val id = modes[selected] ?: error("请先选择设备模式")
        val current = client.readModes().first { it.id == id }
        val values = current.parameters.filterKeys { it in MODE_FIELDS }.toMutableMap()
        values["flags"] = current.flags.toDouble(); values["freq"] = frequency.toDouble()
        client.saveMode(id, values, current.durationMinutes)
    }
    private fun mergedParameters(client: Sj01BleClient, id: Int, param: StimParam): Map<String, Double> {
        val current = client.modes.first { it.id == id }
        return current.parameters.filterKeys { it in MODE_FIELDS }.toMutableMap().apply {
            put("flags", current.flags.toDouble())
            put("type", if (param.mode == StimMode.TONIC) 0.0 else 1.0)
            put("freq", param.freq.toDouble()); put("pw", param.pulseWidth.toDouble())
            put("bn", if (param.mode == StimMode.BURST) param.burstCycles.toDouble() else 0.0)
            put("bfreq", if (param.mode == StimMode.BURST) param.burstFreq.toDouble() else 0.0)
            put("on", param.blockOnTime * 1000000.0); put("off", param.blockOffTime * 1000000.0)
        }
    }
    fun claimControl(owner: String) {
        check(controlOwner == null && activeOperations == 0) { "设备正在执行其他操作" }
        controlOwner = owner; publish()
    }
    fun releaseControl(owner: String) { if (controlOwner == owner) { controlOwner = null; publish() } }
    fun preflightPlan(plan: StimulationPlan, owner: String) = operation("方案设备校验", owner = owner) {
        state.value.devices.filter { it.address != null }.forEach { device ->
            val c = client(device.role)
            check(c.status().state == TherapyState.IDLE) { "${device.role.label}尚未待机" }
        }
        plan.requiredRoles.forEach { client(it).readModes() }
        plan.stages.filter { it.stimulus != null }.forEach { stage ->
            val value = stage.stimulus!!
            val mode = client(value.role).modes.firstOrNull { it.id == value.modeId } ?: error("${value.role.label}模式不存在")
            check(plan.group == StudyGroup.CUSTOM || mode.flags and 1 == 0) { "正式刺激阶段不能使用SHAM模式" }
            Sj01ModeValidation.validate(plannedParameters(stage), stage.deviceDurationMinutes)
        }
    }
    fun startPlannedStage(stage: PlanStage, owner: String) = operation("启动方案阶段", owner = owner) {
        val value = stage.stimulus ?: error("缺少刺激配置")
        val c = client(value.role)
        val parameters = plannedParameters(stage)
        Sj01ModeValidation.validate(parameters, stage.deviceDurationMinutes)
        modes[value.role] = value.modeId
        levels[value.role] = value.level
        coordinator.activate(value.role) { c.saveMode(value.modeId, parameters, stage.deviceDurationMinutes) }
        prefs.edit().putInt("${value.role.name}.mode", value.modeId).apply()
    }
    private fun plannedParameters(stage: PlanStage): Map<String, Double> {
        val value = stage.stimulus ?: error("缺少刺激配置")
        val current = client(value.role).modes.firstOrNull { it.id == value.modeId } ?: error("请重新读取设备模式")
        return current.parameters.filterKeys { it in MODE_FIELDS }.toMutableMap().apply {
            put("flags", current.flags.toDouble()); putAll(value.parameters())
        }
    }
    private fun client(role: StimulationRole) = clients[role]?.takeIf { it.ready } ?: error("${role.label}设备未就绪")
    fun closeConnections() { coordinator.invalidate(); clients.values.forEach { it.close("服务已停止，设备状态未知") }; publish() }
    companion object {
        private val MODE_FIELDS = setOf("type", "flags", "freq", "pw", "settle", "dead", "stag", "hold", "uni", "bn", "bfreq", "on", "off")
        @Volatile private var instance: Sj01Manager? = null
        fun get(context: Context): Sj01Manager = instance ?: synchronized(this) {
            instance ?: Sj01Manager(context).also { instance = it }
        }
    }
}
