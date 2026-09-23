package com.example.platform.cateye

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CatEyeSessionRecorderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun independentDevicesKeepRawValuesAndSegmentBoundaries() {
        val a = CatEyeSessionRecorder(temp.root, "session", "AA:01")
        val b = CatEyeSessionRecorder(temp.root, "session", "AA:02")
        val samples = shortArrayOf(Short.MIN_VALUE, -1, 0, Short.MAX_VALUE)
        val frame = CatEyeEegFrame(65535, samples, byteArrayOf())
        a.notification(byteArrayOf(0xAA.toByte(), 0, 0xFF.toByte()), 1000, 5000, 0)
        a.frame(frame, 1000, 5000, 0)
        assertEquals(0, a.savedSamples)
        a.flush()
        assertEquals(4, a.savedSamples)
        a.event("INTERRUPTION", "lost,\"connection\"", 2000)
        a.frame(frame.copy(protocolTimeSeconds = 0), 9000, 9000000, 1)
        b.frame(frame.copy(samples = shortArrayOf(123)), 3000, 6000, 0)
        a.close()
        b.close()
        val rows = File(a.directory, "eeg.csv").readLines()
        assertEquals(9, rows.size)
        assertEquals("0,1000,5000,0,65535,0,-32768", rows[1])
        assertEquals("4,9000,9000000,1,0,0,-32768", rows[5])
        assertEquals("1000,5000,0,AA00FF", File(a.directory, "notify.csv").readLines()[1])
        assertTrue(File(a.directory, "events.csv").readText().contains("\"lost,\"\"connection\"\"\""))
        assertEquals(2, File(b.directory, "eeg.csv").readLines().size)
        assertEquals(8, a.savedSamples)
        assertEquals(1, b.savedSamples)
    }

    @Test fun interleavedStreamsDoNotMixSamplesOrLoseFinalBufferedData() {
        val writers = (1..3).map { CatEyeSessionRecorder(temp.root, "load", "device$it") }
        repeat(1000) { packet ->
            writers.forEachIndexed { device, recorder ->
                recorder.frame(CatEyeEegFrame(packet / 16, ShortArray(16) { device.toShort() }, byteArrayOf()), packet.toLong(), packet.toLong(), 0)
            }
            if (packet % 80 == 0) writers.forEach { it.flush() }
        }
        writers.forEachIndexed { device, recorder ->
            recorder.close()
            assertEquals(16000, recorder.savedSamples)
            val rows = File(recorder.directory, "eeg.csv").readLines().drop(1)
            assertEquals(16000, rows.size)
            assertTrue(rows.all { it.substringAfterLast(',') == device.toString() })
            assertEquals("15999", rows.last().substringBefore(','))
        }
    }
}
