package com.example.platform.sj01

enum class StimulationRole(val label: String) {
    /** Display order follows the formal study's primary stimulation target. */
    MEDIAN("正中神经"), TRIGEMINAL("三叉神经"), VAGUS("迷走神经")
}

data class Sj01Frame(val command: Int, val data: ByteArray)

object Sj01Protocol {
    fun encode(command: Int, data: ByteArray = byteArrayOf()): ByteArray {
        require(command in 0..255 && data.size <= 250)
        val frame = byteArrayOf(0x55, 0xBB.toByte(), data.size.toByte(), command.toByte()) + data
        return frame + (frame.sumOf { it.toInt() and 255 } and 255).toByte()
    }
    fun control(enable: Boolean, modeId: Int): ByteArray {
        require(modeId in 1..8)
        return byteArrayOf(if (enable) 1 else 0, modeId.toByte())
    }
    fun intensity(level: Int): ByteArray {
        require(level in 0..20) { "强度必须为 0～20 档" }
        return byteArrayOf(level.toByte())
    }
}

/** One parser per connection. Notifications may split or concatenate frames. */
class Sj01FrameParser {
    private var buffer = byteArrayOf()
    private var lastByteAt = 0L
    fun reset() { buffer = byteArrayOf(); lastByteAt = 0 }
    fun feed(bytes: ByteArray, nowMs: Long): List<Sj01Frame> {
        if (lastByteAt != 0L && nowMs - lastByteAt > 2000) buffer = byteArrayOf()
        lastByteAt = nowMs
        buffer += bytes
        if (buffer.size > 4096) buffer = buffer.takeLast(512).toByteArray()
        val frames = mutableListOf<Sj01Frame>()
        while (buffer.size >= 2) {
            if (buffer[0] != 0x55.toByte() || buffer[1] != 0xBB.toByte()) {
                buffer = buffer.drop(1).toByteArray(); continue
            }
            if (buffer.size < 3) break
            val size = buffer[2].toInt() and 255
            if (size > 250) { buffer = buffer.drop(1).toByteArray(); continue }
            if (buffer.size < size + 5) break
            val checksum = buffer.take(size + 4).sumOf { it.toInt() and 255 } and 255
            if (checksum != (buffer[size + 4].toInt() and 255)) {
                buffer = buffer.drop(1).toByteArray(); continue
            }
            frames += Sj01Frame(buffer[3].toInt() and 255, buffer.copyOfRange(4, size + 4))
            buffer = buffer.drop(size + 5).toByteArray()
        }
        return frames
    }
}

enum class TherapyState(val label: String) { IDLE("待机"), RUNNING("运行"), PAUSED("暂停") }

data class Sj01Status(val state: TherapyState, val modeId: Int, val intensity: Int,
    val remainingSeconds: Int, val totalSeconds: Int, val battery: Int?, val charging: Boolean) {
    companion object {
        fun decode(data: ByteArray): Sj01Status {
            require(data.size == 11) { "状态报文长度错误" }
            fun u(i: Int) = data[i].toInt() and 255
            require(u(1) in 1..8 && u(2) in 0..20) { "状态枚举或档位错误" }
            return Sj01Status(when {
                u(0) and 2 != 0 -> TherapyState.PAUSED
                u(0) and 1 != 0 -> TherapyState.RUNNING
                else -> TherapyState.IDLE
            }, u(1), u(2), u(3) * 256 + u(4), u(5) * 256 + u(6),
                u(7).takeIf { it <= 100 }, u(0) and 4 != 0)
        }
    }
}

data class Sj01Mode(val id: Int, val type: Int, val flags: Int, val durationMinutes: Int,
    val parameters: Map<String, Double>) {
    val label: String get() = "模式 $id · " + when (type) { 0 -> "Tonic"; 1 -> "Burst"; else -> "未知波形($type)" } +
        " · ${durationMinutes}分" + if (flags and 1 != 0) " · SHAM" else ""
}
