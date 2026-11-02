package com.example.platform.plan

import android.content.Context
import android.os.SystemClock
import com.example.platform.cateye.CatEyeAcquisitionService
import com.example.platform.ecg.EcgDataRepository
import com.example.platform.logic.AppMode
import com.example.platform.sj01.*
import com.google.gson.Gson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

data class ExecutionSession(val plan: StimulationPlan? = null, val runId: String? = null,
    val state: PlanRunState = PlanRunState())

class PlanExecutionManager private constructor(context: Context) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val devices = Sj01Manager.get(app)
    private val store = PlanStore(app)
    val runsRoot = File(app.filesDir, "stimulation/runs")
    private val mutablePlans = MutableStateFlow(store.load())
    val plans = mutablePlans.asStateFlow()
    private val preferences = app.getSharedPreferences("stimulation_plans", Context.MODE_PRIVATE)
    private val selectedId = MutableStateFlow(preferences.getString("selected", null))
    val selected = selectedId.asStateFlow()
    val selectedPlan: StimulationPlan? get() = plans.value.firstOrNull { it.id == selected.value }
    private val mutableSession = MutableStateFlow(ExecutionSession())
    val session = mutableSession.asStateFlow()
    private val mutableMessage = MutableStateFlow(store.loadError ?: "请选择或新建方案")
    val message = mutableMessage.asStateFlow()
    private val mutableRecording = MutableStateFlow(false)
    val recording = mutableRecording.asStateFlow()
    private var engine: PlanEngine? = null
    private var activeRecorder: RunRecorder? = null
    private var job: Job? = null
    private var owner: String? = null
    private val runtimeIntensity = mutableMapOf<StimulationRole, Int>()
    private val runtimeMode = mutableMapOf<StimulationRole, Int>()
    private var initialEmergency = 0L
    private var pendingStopReason: String? = null
    private val recovery = scope.async(Dispatchers.IO) { RunRecorder.markInterrupted(runsRoot) }
    private val saveLock = kotlinx.coroutines.sync.Mutex()
    val recordingInProgress: Boolean get() = recording.value
    val active: Boolean get() = session.value.state.active

    fun preparation(plan: StimulationPlan): PlanPreparation = PlanPreparationCheck.check(plan, devices.state.value.devices,
        ecgValid = AcquisitionRegistry.ecgRecording && AcquisitionRegistry.lastEcgFrameAt > 0 &&
            SystemClock.elapsedRealtime() - AcquisitionRegistry.lastEcgFrameAt in 0..4999,
        eegValid = CatEyeAcquisitionService.devices.value.orEmpty().any { it.recording && it.ready && it.samples > 0 && it.silenceSeconds <= 5 })

    init {
        scope.launch { devices.state.collect { value ->
            if (active && value.emergencyRevision != initialEmergency) {
                pendingStopReason = "外部紧急停止，方案中止"; engine?.requestStop(pendingStopReason!!)
            }
        } }
    }
    fun select(id: String) {
        check(!active) { "执行期间不能更换方案" }
        check(plans.value.any { it.id == id })
        selectedId.value = id; preferences.edit().putString("selected", id).apply()
    }
    fun save(plan: StimulationPlan): Deferred<Boolean> = scope.async {
        saveLock.lock()
        try {
            check(!active) { "执行期间请先结束方案，再保存修改" }
            val old = plans.value.firstOrNull { it.id == plan.id }
            val saved = plan.copy(revision = (old?.revision ?: 0) + 1, updatedAtMs = System.currentTimeMillis(), stages = plan.stages.toList())
            val next = plans.value.filterNot { it.id == plan.id } + saved
            store.saveAll(next); mutablePlans.value = next; select(saved.id)
            mutableMessage.value = "已保存方案 V${saved.revision}；" + if (PlanRules.errors(saved).isEmpty()) "可进行执行前校验" else "草稿，尚有未完成配置"
            true
        } catch (error: Exception) { mutableMessage.value = error.message ?: "方案保存失败"; false }
        finally { saveLock.unlock() }
    }
    fun start(subjectCode: String, operator: String) {
        if (job?.isActive == true || active) { mutableMessage.value = "已有方案执行或记录正在收尾"; return }
        val plan = selectedPlan ?: run { mutableMessage.value = "请先保存并选择方案"; return }
        val errors = preparation(plan).issues
        if (errors.isNotEmpty()) { mutableMessage.value = errors.joinToString("\n"); return }
        val snapshot = plan.copy(stages = plan.stages.map { it.copy(stimulus = it.stimulus?.copy()) })
        val runId = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS").withZone(ZoneId.of("Asia/Shanghai"))
            .format(Instant.now()) + "_" + UUID.randomUUID().toString().take(8)
        try {
            check(devices.state.value.devices.filter { it.address != null }.all { it.ready && it.status?.state == TherapyState.IDLE }) { "请先连接并确认已绑定刺激设备全部待机" }
            devices.claimControl(runId)
        } catch (error: Exception) { mutableMessage.value = error.message ?: "设备暂不可执行"; return }
        pendingStopReason = null
        runtimeIntensity.clear()
        runtimeMode.clear()
        mutableMessage.value = "正在准备已保存方案"
        owner = runId; initialEmergency = devices.state.value.emergencyRevision
        mutableSession.value = ExecutionSession(snapshot, runId, PlanRunState(RunPhase.CHECKING, message = "创建方案快照与执行记录"))
        mutableRecording.value = true
        job = scope.launch {
            var recorder: RunRecorder? = null
            var watcher: Job? = null
            var sampling: Job? = null
            try {
                recovery.await()
                recorder = withContext(Dispatchers.IO) { RunRecorder(File(runsRoot, runId), snapshot, runId, subjectCode.trim(), operator.trim()) }
                activeRecorder = recorder
                val record = recorder
                val transport = object : PlanTransport {
                    override suspend fun preflight(plan: StimulationPlan) {
                        checkAcquisition(plan)
                        check(devices.preflightPlan(plan, runId).await()) { devices.state.value.message }
                    }
                    override suspend fun start(stage: PlanStage): String {
                        check(devices.startPlannedStage(stage, runId).await()) { devices.state.value.message }
                        stage.stimulus?.let {
                            runtimeMode[it.role] = it.modeId
                            runtimeIntensity[it.role] = it.level
                        }
                        val d = devices.state.value.devices.first { it.role == stage.stimulus!!.role }
                        return Gson().toJson(d)
                    }
                    override suspend fun stopAll(): Boolean = devices.stopAll(runId).await()
                    override suspend fun pause(stage: PlanStage, paused: Boolean) {
                        check(devices.pause(paused, stage.stimulus!!.role, runId).await()) { devices.state.value.message }
                    }
                    override fun verify(stage: PlanStage, paused: Boolean) {
                        checkAcquisition(snapshot)
                        check(devices.state.value.emergencyRevision == initialEmergency) { "收到外部紧急停止" }
                        devices.state.value.devices.filter { it.address != null }.forEach { d ->
                            check(d.ready && d.status != null) { "${d.role.label}状态未知，方案中止" }
                            val target = stage.stimulus
                            if (stage.kind == StageKind.STIMULATION && d.role == target?.role) {
                                val zeroBaseline = target.level == 0 && d.status.intensity == 0
                                val expectedState = if (paused) TherapyState.PAUSED else TherapyState.RUNNING
                                check(d.status.state == expectedState || (!paused && zeroBaseline && d.status.state == TherapyState.IDLE)) {
                                    "目标设备运行状态改变；请确认蓝牙连接和设备是否仍在待机"
                                }
                                val expectedMode = runtimeMode[target.role] ?: target.modeId
                                val expectedLevel = runtimeIntensity[target.role] ?: target.level
                                if (d.status.modeId != expectedMode || d.status.intensity != expectedLevel) {
                                    // Hardware titration is an allowed source of truth during
                                    // an active stage. Adopt a valid physical change instead
                                    // of aborting because it differs from the launch baseline.
                                    runtimeMode[target.role] = d.status.modeId
                                    runtimeIntensity[target.role] = d.status.intensity
                                    val runState = mutableSession.value.state
                                    activeRecorder?.event(PlanEvent("DEVICE_STATE_SYNCED", runState.stageIndex,
                                        runState.totalElapsedMs, "${target.role.name};mode=${d.status.modeId};level=${d.status.intensity}"), devices.state.value)
                                }
                            } else check(d.status.state == TherapyState.IDLE) { "非目标设备出现活动疗程" }
                        }
                    }
                }
                val runner = PlanEngine(transport, SystemClock::elapsedRealtime, { delay(250) }) { event ->
                    val deviceState = devices.state.value
                    withContext(Dispatchers.IO) { record.event(event, deviceState) }
                }
                engine = runner
                watcher = launch { runner.state.collect { mutableSession.value = ExecutionSession(snapshot, runId, it) } }
                val links = acquisitionLinks()
                withContext(Dispatchers.IO) { record.links(links) }
                PlanExecutionService.ensureStarted(app)
                if (pendingStopReason != null) throw CancellationException(pendingStopReason)
                check(devices.state.value.emergencyRevision == initialEmergency) { "创建记录期间收到停止请求" }
                EcgDataRepository.instance.switchMode(AppMode.tVNS)
                sampling = launch {
                    var oldLinks = links
                    while (isActive) {
                        delay(1000)
                        val currentLinks = acquisitionLinks()
                        val status = runner.state.value
                        val stage = snapshot.stages.getOrNull(status.stageIndex)
                        val metrics = EcgDataRepository.instance.metricsFlow.value
                        val fresh = AcquisitionRegistry.ecgRecording && SystemClock.elapsedRealtime() - AcquisitionRegistry.lastEcgFrameAt < 5000 &&
                            System.currentTimeMillis() - metrics.computedAtMs in 0..5000
                        val row = listOf(Instant.now().toString(), status.totalElapsedMs.toString(), status.stageIndex.toString(),
                            stage?.stimulus?.role?.name ?: "", status.phase.name, fresh.toString(),
                            metrics.heartRate.takeIf { fresh && it > 0 }?.toString() ?: "", metrics.rmssd.takeIf { fresh && it > 0 }?.toString() ?: "",
                            metrics.lf.takeIf { fresh && it > 0 }?.toString() ?: "", metrics.hf.takeIf { fresh && it > 0 }?.toString() ?: "",
                            metrics.lfHfRatio.takeIf { fresh && it > 0 }?.toString() ?: "", AcquisitionRegistry.ecgRecording.toString(),
                            CatEyeAcquisitionService.devices.value.orEmpty().count { it.recording }.toString()).joinToString(",")
                        try {
                            withContext(Dispatchers.IO) {
                                record.metric(row)
                                if (currentLinks != oldLinks) record.links(currentLinks)
                            }
                            oldLinks = currentLinks
                        } catch (_: Exception) { stop("指标或采集关联记录写入失败") }
                    }
                }
                runner.execute(snapshot)
                mutableSession.value = ExecutionSession(snapshot, runId, runner.state.value)
            } catch (error: Exception) {
                val stopped = withContext(NonCancellable) { devices.stopAll(runId).await() }
                mutableSession.value = ExecutionSession(snapshot, runId, PlanRunState(if (stopped && pendingStopReason != null) RunPhase.ABORTED else RunPhase.FAULTED,
                    message = (error.message ?: "执行失败") + if (!stopped) "；设备停止未确认" else "", stopConfirmed = stopped))
            } finally {
                sampling?.cancelAndJoin(); watcher?.cancelAndJoin()
                val finalState = session.value.state
                val finalLinks = acquisitionLinks()
                try { withContext(NonCancellable + Dispatchers.IO) { recorder?.links(finalLinks); recorder?.finish(finalState) } }
                catch (_: Exception) { mutableSession.value = session.value.copy(state = finalState.copy(phase = RunPhase.FAULTED, message = finalState.message + "；记录收尾失败")) }
                devices.releaseControl(runId); owner = null; engine = null; runtimeIntensity.clear(); runtimeMode.clear(); activeRecorder = null
                EcgDataRepository.instance.switchMode(AppMode.IDLE)
                PlanExecutionService.finish(app)
                mutableMessage.value = session.value.state.message
            }
        }
        job?.invokeOnCompletion { mutableRecording.value = false }
    }
    fun pause(paused: Boolean) { if (active) engine?.requestPause(paused) }
    /** Adjust only the current stage target; Sj01Manager performs read-back confirmation. */
    fun adjustIntensity(level: Int): Deferred<Boolean> = scope.async {
        try {
            check(active) { "当前没有正在执行的刺激阶段" }
            val current = session.value.state
            check(current.phase == RunPhase.RUNNING || current.phase == RunPhase.PAUSED) { "请等待当前阶段进入运行状态" }
            val stage = session.value.plan?.stages?.getOrNull(current.stageIndex)
            check(stage?.kind == StageKind.STIMULATION && stage.stimulus != null) { "当前阶段没有刺激输出" }
            val role = stage.stimulus!!.role
            check(devices.state.value.devices.firstOrNull { it.role == role }?.ready == true) { "目标设备状态未知，请先确认连接" }
            check(devices.setIntensity(level, role, owner).await()) { devices.state.value.message }
            runtimeIntensity[role] = level
            activeRecorder?.event(PlanEvent("INTENSITY_ADJUSTED", current.stageIndex, current.totalElapsedMs,
                "${role.name};level=$level"), devices.state.value)
            true
        } catch (error: Exception) {
            mutableMessage.value = "调档失败：${error.message ?: "设备未确认"}"
            false
        }
    }
    fun stop(reason: String = "操作人员中止方案") {
        pendingStopReason = reason
        engine?.requestStop(reason)
        // Immediate invalidation also cancels a start whose BLE acknowledgement is still pending.
        devices.stopAll(owner)
        if (engine == null && active) initialEmergency = -1
    }
    private fun checkAcquisition(plan: StimulationPlan) {
        if (plan.requireEcg) check(AcquisitionRegistry.ecgRecording && AcquisitionRegistry.lastEcgFrameAt > 0 && SystemClock.elapsedRealtime() - AcquisitionRegistry.lastEcgFrameAt < 5000) { "方案要求有效ECG采集，请先连接腕带并等待有效帧" }
        if (plan.requireEeg) check(CatEyeAcquisitionService.devices.value.orEmpty().any { it.recording && it.ready && it.samples > 0 && it.silenceSeconds <= 5 }) { "方案要求EEG采集，猫眼尚未有效采集" }
    }
    private fun acquisitionLinks(): Map<String, Any?> = mapOf("ecgSession" to AcquisitionRegistry.ecgSession,
        "ecgDirectory" to AcquisitionRegistry.ecgDirectory, "ecgRecording" to AcquisitionRegistry.ecgRecording,
        "eeg" to CatEyeAcquisitionService.devices.value.orEmpty().map { mapOf("address" to it.address,
            "directory" to it.directory, "recording" to it.recording, "ready" to it.ready, "savedSamples" to it.savedSamples) })
    companion object {
        @Volatile private var instance: PlanExecutionManager? = null
        fun get(context: Context): PlanExecutionManager = instance ?: synchronized(this) {
            instance ?: PlanExecutionManager(context).also { instance = it }
        }
    }
}
