package com.example.platform.logic.heartrate

/** A reduction caps both modes; an explicit increase changes only its own mode. */
class LoopIntensityPlan(val baseId: Int, baseLevel: Int, val triggerId: Int, triggerLevel: Int) {
    private val levels = mutableMapOf(baseId to baseLevel, triggerId to triggerLevel)
    init { require(baseId != triggerId && baseLevel > 0 && triggerLevel > 0) }
    fun level(modeId: Int): Int = levels[modeId] ?: error("模式不属于本次闭环")
    fun confirmed(modeId: Int, value: Int) {
        require(value > 0)
        val old = level(modeId)
        if (value < old) levels.keys.toList().forEach { levels[it] = minOf(levels.getValue(it), value) }
        levels[modeId] = value
    }
}
