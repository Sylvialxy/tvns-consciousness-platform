package com.example.platform.logic.strategy

// 2. 定义干预策略类型
enum class InterventionStrategy {
    NONE,       // 无策略 (默认)
    FIXED,      // 固定参数
    LOOP,       // 多参数轮询
    THRESHOLD,  // 阈值控制 (需 5min RMSSD)
    TREND,      // 趋势跟踪 (需 2min RMSSD)
    PREDICTION  // 参数预测 (需 5min RMSSD + 洗脱期)
}