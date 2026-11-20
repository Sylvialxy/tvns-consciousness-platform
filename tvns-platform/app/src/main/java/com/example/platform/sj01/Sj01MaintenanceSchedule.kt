package com.example.platform.sj01

/** Heartbeat and status requests share the same serialized GATT transaction path. */
class Sj01MaintenanceSchedule {
    enum class Task { HEARTBEAT, STATUS }
    private var generation: Long? = null
    private var heartbeatAt: Long? = null
    private var statusAt: Long? = null

    fun next(nowMs: Long, connectionGeneration: Long): Task? {
        if (generation != connectionGeneration) {
            generation = connectionGeneration
            heartbeatAt = null
            statusAt = null
        }
        return when {
            heartbeatAt == null || nowMs - heartbeatAt!! >= 5000 -> Task.HEARTBEAT
            statusAt == null || nowMs - statusAt!! >= 2000 -> Task.STATUS
            else -> null
        }
    }
    fun confirmed(task: Task, nowMs: Long) {
        when (task) {
            Task.HEARTBEAT -> heartbeatAt = nowMs
            Task.STATUS -> statusAt = nowMs
        }
    }
}

data class Sj01HeartbeatStatus(
    val confirmations: Int = 0,
    val lastConfirmedWallMs: Long? = null,
    val error: String? = null
) {
    fun description(): String {
        if (error != null) return "心跳异常：$error"
        val at = lastConfirmedWallMs ?: return "等待 SJ01 心跳确认"
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(at))
        return "SJ01 心跳已确认 $confirmations 次 · 最近 $time"
    }
}
