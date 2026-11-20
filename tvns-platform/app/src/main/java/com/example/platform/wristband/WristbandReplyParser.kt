package com.example.platform.wristband

/** Skip complete data frames so embedded payload bytes cannot be mistaken for replies. */
internal class WristbandReplyParser {
    private val buffer = ArrayList<Byte>()
    fun reset() = buffer.clear()
    fun append(data: ByteArray): List<Pair<Int, Int>> {
        buffer.addAll(data.toList())
        val replies = mutableListOf<Pair<Int, Int>>()
        while (buffer.size >= 4) {
            fun u(i: Int) = buffer[i].toInt() and 255
            val type = u(1)
            val length = (u(2) shl 8) or u(3)
            if (u(0) != 255 || type !in listOf(0xF0,0xF1,0xF2,0xFA,0xFB,0xFC) || length !in 2..1024) {
                buffer.removeAt(0); continue
            }
            val total = length + 4
            if (buffer.size < total) break
            if ((buffer.take(total-1).sumOf { it.toInt() and 255 } and 255) != u(total-1)) {
                buffer.removeAt(0); continue
            }
            if (type in 0xF0..0xF2) replies += type to u(4)
            repeat(total) { buffer.removeAt(0) }
        }
        return replies
    }
}
