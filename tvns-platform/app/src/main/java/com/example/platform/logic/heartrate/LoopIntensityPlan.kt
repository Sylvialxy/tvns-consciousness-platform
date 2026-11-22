package com.example.platform.logic.heartrate

/** A reduction caps both modes; an explicit increase changes only its own mode. */
class LoopIntensityPlan(val baseId: Int, baseLevel: Int, val triggerId: Int, triggerLevel: Int) {
    data class Change(val reduction: Boolean, val baseLevel: Int, val triggerLevel: Int) {
        val message: String get() = if (reduction)
            "已降档：A $baseLevel 档 / B $triggerLevel 档；后续切换按此执行"
        else "已调高当前模式：A $baseLevel 档 / B $triggerLevel 档"
    }
    private val levels = mutableMapOf(baseId to baseLevel, triggerId to triggerLevel)
    init { require(baseId != triggerId && baseLevel >= 0 && triggerLevel >= 0) }
    fun level(modeId: Int): Int = levels[modeId] ?: error("模式不属于本次闭环")
    fun confirmed(modeId: Int, value: Int): Change? {
        require(value >= 0)
        val old = level(modeId)
        if (value == old) return null
        if (value < old) levels.keys.toList().forEach { levels[it] = minOf(levels.getValue(it), value) }
        levels[modeId] = value
        return Change(value < old, level(baseId), level(triggerId))
    }
}
