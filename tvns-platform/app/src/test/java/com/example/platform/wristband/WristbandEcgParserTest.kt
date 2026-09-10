package com.example.platform.wristband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WristbandEcgParserTest {
    @Test
    fun parsesFrameSplitAcrossNotifications() {
        val packet = ecgPacket(sequence = 7, firstSample = -1)
        val parser = WristbandEcgParser()

        assertTrue(parser.append(packet.copyOfRange(0, 37)).frames.isEmpty())
        val result = parser.append(packet.copyOfRange(37, packet.size))

        assertEquals(1, result.frames.size)
        assertEquals(7, result.frames.single().sequence)
        assertEquals(-1, result.frames.single().rawSamples.first())
        assertEquals(64, result.frames.single().rawSamples.size)
    }

    @Test
    fun rejectsBadChecksumAndRecoversAtNextHeader() {
        val bad = ecgPacket(sequence = 1, firstSample = 10).also { it[it.lastIndex]++ }
        val good = ecgPacket(sequence = 2, firstSample = 20)
        val result = WristbandEcgParser().append(bad + good)

        assertEquals(1, result.checksumErrors)
        assertEquals(1, result.frames.size)
        assertEquals(2, result.frames.single().sequence)
        assertEquals(20, result.frames.single().rawSamples.first())
    }

    private fun ecgPacket(sequence: Int, firstSample: Int): ByteArray {
        val packet = ByteArray(198)
        packet[0] = 0xFF.toByte()
        packet[1] = 0xFA.toByte()
        packet[2] = 0x00
        packet[3] = 0xC2.toByte()
        packet[4] = sequence.toByte()
        val encoded = firstSample and 0xFFFFFF
        packet[5] = (encoded ushr 16).toByte()
        packet[6] = (encoded ushr 8).toByte()
        packet[7] = encoded.toByte()
        packet[packet.lastIndex] = (packet.dropLast(1).sumOf { it.toInt() and 0xFF } and 0xFF).toByte()
        return packet
    }
}
