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
        if (closed) return
        latestSample = value
        val actions = if (manualOverride) emptyList() else engine.sample(value, now())
        event("ECG_FEATURE")
        dispatch(actions)
        changed()
    }
    fun tick() {
        if (closed) return
        if (!manualOverride || engine.phase == HeartRateLoopPhase.STOPPING) dispatch(engine.tick(now()))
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
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        event("BASE_A_REQUEST")
                        if (engine.phase !in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING)) return@launch
                        endpoint.baseConfirmed()
                        engine.baseConfirmed(now())
                        event("BASE_A_ACK")
                    } catch (error: Exception) {
                        if (engine.phase in setOf(HeartRateLoopPhase.PREPARING, HeartRateLoopPhase.RETURNING))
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
                        event("START_ACK")
                        engine.started(now())
                    } catch (error: Exception) {
                        if (engine.phase == HeartRateLoopPhase.STARTING) fault("刺激启动失败：${error.message}")
                    }
                    changed()
                }
            } else {
                endpoint.cancelPendingStart()
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        event("STOP_REQUEST")
                        endpoint.stopConfirmed()
                        engine.stopped(now())
                        event("STOP_ACK")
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
