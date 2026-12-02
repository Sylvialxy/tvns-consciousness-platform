package com.example.platform.sj01

import org.junit.Assert.*
import org.junit.Test

class Sj01Protocol12Test {
    @Test fun statusQueryMatchesSupplierVector() {
        assertArrayEquals(byteArrayOf(0x55, 0xBB.toByte(), 0, 0x10, 0x20), Sj01Protocol.encode(0x10))
    }
    @Test fun everySplitPreservesFrameIncludingSingleHeaderByte() {
        val frame = Sj01Protocol.encode(0x10, byteArrayOf(3, 2, 20, 0, 90, 0, 60, 100, -1, -1, 0))
        for (split in 0..frame.size) {
            val parser = Sj01FrameParser()
            val frames = parser.feed(frame.copyOfRange(0, split), 1) +
                parser.feed(frame.copyOfRange(split, frame.size), 2)
            assertEquals(1, frames.size)
            val status = Sj01Status.decode(frames.single().data)
            assertEquals(TherapyState.PAUSED, status.state)
            assertEquals(20, status.intensity)
            assertEquals(90, status.remainingSeconds)
        }
    }
    @Test fun corruptedFrameDoesNotHideFollowingValidFrame() {
        val valid = Sj01Protocol.encode(0x10)
        val broken = valid.clone().apply { this[lastIndex] = 0 }
        assertEquals(1, Sj01FrameParser().feed(broken + valid, 1).size)
    }
    @Test fun rejectsOutOfRangeIntensity() {
        assertArrayEquals(byteArrayOf(20), Sj01Protocol.intensity(20))
        assertThrows(IllegalArgumentException::class.java) { Sj01Protocol.intensity(21) }
    }
    @Test fun rejectsWaveformWithoutBiphasicTimingMargin() {
        val values = mapOf("type" to 1.0, "freq" to 1000.0, "pw" to 500.0,
            "bn" to 5.0, "bfreq" to 25.0, "on" to 50000000.0, "off" to 10000000.0)
        assertThrows(IllegalArgumentException::class.java) { Sj01ModeValidation.validate(values, 20) }
        Sj01ModeValidation.validate(values + mapOf("freq" to 100.0, "pw" to 200.0, "bfreq" to 4.0), 20)
    }
}
