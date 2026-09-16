package com.example.platform.cateye

data class CatEyeEegFrame(
    val protocolTimeSeconds: Int,
    val samples: ShortArray,
    val rawFrame: ByteArray
)

data class CatEyeParseResult(
    val frames: List<CatEyeEegFrame>,
    val checksumErrors: Int,
    val discardedBytes: Int
)

/** Stateful stream parser: a notification may contain a partial frame or several frames. */
class CatEyeFrameParser {
    private val buffer = ArrayList<Byte>()

    @Synchronized
    fun append(bytes: ByteArray): CatEyeParseResult {
        bytes.forEach(buffer::add)
        val frames = mutableListOf<CatEyeEegFrame>()
        var checksumErrors = 0
        var discarded = 0

        while (true) {
            val header = findHeader()
            if (header < 0) {
                if (buffer.lastOrNull()?.toInt()?.and(0xff) == 0xaa) {
                    discarded += buffer.size - 1
                    while (buffer.size > 1) buffer.removeAt(0)
                } else {
                    discarded += buffer.size
                    buffer.clear()
                }
                break
            }
            repeat(header) { buffer.removeAt(0); discarded++ }
            if (buffer.size < 5) break
            val dataLength = unsigned(buffer[4])
            val frameSize = 6 + dataLength
            if (buffer.size < frameSize) break

            val candidate = ByteArray(frameSize) { buffer[it] }
            val expected = checksum(candidate, dataLength)
            val actual = unsigned(candidate.last())
            if (expected != actual) {
                buffer.removeAt(0)
                checksumErrors++
                discarded++
                continue
            }
            repeat(frameSize) { buffer.removeAt(0) }
            parseEeg(candidate, dataLength)?.let(frames::add)
        }
        return CatEyeParseResult(frames, checksumErrors, discarded)
    }

    @Synchronized
    fun reset() = buffer.clear()

    private fun parseEeg(frame: ByteArray, dataLength: Int): CatEyeEegFrame? {
        if (dataLength < 1 || unsigned(frame[5]) != 0x23) return null
        var offset = 6
        val dataEnd = 5 + dataLength
        while (offset + 2 <= dataEnd) {
            val type = unsigned(frame[offset])
            val length = unsigned(frame[offset + 1])
            offset += 2
            if (offset + length > dataEnd) return null
            if (type == 0x04 && length == 0x20) {
                val samples = ShortArray(16) { index ->
                    val low = unsigned(frame[offset + index * 2])
                    val high = unsigned(frame[offset + index * 2 + 1])
                    ((high shl 8) or low).toShort()
                }
                val time = unsigned(frame[2]) or (unsigned(frame[3]) shl 8)
                return CatEyeEegFrame(time, samples, frame.copyOf())
            }
            offset += length
        }
        return null
    }

    private fun findHeader(): Int {
        for (i in 0 until buffer.size - 1) {
            if (unsigned(buffer[i]) == 0xaa && unsigned(buffer[i + 1]) == 0xaa) return i
        }
        return -1
    }

    private fun checksum(frame: ByteArray, dataLength: Int): Int {
        var sum = 0
        for (i in 5 until 5 + dataLength) sum = (sum + unsigned(frame[i])) and 0xff
        return sum.inv() and 0xff
    }

    private fun unsigned(value: Byte): Int = value.toInt() and 0xff
}
