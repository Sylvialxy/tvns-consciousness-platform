package com.example.platform.logic.heartrate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

interface HeartRateLoopEndpoint {
    suspend fun baseConfirmed() { error("未配置基础刺激") }
    suspend fun startConfirmed()
    fun cancelPendingStart()
    suspend fun stopConfirmed()
    fun release()
}

/** Hardware acknowledgement, not a UI message, starts the stimulation timer. */
class HeartRateLoopSession(
    val engine: HeartRateLoop,
    private val endpoint: HeartRateLoopEndpoint,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val record: (String, TriggerEcgSample?, HeartRateLoop) -> Unit,
    private val changed: () -> Unit
) {
    var latestSample: TriggerEcgSample? = null
        private set
    var closed = false
        private set
    private var loggingFailed = false
    private var baseGeneration = 0L
    var manualOverride = false
        private set

    fun hardwareModeChanged(modeId: Int) {
        if (closed || manualOverride) return
        manualOverride = true
        endpoint.cancelPendingStart()
        engine.manualMode(modeId)
        event("HARDWARE_MODE_OVERRIDE mode=$modeId")
        changed()
    }

    fun start() {
        engine.start(now())
        event("SESSION_START")
        if (engine.config.continuousBase && engine.phase == HeartRateLoopPhase.PREPARING)
            dispatch(listOf(HeartRateLoopAction.BASE))
        changed()
    }
    fun sample(value: TriggerEcgSample) {
        if (closed || latestSample?.let { value.sequence <= it.sequence } == true) return
        latestSample = value
        val before = engine.phase
        val actions = if (manualOverride) emptyList() else engine.sample(value, now())
        if (before != engine.phase) event("PHASE_CHANGE $before -> ${engine.phase}")
        event("ECG_FEATURE")
        dispatch(actions)
        changed()
    }
    fun tick() {
        if (closed) return
        val before = engine.phase
        val actions = engine.tick(now())
        if (before != engine.phase) event("PHASE_CHANGE $before -> ${engine.phase}")
        dispatch(actions)
        changed()
        finishIfTerminal()
    }
    fun annotate(label: String) { if (!closed) event(label) }
    fun fault(reason: String) {
        if (closed) return
        event("FAULT $reason")
        dispatch(engine.fault(reason, now()))
        changed()
    }
    fun confirmContinue() {
        if (closed || manualOverride) return
        val actions = engine.continueAfterQuality(now())
        if (actions.isEmpty()) return
        event("QUALITY_RESUME_REQUEST")
        dispatch(actions)
        changed()
    }
    fun stop() {
        if (closed) return
        endpoint.cancelPendingStart()
        event("USER_STOP")
        dispatch(engine.stop(now()))
        changed()
    }
    private fun event(name: String) {
        if (loggingFailed) return
        try { record(name, latestSample, engine) }
        catch (_: Exception) {
            loggingFailed = true
            dispatch(engine.fault("记录写入失败", now()))
        }
    }
    private fun dispatch(actions: List<HeartRateLoopAction>) {
        for (action in actions) {
            if (action == HeartRateLoopAction.BASE) {
                val generation = ++baseGeneration
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        event("BASE_A_REQUEST")
                        if (engine.phase !in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING)) return@launch
                        endpoint.baseConfirmed()
                        if (generation != baseGeneration) return@launch
                        if (closed || engine.phase !in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING)) return@launch
                        val expired = engine.tick(now())
                        if (expired.isNotEmpty()) { dispatch(expired); return@launch }
                        engine.baseConfirmed(now())
                        event("BASE_A_ACK")
                    } catch (error: Exception) {
                        if (generation == baseGeneration && engine.phase in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING))
                            fault("基础刺激 A 失败：${error.message}")
                    }
                    changed()
                }
            } else if (action == HeartRateLoopAction.START) {
                event("TRIGGER_DECISION")
                if (engine.phase != HeartRateLoopPhase.STARTING) continue
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        event("START_REQUEST")
                        if (engine.phase != HeartRateLoopPhase.STARTING) return@launch
                        endpoint.startConfirmed()
                        if (closed || engine.phase != HeartRateLoopPhase.STARTING) return@launch
                        val expired = engine.tick(now())
                        if (expired.isNotEmpty()) { dispatch(expired); return@launch }
                        engine.started(now())
                        event("START_ACK")
                    } catch (error: Exception) {
                        if (engine.phase == HeartRateLoopPhase.STARTING) fault("刺激启动失败：${error.message}")
                    }
                    changed()
                }
            } else {
                baseGeneration++
                endpoint.cancelPendingStart()
                if (engine.endReason == "总运行时长到达") event("TOTAL_DURATION_REACHED")
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        event("STOP_REQUEST")
                        endpoint.stopConfirmed()
                        engine.stopped(now())
                        event("STOP_ACK")
                        if (engine.phase == HeartRateLoopPhase.QUALITY_PAUSED)
                            event("QUALITY_PAUSE ${engine.pauseReason}")
                    } catch (error: Exception) {
                        engine.stopFailed(error.message ?: "设备没有返回停止确认")
                        event("STOP_UNCONFIRMED")
                    }
                    changed()
                    finishIfTerminal()
                }
            }
        }
    }
    private fun finishIfTerminal() {
        if (!closed && engine.phase in setOf(HeartRateLoopPhase.ERROR, HeartRateLoopPhase.STOPPED)) {
            event("SESSION_END")
            closed = true
            endpoint.release()
        }
    }
}
