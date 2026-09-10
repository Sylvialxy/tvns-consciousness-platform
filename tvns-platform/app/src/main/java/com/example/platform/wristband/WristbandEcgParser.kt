package com.example.platform.wristband

data class WristbandEcgFrame(
    val sequence: Int,
    val rawSamples: IntArray,
    val millivoltSamples: DoubleArray
)

data class WristbandParseResult(
    val frames: List<WristbandEcgFrame>,
    val checksumErrors: Int,
    val discardedBytes: Int
)

/** Stateful parser because one BLE notification may contain a partial frame or several frames. */
class WristbandEcgParser {
    private val buffer = ArrayList<Byte>()

    fun append(bytes: ByteArray): WristbandParseResult {
        buffer.addAll(bytes.toList())
        val frames = mutableListOf<WristbandEcgFrame>()
        var checksumErrors = 0
        var discardedBytes = 0

        while (true) {
            val headerIndex = findEcgHeader()
            if (headerIndex < 0) {
                // Retain a trailing FF because it may be the first byte of the next header.
                val retain = if (buffer.lastOrNull()?.toInt()?.and(0xFF) == 0xFF) 1 else 0
                discardedBytes += buffer.size - retain
                repeat(buffer.size - retain) { buffer.removeAt(0) }
                break
            }
            if (headerIndex > 0) {
                discardedBytes += headerIndex
                repeat(headerIndex) { buffer.removeAt(0) }
            }
            if (buffer.size < HEADER_SIZE) break

            val declaredLength = (unsigned(buffer[2]) shl 8) or unsigned(buffer[3])
            val totalLength = HEADER_SIZE + declaredLength
            if (declaredLength != ECG_DECLARED_LENGTH) {
                buffer.removeAt(0)
                discardedBytes++
                continue
            }
            if (buffer.size < totalLength) break

            val packet = ByteArray(totalLength) { buffer[it] }
            val expectedChecksum = packet.last().toInt() and 0xFF
            val actualChecksum = packet.dropLast(1).sumOf { it.toInt() and 0xFF } and 0xFF
            if (actualChecksum != expectedChecksum) {
                buffer.removeAt(0)
                checksumErrors++
                discardedBytes++
                continue
            }

            frames += parseFrame(packet)
            repeat(totalLength) { buffer.removeAt(0) }
        }
        return WristbandParseResult(frames, checksumErrors, discardedBytes)
    }

    fun reset() = buffer.clear()

    private fun findEcgHeader(): Int {
        for (index in 0 until buffer.size - 1) {
            if (unsigned(buffer[index]) == 0xFF && unsigned(buffer[index + 1]) == 0xFA) return index
        }
        return -1
    }

    private fun parseFrame(packet: ByteArray): WristbandEcgFrame {
        val raw = IntArray(SAMPLES_PER_FRAME)
        val mv = DoubleArray(SAMPLES_PER_FRAME)
        for (sampleIndex in 0 until SAMPLES_PER_FRAME) {
            val offset = DATA_OFFSET + sampleIndex * BYTES_PER_SAMPLE
            var value = (unsigned(packet[offset]) shl 16) or
                (unsigned(packet[offset + 1]) shl 8) or
                unsigned(packet[offset + 2])
            if (value and SIGN_BIT != 0) value -= FULL_SCALE_24_BIT
            raw[sampleIndex] = value
            mv[sampleIndex] = rawToMillivolts(value)
        }
        return WristbandEcgFrame(unsigned(packet[SEQUENCE_OFFSET]), raw, mv)
    }

    private fun rawToMillivolts(raw: Int): Double =
        1000.0 * raw * 2.42 / (12.0 * (8388608.0 - 1.0)) * ECG_TO_MV_RATE

    private fun unsigned(byte: Byte) = byte.toInt() and 0xFF

    companion object {
        private const val HEADER_SIZE = 4
        private const val ECG_DECLARED_LENGTH = 194
        private const val SEQUENCE_OFFSET = 4
        private const val DATA_OFFSET = 5
        private const val BYTES_PER_SAMPLE = 3
        private const val SAMPLES_PER_FRAME = 64
        private const val SIGN_BIT = 0x800000
        private const val FULL_SCALE_24_BIT = 0x1000000
        private const val ECG_TO_MV_RATE = 1.263
    }
}
