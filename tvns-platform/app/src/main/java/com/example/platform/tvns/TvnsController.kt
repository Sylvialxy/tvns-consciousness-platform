package com.example.platform.tvns

import android.util.Log
import com.example.platform.bluetooth.BluetoothClient

/**
 * tVNS 设备控制器
 * 职责：
 * 1. 接收上层策略模块的高级指令 (如 "开始刺激", "调整电流")
 * 2. 检查设备连接状态
 * 3. 调用 StimCommandBuilder 生成字节命令
 * 4. 通过 BluetoothClient 发送命令
 */
class TvnsController(
    private val bluetoothClient: BluetoothClient,
    // 传入一个函数来获取连接状态，解耦 ViewModel
    private val isDeviceConnected: () -> Boolean
) {

    companion object {
        private const val TAG = "TvnsController"
    }

    /** 当前选中通道 (0x01, 0x02, 0x03)，默认通道1 */
    var channel: Byte = 0x01

    /**
     * 1. 开始干预 (应用全套参数并启动输出)
     * 适用于：策略初始化、参数发生重大变更（如频率、脉宽改变）时
     */
    fun start(param: StimParam) {
        if (!checkConnection()) return

        Log.i(TAG, "开始干预: ${param.toSummaryString()}, 通道: 0x${String.format("%02X", channel)}")

        // 生成 "Set All" 命令，并设置立即启动标志为 true
        val cmdParam = StimCommandBuilder.buildSetAllCommand(
            channel = channel,
            param = param,
            startOutputImmediately = true
        )
        Log.i(TAG, "发送SetAll指令 [${cmdParam.size}字节]: ${cmdParam.toHexString()}")

        // 发送命令
        bluetoothClient.writeData(cmdParam)
        // 发送控制命令
        val cmdCtrl = StimCommandBuilder.buildOutputControlCommand(
            channel = channel,
            enable = true
        )
        Log.i(TAG, "发送OutputControl(ON)指令 [${cmdCtrl.size}字节]: ${cmdCtrl.toHexString()}")

        bluetoothClient.writeData(cmdCtrl)
    }

    /**
     * 2. 停止干预 (仅关闭输出，不清除参数)
     * 适用于：暂停、干预结束、紧急停止
     */
    fun stop() {
        if (!checkConnection()) return

        Log.i(TAG, "停止干预 (Output OFF), 通道: 0x${String.format("%02X", channel)}")

        // 生成关闭输出命令
        val cmd = StimCommandBuilder.buildOutputControlCommand(
            channel = channel,
            enable = false
        )
        Log.i(TAG, "发送OutputControl(OFF)指令 [${cmd.size}字节]: ${cmd.toHexString()}")

        bluetoothClient.writeData(cmd)
    }

    /**
     * 3. 实时调整电流 (轻量级指令)
     * 适用于：用户手动调节电流
     * @param intensityValue: 电流强度值 (DAC值或协议整型)
     */
    fun updateIntensity(intensityValue: Int) {
        if (!checkConnection()) return

        Log.d(TAG, "实时调整电流 -> $intensityValue")

        // 生成单参数调整命令
        val cmd = StimCommandBuilder.buildCurrentAdjustmentCommand(
            channel = channel,
            intensity = intensityValue
        )
        Log.i(TAG, "发送CurrentAdjustment指令 [${cmd.size}字节]: ${cmd.toHexString()}")

        bluetoothClient.writeData(cmd)
    }

    /**
     * 4. 实时调整频率 (轻量级指令)
     * 适用于：贝叶斯优化、自适应反馈闭环控制动态调节频率
     * @param frequencyValue: 频率值 (Hz)
     */
    fun updateFrequency(frequencyValue: Int) {
        if (!checkConnection()) return

        Log.d(TAG, "实时调整频率 -> $frequencyValue Hz")

        // 生成单独设置频率的命令 (该方法已在 StimCommandBuilder 中实现)
        val cmd = StimCommandBuilder.buildFrequencyAdjustmentCommand(
            channel = channel,
            freq = frequencyValue
        )
        Log.i(TAG, "发送FrequencyAdjustment指令 [${cmd.size}字节]: ${cmd.toHexString()}")

        bluetoothClient.writeData(cmd)
    }

    /**
     * 5. 更新完整参数并保持输出
     * 适用于：策略在运行中改变了多个参数，需要无缝切换
     * 注意：SetAll 会重置设备内部状态（包括停止输出），
     *       因此必须在 SetAll 之后追加 OutputControl(ON) 重新启动输出
     */
    fun updateParameters(param: StimParam) {
        if (!checkConnection()) return

        Log.i(TAG, "更新参数配置: ${param.toSummaryString()}, 通道: 0x${String.format("%02X", channel)}")

        // 1. 发送 SetAll 刷新参数
        val cmdSetAll = StimCommandBuilder.buildSetAllCommand(
            channel = channel,
            param = param,
            startOutputImmediately = true
        )
        Log.i(TAG, "发送SetAll(更新参数)指令 [${cmdSetAll.size}字节]: ${cmdSetAll.toHexString()}")
        bluetoothClient.writeData(cmdSetAll)
    }

    /**
     * 内部检查连接状态
     */
    private fun checkConnection(): Boolean {
        if (!isDeviceConnected()) {
            Log.w(TAG, "指令发送失败: 设备未连接")
            return false
        }
        return true
    }

    /**
     * ByteArray 转十六进制字符串，用于日志打印
     */
    private fun ByteArray.toHexString(): String =
        joinToString(" ") { String.format("%02X", it) }
}