package com.example.platform.cateye

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CatEyeFrameParserTest {
    @Test
    fun parsesFragmentedEegFrame() {
        val samples = ShortArray(16) { (it - 8).toShort() }
        val data = byteArrayOf(0x23, 0x04, 0x20) + samples.flatMap {
            listOf((it.toInt() and 0xff).toByte(), ((it.toInt() shr 8) and 0xff).toByte())
        }.toByteArray()
        val prefix = byteArrayOf(0x55, 0x66, 0xAA.toByte(), 0xAA.toByte(), 0x34, 0x12, data.size.toByte())
        val body = prefix + data
        val sum = data.fold(0) { acc, b -> (acc + (b.toInt() and 0xff)) and 0xff }
        val frame = body + (sum.inv() and 0xff).toByte()
        val parser = CatEyeFrameParser()

        val first = parser.append(frame.copyOfRange(0, 8))
        assertEquals(0, first.frames.size)
        assertEquals(2, first.discardedBytes)
        val result = parser.append(frame.copyOfRange(8, frame.size))

        assertEquals(1, result.frames.size)
        assertEquals(0, result.checksumErrors)
        assertEquals(0, result.discardedBytes)
        assertEquals(0x1234, result.frames.single().protocolTimeSeconds)
        assertArrayEquals(samples, result.frames.single().samples)
    }
}
