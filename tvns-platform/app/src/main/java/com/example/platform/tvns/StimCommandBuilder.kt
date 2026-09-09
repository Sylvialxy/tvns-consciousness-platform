package com.example.platform.tvns

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/**
 * 刺激设备协议命令构建器
 * 基于 DataPackage.java 逻辑重构
 *
 * // 1. 创建参数
 * val myParam = StimParam(
 *     freq = 25,              // 25 Hz
 *     pulseWidth = 200,       // 200 us
 *     currentIntensity = 150, // 假设对应 1.5 mA
 *     mode = StimMode.BURST,  // 开启 Burst 模式
 *     burstFreq = 2.0f,       // Burst 频率 2 Hz
 *     blockOnTime = 30,       // 刺激 30秒
 *     blockOffTime = 30,      // 休息 30秒
 *     durationMinutes = 20    // 总共 20分钟
 * )
 *
 * // 2. 生成命令 (通道 1, 立即开始)
 * val commandBytes = StimCommandBuilder.buildSetAllCommand(
 *     channel = 1,
 *     param = myParam,
 *     startOutputImmediately = true
 * )
 *
 * // 3. 发送 commandBytes 到蓝牙特征值...
 * // bluetoothService.write(commandBytes)
 */
object StimCommandBuilder {

    private const val HEAD_WRITE: Byte = 0xA5.toByte()
    private const val ADDRESS_ALL: Byte = 0x62

    // --- 新设备 (28字节) ---
    private const val PACKET_LENGTH_NEW = 28

    // --- 旧设备 (21字节) ---
    private const val PACKET_LENGTH_LEGACY = 21

    // --- 地址码定义 ---
    private const val ADDRESS_CONTROL: Byte = 0x50  // 控制开关
    private const val ADDRESS_CURRENT: Byte = 0x51  // 单独设置电流
    private const val ADDRESS_Plus_Width: Byte = 0x52
    private const val ADDRESS_Plus_Freq: Byte = 0x53
    private const val ADDRESS_On_Time: Byte = 0x54
    private const val ADDRESS_Off_Time: Byte = 0x55
    private const val ADDRESS_Duration: Byte = 0x58
    private const val ADDRESS_All: Byte = 0x62

    // 批量设置所有
    /**
     * 1. 控制指定通道的信号输出开关 (对应 getOutputPackage)
     *
     * @param channel 通道号 (0x01, 0x02, 0x03)
     * @param enable  true: 开启输出; false: 停止输出
     */
    fun buildOutputControlCommand(channel: Byte, enable: Boolean): ByteArray {
        // 包总长 6 字节
        // Head(1) + Addr(1) + Len(1) + Wait(1) + Chan(1) + Flag(1)
        val buffer = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)

        buffer.put(HEAD_WRITE)
        buffer.put(ADDRESS_CONTROL)
        buffer.put(2.toByte()) // 数据长度: channel(1) + flag(1) = 2
        buffer.put(0.toByte()) // Wait
        buffer.put(channel)
        buffer.put(if (enable) 1.toByte() else 0.toByte())

        return buffer.array()
    }

    /**
     * 2. 实时调整电流强度 (只改变电流，不中断其他逻辑)
     * 适用于干预过程中根据用户反馈动态调节
     *
     * @param channel 通道号
     * @param intensity 电流强度值 (对应 DAC 值或协议规定的整型值)
     */
    fun buildCurrentAdjustmentCommand(channel: Byte, intensity: Int): ByteArray {
        // 包总长 7 字节
        // Head(1) + Addr(1) + Len(1) + Wait(1) + Chan(1) + Val(2)
        val buffer = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)

        buffer.put(HEAD_WRITE)
        buffer.put(ADDRESS_CURRENT) // 0x51
        buffer.put(3.toByte())      // 数据长度: channel(1) + current(2) = 3
        buffer.put(0.toByte())      // Wait
        buffer.put(channel)

        // 写入 2 字节的电流值 (低位在前)
        buffer.putShort(intensity.toShort())

        return buffer.array()
    }

    /**
     * 4. 实时调整刺激频率 (Frequency)
     * 适用于自适应干预(闭环控制)动态调整频率
     *
     * @param channel 通道号
     * @param freq 频率值。注意：根据原 `buildSetAllCommand` 协议，频率可能需要放大 10 倍 (即单位为 0.1Hz)
     * 此处假设传入的是实际 Hz (如 25)，并在内部进行 * 10 处理。
     * 如果您的新协议要求直接传整型 Hz，请移除 `* 10`。
     */
    fun buildFrequencyAdjustmentCommand(channel: Byte, freq: Int): ByteArray {
        // 包总长 7 字节
        val buffer = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)

        buffer.put(HEAD_WRITE)
        buffer.put(ADDRESS_Plus_Freq) // 请确认该地址 (如 0x53) 是否与协议手册一致
        buffer.put(3.toByte())        // 数据长度: channel(1) + freq(2) = 3
        buffer.put(0.toByte())        // Wait
        buffer.put(channel)

        // 原 SetAll 协议中，频率数据格式为: freq * 10 (单位 0.1Hz)
        // 请务必与硬件工程师确认独立设置频率时是否也需要乘 10
        val freqData = (freq * 10).toShort()
        buffer.putShort(freqData)

        return buffer.array()
    }

    /**
     * 构建 "Set All" (0x62) 完整参数设置指令 — 旧设备协议 (21字节)
     *
     * 旧设备包结构 (21字节):
     * [0]     Head (0xA5)
     * [1]     Address (0x62)
     * [2]     数据长度 (0x11 = 17)
     * [3]     Wait (0)
     * [4]     Channel
     * [5-6]   电流 (2字节)
     * [7-8]   脉宽 (2字节)
     * [9-10]  脉冲频率 (2字节, *10, 单位0.1Hz)
     * [11-12] OnTime 微观开时间 (2字节, ms)
     * [13-14] OffTime 微观关时间 (2字节, ms)
     * [15-16] 持续时间 (2字节, 分钟)
     * [17-18] BlockOnTime (2字节, 高位含onOutput标志)
     * [19-20] BlockOffTime (2字节)
     *
     * @param channel 通道号 (通常为 1 或 2)
     * @param param   刺激参数对象
     * @param startOutputImmediately true: 先执行 BlockOn (立即输出); false: 先执行 BlockOff (等待)
     */
    fun buildSetAllCommandLegacy(channel: Byte, param: StimParam, startOutputImmediately: Boolean): ByteArray {
        val buffer = ByteBuffer.allocate(PACKET_LENGTH_LEGACY).order(ByteOrder.LITTLE_ENDIAN)

        // [0] 包头
        buffer.put(HEAD_WRITE)
        // [1] 地址
        buffer.put(ADDRESS_ALL)
        // [2] 数据长度 0x11 = 17
        buffer.put(0x11.toByte())
        // [3] Wait
        buffer.put(0.toByte())
        // [4] 通道
        buffer.put(channel)

        // [5-6] 电流
        buffer.putShort(param.currentIntensity.toShort())

        // [7-8] 脉宽
        buffer.putShort(param.pulseWidth.toShort())

        // [9-10] 脉冲频率 * 10 (单位 0.1Hz)
        buffer.putShort((param.freq * 10).toShort())

        // [11-12] OnTime, [13-14] OffTime
        val onTimeMs: Int
        val offTimeMs: Int

        if (param.mode == StimMode.TONIC || param.burstFreq <= 0) {
            // Tonic: OnTime = BlockOnTime * 1000, OffTime = BlockOffTime * 1000
            onTimeMs = param.blockOnTime * 1000
            offTimeMs = param.blockOffTime * 1000
        } else {
            // Burst: OnTime = 5个脉冲周期, OffTime = burst周期 - onTime
            onTimeMs = ceil(1000.0 / param.freq * 5.0).toInt()
            offTimeMs = ceil(1000.0 / param.burstFreq).toInt() - onTimeMs
        }

        buffer.putShort(onTimeMs.toShort())
        buffer.putShort(offTimeMs.toShort())

        // [15-16] 持续时间 (旧设备: 直接写分钟数, 2字节)
        buffer.putShort(param.durationMinutes.toShort())

        // [17-18] BlockOnTime (高位含 onOutput 标志)
        val blockOnData = param.blockOnTime
        val lowByte = (blockOnData % 256).toByte()
        val highByte = if (startOutputImmediately) {
            (blockOnData / 256 and 0x7F).toByte()  // 最高位为0: 立即输出
        } else {
            (blockOnData / 256 or 0x80).toByte()    // 最高位为1: 等待
        }
        buffer.put(lowByte)
        buffer.put(highByte)

        // [19-20] BlockOffTime
        buffer.putShort(param.blockOffTime.toShort())

        return buffer.array()
    }

    /**
     * 构建 "Set All" (0x62) 完整参数设置指令 — 新设备协议 (28字节)
     *
     * 新设备包结构 (28字节):
     * [0]     Head (0xA5)
     * [1]     Address (0x62)
     * [2]     数据长度 (0x18 = 24)
     * [3]     Wait (0)
     * [4]     Channel
     * [5-6]   电流 (2字节)
     * [7-8]   脉宽 (2字节)
     * [9-10]  脉冲频率 (2字节, *10)
     * [11-12] OnTime (2字节, ms)
     * [13-14] OffTime (2字节, ms)
     * [15-16] RiseTime 上升时间 (2字节)
     * [17-18] BlockOnTime (2字节, 高位含onOutput标志)
     * [19-20] BlockOffTime (2字节)
     * [21]    负脉冲
     * [22]    Sham
     * [23-24] FallTime 下降时间 (2字节)
     * [25-27] 持续时间 (3字节, 秒)
     */
    fun buildSetAllCommandNew(channel: Byte, param: StimParam, startOutputImmediately: Boolean): ByteArray {
        val buffer = ByteBuffer.allocate(PACKET_LENGTH_NEW).order(ByteOrder.LITTLE_ENDIAN)

        // [0] 包头
        buffer.put(HEAD_WRITE)
        // [1] 地址 Address_All
        buffer.put(ADDRESS_ALL)
        // [2] 数据长度 (0x18 = 24)
        buffer.put(24.toByte())
        // [3] Wait (0)
        buffer.put(0.toByte())
        // [4] 通道 Channel
        buffer.put(channel)

        // [5-6] 电流 (Current)
        // 原协议直接取 param[6]
        buffer.putShort(param.currentIntensity.toShort())

        // [7-8] 脉宽 (Pulse Width)
        buffer.putShort(param.pulseWidth.toShort())

        // [9-10] 脉冲频率 (Pulse Freq)
        // 原协议: data = params[1] * 10 (单位 0.1Hz)
        buffer.putShort((param.freq * 10).toShort())

        // [11-12] OnTime (微观开时间)
        // [13-14] OffTime (微观关时间)
        val onTimeMs: Int
        val offTimeMs: Int

        if (param.mode == StimMode.TONIC || param.burstFreq <= 0) {
            // --- Tonic 模式逻辑 ---
            // 原协议: Tonic模式下，OnTime = BlockOnTime * 1000
            onTimeMs = param.blockOnTime * 1000
            offTimeMs = param.blockOffTime * 1000
        } else {
            // --- Burst 模式逻辑 ---
            // 1. 计算 Burst OnTime (5个脉冲周期的时间)
            // 原协议算法: Math.ceil((1000.0 / freq) * 5.0)
            val pulsePeriodMs = 1000.0 / param.freq
            onTimeMs = ceil(pulsePeriodMs * 5.0).toInt()

            // 2. 计算 Burst OffTime
            // 原协议算法: (1000 / burstFreq) - onTime
            // 这里 burstFreq 可能是浮点数 (如 0.5Hz)，原协议 params[2] 是 int
            // 如果 burstFreq 是 0.5Hz，周期是 2000ms
            val burstPeriodMs = (1000.0 / param.burstFreq).toInt()
            offTimeMs = burstPeriodMs - onTimeMs
        }

        buffer.putShort(onTimeMs.toShort())
        buffer.putShort(offTimeMs.toShort())

        // [15-16] 上升时间 (Rise Time) - 原协议写死 5s
        buffer.putShort(param.riseTime.toShort())

        // [17-18] Block On Time (宏观开时间)
        // 特殊处理: Byte 18 的最高位决定是否立即输出
        // 这里我们需要手动处理这两个字节，因为 ByteBuffer.putShort 没法方便地操作高位 bit
        val blockOnData = param.blockOnTime
        val lowByte = (blockOnData % 256).toByte()
        var highByte = (blockOnData / 256).toByte()

        if (!startOutputImmediately) {
            // 原协议: 最高位为1 (wait) -> 0x80
            highByte = (highByte.toInt() or 0x80).toByte()
        } else {
            // 原协议: 最高位为0 (immediate) -> 0x7f logic
            highByte = (highByte.toInt() and 0x7F).toByte()
        }
        buffer.put(lowByte)
        buffer.put(highByte)

        // [19-20] Block Off Time (宏观关时间)
        buffer.putShort(param.blockOffTime.toShort())

        // [21] 负脉冲 (Fixed 0x00)
        buffer.put(0.toByte())

        // [22] Sham 假刺激 (Fixed 0)
        buffer.put(0.toByte())

        // [23-24] 下降时间 (Fall Time) - 原协议写死 5s
        buffer.putShort(param.fallTime.toShort())

        // [25-27] 持续时间 Duration (3 字节!)
        // 原协议: data = params[5] * 60 (转换为秒)
        val totalSeconds = param.durationMinutes * 60
        // 3字节 Little Endian: Low, Mid, High
        buffer.put((totalSeconds and 0xFF).toByte())
        buffer.put(((totalSeconds shr 8) and 0xFF).toByte())
        buffer.put(((totalSeconds shr 16) and 0xFF).toByte())

        // B0 04 00
        return buffer.array()
    }

    // ==================== 设备版本分发 ====================

    /**
     * 是否使用新设备协议，默认 false (旧设备)
     * 由外部通过 setUseNewDevice() 切换
     */
    var useNewDevice: Boolean = false

    /**
     * 根据 useNewDevice 标志自动分发到对应协议的 SetAll 命令
     */
    fun buildSetAllCommand(channel: Byte, param: StimParam, startOutputImmediately: Boolean): ByteArray {
        return if (useNewDevice) {
            buildSetAllCommandNew(channel, param, startOutputImmediately)
        } else {
            buildSetAllCommandLegacy(channel, param, startOutputImmediately)
        }
    }
}