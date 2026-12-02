package com.example.platform.tvns

import android.os.Parcelable
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize



/**
 * 刺激参数配置实体类
 */
@Parcelize
data class StimParam(
    // ============ 1. 基础电学参数 ============
    /** 载波/脉冲频率 Hz，SJ01 模式 JSON 按 Hz 编码。 */
    var freq: Int = 25,

    /** 脉冲宽度 (μs), 默认 200μs */
    var pulseWidth: Int = 200,

    /** SJ01 业务档位 0～20（2026-10-23 协议）。 */
    var currentIntensity: Int = 0,

    // ============ 2. 模式与调制参数 ============
    /** 输出模式: Tonic 或 Burst */
    var mode: StimMode = StimMode.TONIC,

    /** * Burst 调制频率 (Hz), 仅在 BURST 模式下有效.
     * 对应协议 params[2]. 例如 2Hz, 0.5Hz 等.
     * 若为 0，则视为 Tonic 模式逻辑.
     */
    var burstFreq: Int = 0,
    /** SJ01 簇内完整载波周期数。 */
    var burstCount: Int = 5,

    // ============ 3. 宏观时序控制 (Block Cycle) ============
    /** * 宏观周期的开启时间 (秒).
     * 对应协议 BlockOnTime.
     */
    var blockOnTime: Int = 30,

    /** * 宏观周期的关闭时间 (秒).
     * 对应协议 BlockOffTime.
     */
    var blockOffTime: Int = 30,

    // ============ 4. 全局控制 ============
    /** * 总持续时间 (分钟).
     * 对应协议 params[5], 协议内部会转为秒 (3字节).
     */
    var durationMinutes: Int = 20,

    /**
     * 上升时间 (秒), 协议默认 5
     */
    var riseTime: Int = 5,

    /**
     * 下降时间 (秒), 协议默认 5
     */
    var fallTime: Int = 5

) : Parcelable {

    /**
     * 辅助属性：是否为 Burst 模式
     */
    @IgnoredOnParcel
    val isBurstMode: Boolean
        get() = mode == StimMode.BURST

    /**
     * 获取占空比 (0.0 - 1.0)
     */
    fun getDutyCycle(): Float {
        // 如果是 Tonic 且没有宏观间歇，则为 100%
        if (mode == StimMode.TONIC) {
            if (blockOffTime == 0) return 1.0f
            return blockOnTime.toFloat() / (blockOnTime + blockOffTime)
        }

        // Burst 模式下的微观占空比计算比较复杂，取决于 burstFreq 和 载波 freq
        // 这里仅计算宏观 Block 的占空比用于 UI 显示
        if (blockOnTime + blockOffTime == 0) return 0f
        return blockOnTime.toFloat() / (blockOnTime + blockOffTime)
    }

    fun toSummaryString(): String {
        return if (mode == StimMode.TONIC) {
            "Tonic | ${freq}Hz | ${pulseWidth}μs"
        } else {
            "Burst (${burstFreq}Hz) | ${freq}Hz | ${pulseWidth}μs"
        }
    }
}
