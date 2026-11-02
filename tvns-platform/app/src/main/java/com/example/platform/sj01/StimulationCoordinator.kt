package com.example.platform.sj01

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Protocol-independent transaction boundary, shared by UI and feedback strategies. */
interface StimulationEndpoint {
    val ready: Boolean
    suspend fun status(): Sj01Status
    suspend fun stop()
    suspend fun selectMode(id: Int)
    suspend fun start(id: Int)
    suspend fun setIntensity(level: Int)
    suspend fun pause(paused: Boolean)
}

class StimulationCoordinator(
    private val endpoints: () -> Map<StimulationRole, StimulationEndpoint>,
    private val modeId: (StimulationRole) -> Int?,
    private val level: (StimulationRole) -> Int,
    private val onSelected: (StimulationRole) -> Unit
) {
    private val mutex = Mutex()
    // A STOP invalidates all queued starts/switches, including an in-flight transaction.
    var generation = 0L
        private set
    fun invalidate() { generation++ }

    private suspend fun snapshots(): Map<StimulationRole, Sj01Status> {
        val devices = endpoints()
        require(devices.isNotEmpty()) { "请先绑定刺激设备" }
        return devices.mapValues { (role, device) ->
            check(device.ready) { "${role.label}设备状态未知，请重连确认后再操作" }
            device.status()
        }
    }
    private fun checkGeneration(expected: Long) {
        check(expected == generation) { "操作已被停止命令取消" }
    }
    suspend fun activate(role: StimulationRole, prepare: (suspend () -> Unit)? = null) {
        val expected = generation
        mutex.withLock {
            val devices = endpoints()
            val target = devices[role] ?: error("请先绑定${role.label}设备")
            val id = modeId(role) ?: error("请先为${role.label}选择设备模式")
            val states = snapshots()
            check(!states.getValue(role).charging) { "目标设备正在充电，无法启动" }
            checkGeneration(expected)
            // Include PAUSED and target itself. Starting an existing session is never a resume.
            states.filterValues { it.state != TherapyState.IDLE }.forEach { (r, _) ->
                devices.getValue(r).stop()
                check(devices.getValue(r).status().state == TherapyState.IDLE) { "${r.label}未确认停止" }
            }
            checkGeneration(expected)
            prepare?.invoke()
            checkGeneration(expected)
            target.selectMode(id)
            val before = target.status()
            check(before.state == TherapyState.IDLE && before.modeId == id) { "目标模式未确认" }
            // Never carry another device's intensity across a switch.
            target.setIntensity(0)
            checkGeneration(expected)
            try {
                target.start(id)
                checkGeneration(expected)
                val running = target.status()
                // Some SJ01 firmware reports IDLE while intensity is exactly 0:
                // this is the intended no-output titration baseline, not a failed
                // start. Once the operator raises the physical level, the device
                // reports RUNNING and the plan monitor adopts that state.
                check((running.state == TherapyState.RUNNING ||
                    (level(role) == 0 && running.state == TherapyState.IDLE)) && running.modeId == id) { "设备未确认启动" }
                target.setIntensity(level(role))
                checkGeneration(expected)
                check(target.status().intensity == level(role)) { "档位未确认" }
                // Re-read peers to detect changes made using their physical buttons.
                devices.filterKeys { it != role }.forEach { (r, device) ->
                    check(device.status().state == TherapyState.IDLE) { "${r.label}设备出现活动会话，已中止切换" }
                }
                onSelected(role)
            } catch (error: Exception) {
                // Best effort only; callers retain unknown state if this cannot be confirmed.
                runCatching { target.stop() }
                throw error
            }
        }
    }
    suspend fun select(role: StimulationRole) {
        val expected = generation
        mutex.withLock {
            val states = snapshots()
            checkGeneration(expected)
            check(states.values.all { it.state == TherapyState.IDLE }) { "运行期间请使用“切换并启动”，或先停止全部设备" }
            check(endpoints().containsKey(role)) { "请先绑定${role.label}设备" }
            onSelected(role)
        }
    }
    suspend fun stopAll() {
        mutex.withLock {
            // Different connections may stop concurrently; a silent peer must not delay the active device.
            val failures = coroutineScope {
                endpoints().map { (role, device) -> async {
                    try {
                        check(device.ready)
                        device.stop()
                        check(device.status().state == TherapyState.IDLE)
                        null
                    } catch (_: Exception) { role.label }
                } }.awaitAll().filterNotNull()
            }
            check(failures.isEmpty()) { "${failures.joinToString("、")}尚未确认停止，请检查设备" }
        }
    }
    suspend fun adjust(role: StimulationRole, value: Int) = mutex.withLock {
        require(value in 0..20)
        val states = snapshots()
        check(states.filterKeys { it != role }.values.all { it.state == TherapyState.IDLE }) { "其他设备仍有活动会话" }
        val device = endpoints().getValue(role)
        device.setIntensity(value)
        check(device.status().intensity == value) { "档位未确认" }
    }
    suspend fun pause(role: StimulationRole, paused: Boolean) = mutex.withLock {
        val states = snapshots()
        check(states.filterKeys { it != role }.values.all { it.state == TherapyState.IDLE }) { "其他设备仍有活动会话" }
        val expected = if (paused) TherapyState.RUNNING else TherapyState.PAUSED
        check(states.getValue(role).state == expected) { "设备状态不允许此操作" }
        val device = endpoints().getValue(role)
        device.pause(paused)
        check(device.status().state == if (paused) TherapyState.PAUSED else TherapyState.RUNNING) { "暂停/恢复未确认" }
    }
}
