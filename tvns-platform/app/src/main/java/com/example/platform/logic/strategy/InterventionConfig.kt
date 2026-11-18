package com.example.platform.logic.strategy

import com.example.platform.tvns.StimParam

/**
 * 干预策略配置密封类
 * 用于在 UI 层和逻辑层之间传递具体的策略意图和参数
 */
sealed class InterventionConfig {

    fun withIntensity(level: Int): InterventionConfig = when (this) {
        is Fixed -> copy(param = param.copy(currentIntensity = level))
        is Bayes -> copy(initialParam = initialParam.copy(currentIntensity = level))
        is Threshold -> copy(enhancedParam = enhancedParam.copy(currentIntensity = level),
            maintenanceParam = maintenanceParam.copy(currentIntensity = level))
        is Trend -> copy(enhancedParam = enhancedParam.copy(currentIntensity = level),
            maintenanceParam = maintenanceParam.copy(currentIntensity = level))
        is Loop -> copy(params = params.map { it.copy(currentIntensity = level) })
    }

    // 1. 固定单参数模式
    data class Fixed(val param: StimParam) : InterventionConfig()

    // 2. 贝叶斯优化模式 (通常需要初始参数，后续由算法自动调整)
    data class Bayes(val initialParam: StimParam) : InterventionConfig()

    // 3. 状态阈值模式 (基于 HRV 等生理指标阈值切换)
    data class Threshold(
        val enhancedParam: StimParam,    // 增强型参数 (状态差时使用)
        val maintenanceParam: StimParam  // 维持型参数 (状态好时使用)
    ) : InterventionConfig()

    // 4. 趋势跟踪模式 (基于生理指标变化斜率)
    data class Trend(
        val enhancedParam: StimParam,
        val maintenanceParam: StimParam
    ) : InterventionConfig()

    // 5. 多参数轮询模式
    data class Loop(
        val params: List<StimParam>, // 轮询列表
        val interval : Int = 5
    ) : InterventionConfig()
}
