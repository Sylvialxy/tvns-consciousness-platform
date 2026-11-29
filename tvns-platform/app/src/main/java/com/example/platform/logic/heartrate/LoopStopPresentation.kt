package com.example.platform.logic.heartrate

internal object LoopStopPresentation {
    private fun startRejection(engine:HeartRateLoop):Int? =
        Regex("命令 0x12 被拒绝，结果码 ([123])(?![0-9])").find(engine.stopReason)?.groupValues?.get(1)?.toInt()
    fun guidance(engine:HeartRateLoop):String? = when(startRejection(engine)) {
        1 -> "请拔掉刺激器USB线，确认设备待机后重试。"
        2 -> "请打开设备管理，重新读取并核对当前模式参数后重试。"
        3 -> "请确认刺激器待机，刷新状态后重试；若仍失败，重启刺激器并重新连接。"
        else -> null
    }
    fun message(engine:HeartRateLoop):String {
        val reason=when(startRejection(engine)) {
            1 -> "刺激器因USB或充电锁定拒绝启动"
            2 -> "刺激器无法加载当前模式"
            3 -> "刺激器未能启动，设备未返回具体原因"
            else -> engine.stopReason
        }
        if(!engine.stopConfirmed)return "$reason；停止未确认，请检查设备"
        if(startRejection(engine)!=null)return "$reason；设备已确认停止"
        return when(reason) {
            "手动结束" -> "已手动结束闭环，设备已确认停止"
            "总运行时长到达" -> "总运行时长已到，设备已确认停止"
            else -> "因${reason}结束闭环，设备已确认停止"
        }
    }
}
