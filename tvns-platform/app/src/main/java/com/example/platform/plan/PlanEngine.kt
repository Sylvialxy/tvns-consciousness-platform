package com.example.platform.plan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

enum class RunPhase(val label: String) {
    IDLE("未开始"), CHECKING("执行前检查"), PREPARING("阶段准备"), RUNNING("执行中"),
    PAUSING("正在暂停"), PAUSED("已暂停"), RESUMING("正在恢复"), STOPPING("正在停止"),
    COMPLETED("已完成"), ABORTED("已中止"), FAULTED("异常中止")
}
data class PlanRunState(val phase: RunPhase = RunPhase.IDLE, val stageIndex: Int = -1,
    val stageElapsedMs: Long = 0, val totalElapsedMs: Long = 0,
    val message: String = "请选择已保存的方案", val stopConfirmed: Boolean? = null) {
    val active: Boolean get() = phase in setOf(RunPhase.CHECKING, RunPhase.PREPARING, RunPhase.RUNNING,
        RunPhase.PAUSING, RunPhase.PAUSED, RunPhase.RESUMING, RunPhase.STOPPING)
}
interface PlanTransport {
    suspend fun preflight(plan: StimulationPlan)
    suspend fun start(stage: PlanStage): String
    suspend fun stopAll(): Boolean
    suspend fun pause(stage: PlanStage, paused: Boolean)
    fun verify(stage: PlanStage, paused: Boolean)
}
data class PlanEvent(val type: String, val stageIndex: Int, val elapsedMs: Long, val details: String)

/** One coroutine executes a frozen plan snapshot; HRV is never an input to control decisions. */
class PlanEngine(private val port: PlanTransport, private val now: () -> Long,
    private val tick: suspend () -> Unit, private val record: suspend (PlanEvent) -> Unit) {
    private val mutableState = MutableStateFlow(PlanRunState())
    val state = mutableState.asStateFlow()
    private var pauseRequested = false
    private var stopReason: String? = null
    private var executing = false
    fun requestPause(paused: Boolean) { pauseRequested = paused }
    fun requestStop(reason: String) { stopReason = reason }
    private fun update(phase: RunPhase, message: String) { mutableState.value = state.value.copy(phase = phase, message = message) }
    private suspend fun event(type: String, detail: String = "") {
        record(PlanEvent(type, state.value.stageIndex, state.value.totalElapsedMs, detail))
    }
    private fun ensureNotStopped() { stopReason?.let { throw RunStopped(it) } }
    suspend fun execute(plan: StimulationPlan) {
        check(!executing && state.value.phase == RunPhase.IDLE) { "执行器只能执行一个冻结的方案快照" }
        require(PlanRules.errors(plan).isEmpty()) { PlanRules.errors(plan).joinToString("；") }
        executing = true
        mutableState.value = PlanRunState(RunPhase.CHECKING, message = "核对方案、采集与所有已绑定设备")
        var completed = false
        var failure: Throwable? = null
        try {
            event("RUN_START", "${plan.id}@${plan.revision};${plan.group.name}")
            ensureNotStopped(); port.preflight(plan); ensureNotStopped()
            for ((index, stage) in plan.stages.withIndex()) {
                ensureNotStopped()
                mutableState.value = state.value.copy(phase = RunPhase.PREPARING, stageIndex = index,
                    stageElapsedMs = 0, message = "准备${stage.label}")
                event("STOP_BEFORE_STAGE")
                check(port.stopAll()) { "原设备停止未确认，禁止进入下一阶段" }
                event("STOP_CONFIRMED")
                ensureNotStopped()
                if (pauseRequested) {
                    update(RunPhase.PAUSED, "阶段间暂停，尚未启动下一设备")
                    event("BETWEEN_STAGE_PAUSED")
                    val idleStage = stage.copy(kind = StageKind.REST, stimulus = null)
                    while (pauseRequested) { ensureNotStopped(); port.verify(idleStage, true); tick() }
                    ensureNotStopped()
                }
                if (stage.kind == StageKind.STIMULATION) {
                    val actual = port.start(stage)
                    ensureNotStopped()
                    event("STIMULATION_CONFIRMED", actual)
                }
                update(RunPhase.RUNNING, "${stage.label}阶段执行中")
                event("STAGE_START", "${stage.id};${stage.kind.name};${stage.durationSeconds}s")
                var last = now()
                while (state.value.stageElapsedMs < stage.durationSeconds * 1000L) {
                    ensureNotStopped()
                    if (pauseRequested) {
                        update(RunPhase.PAUSING, "等待暂停确认")
                        event("PAUSE_REQUESTED")
                        if (stage.kind == StageKind.STIMULATION) port.pause(stage, true)
                        val pausedAt = now()
                        addTime((pausedAt - last).coerceAtLeast(0), stage)
                        update(RunPhase.PAUSED, "暂停已确认，阶段计时冻结")
                        event("PAUSE_CONFIRMED")
                        while (pauseRequested) { ensureNotStopped(); port.verify(stage, true); tick() }
                        ensureNotStopped()
                        if (state.value.stageElapsedMs >= stage.durationSeconds * 1000L) break
                        update(RunPhase.RESUMING, "等待恢复确认")
                        event("RESUME_REQUESTED")
                        if (stage.kind == StageKind.STIMULATION) port.pause(stage, false)
                        last = now()
                        update(RunPhase.RUNNING, "恢复已确认")
                        event("RESUME_CONFIRMED")
                    }
                    port.verify(stage, false)
                    tick()
                    val current = now()
                    addTime((current - last).coerceAtLeast(0), stage)
                    last = current
                }
                event("STAGE_TIME_REACHED")
                update(RunPhase.STOPPING, "阶段结束，等待设备停止确认")
                check(port.stopAll()) { "阶段结束后停止未确认" }
                event("STAGE_END_CONFIRMED")
            }
            completed = true
        } catch (error: Throwable) { failure = error }
        finally {
            withContext(NonCancellable) {
                update(RunPhase.STOPPING, "等待最终停止确认")
                val stopped = try { port.stopAll() } catch (_: Exception) { false }
                val terminal = when {
                    !stopped -> RunPhase.FAULTED
                    stopReason != null || failure is RunStopped || failure is CancellationException -> RunPhase.ABORTED
                    failure != null -> RunPhase.FAULTED
                    completed -> RunPhase.COMPLETED
                    else -> RunPhase.ABORTED
                }
                val message = when {
                    !stopped -> "停止未确认，请核对实际设备并重连检查"
                    stopReason != null -> stopReason!!
                    failure != null -> failure.message ?: "执行已中止"
                    else -> "所有阶段完成，设备已确认停止"
                }
                mutableState.value = state.value.copy(phase = terminal, message = message, stopConfirmed = stopped)
                try { event("RUN_${terminal.name}", message) }
                catch (_: Exception) { mutableState.value = state.value.copy(phase = RunPhase.FAULTED,
                    message = "$message；执行记录写入失败") }
                executing = false
            }
        }
        if (failure is CancellationException) throw failure
    }
    private fun addTime(delta: Long, stage: PlanStage) {
        val before = state.value.stageElapsedMs
        val after = (before + delta).coerceAtMost(stage.durationSeconds * 1000L)
        mutableState.value = state.value.copy(stageElapsedMs = after,
            totalElapsedMs = state.value.totalElapsedMs + after - before)
    }
    private class RunStopped(reason: String) : RuntimeException(reason)
}
