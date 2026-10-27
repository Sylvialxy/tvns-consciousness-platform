package com.example.platform.sj01

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class Sj01ProtocolTest {
    private fun hex(value: String) = value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
    @Test fun suppliedBusinessVectorsRoundTripAtEverySplit() {
        val source = javaClass.getResourceAsStream("/sj01_vectors.json")!!.bufferedReader().use { it.readText() }
        val vectors = JsonParser().parse(source).asJsonObject.getAsJsonArray("vectors")
        var tested = 0
        vectors.forEach { value ->
            val vector = value.asJsonObject
            if (vector["channel"].asString == "business") {
                val raw = hex(vector["frame_hex"].asString)
                val command = vector["cmd"].asString.toInt(16)
                val data = hex(vector["data_hex"].asString)
                assertArrayEquals(vector["name"].asString, raw, Sj01Protocol.encode(command, data))
                for (split in 0..raw.size) {
                    val parser = Sj01FrameParser()
                    val frames = parser.feed(raw.copyOfRange(0, split), 1) + parser.feed(raw.copyOfRange(split, raw.size), 2)
                    assertEquals(1, frames.size)
                    assertEquals(command, frames.single().command)
                    assertArrayEquals(data, frames.single().data)
                }
                tested++
            }
        }
        assertEquals(40, tested)
    }
    @Test fun checksumFailureAndNoiseRecoverWithoutAcceptingBadFrame() {
        val valid = Sj01Protocol.encode(0x10)
        val bad = valid.clone().also { it[it.lastIndex] = 0 }
        val parser = Sj01FrameParser()
        val frames = parser.feed(byteArrayOf(9, 0x55, 7) + bad + valid + valid, 1)
        assertEquals(2, frames.size)
    }
    @Test fun partialFramesExpireAndResetAcrossConnections() {
        val raw = Sj01Protocol.encode(0x10)
        val parser = Sj01FrameParser()
        assertTrue(parser.feed(raw.take(3).toByteArray(), 1).isEmpty())
        assertTrue(parser.feed(raw.drop(3).toByteArray(), 3000).isEmpty())
        parser.feed(raw.take(3).toByteArray(), 3001)
        parser.reset()
        assertTrue(parser.feed(raw.drop(3).toByteArray(), 3002).isEmpty())
        assertEquals(1, parser.feed(raw, 3003).size)
    }
    @Test fun pausedBitWinsAndUnavailableBatteryStaysUnknown() {
        val status = Sj01Status.decode(hex("03 01 05 07 26 07 08 FF FF FF 00"))
        assertEquals(TherapyState.PAUSED, status.state)
        assertEquals(1830, status.remainingSeconds)
        assertEquals(1800, status.totalSeconds)
        assertNull(status.battery)
    }
    @Test fun responseAndShortStatusHaveDifferentPayloadLengths() {
        val parser = Sj01FrameParser()
        val frames = parser.feed(Sj01Protocol.encode(0x12, ByteArray(4)) + Sj01Protocol.encode(0x12, ByteArray(12)), 1)
        assertEquals(listOf(4, 12), frames.map { it.data.size })
    }
    @Test(expected = IllegalArgumentException::class) fun invalidIntensityIsRejected() { Sj01Protocol.intensity(21) }
    @Test(expected = IllegalArgumentException::class) fun invalidStateIsRejected() { Sj01Status.decode(ByteArray(11)) }
    @Test fun defaultBurstPassesAndImpossibleTimingFails() {
        val values = mapOf("type" to 1.0, "freq" to 100.0, "pw" to 200.0, "bn" to 5.0,
            "bfreq" to 4.0, "on" to 60000000.0, "off" to 60000000.0, "hold" to 1.0)
        Sj01ModeValidation.validate(values, 30)
        try { Sj01ModeValidation.validate(values + ("pw" to 5000000.0), 30); fail("must reject impossible pulse width") }
        catch (_: IllegalArgumentException) { }
    }
    @Test fun clockUsesBeijingRegardlessOfPhoneTimezone() {
        val instant = java.time.Instant.parse("2026-10-15T06:30:00Z")
        val expected = hex("00 30 14 15 10 04 26")
        assertArrayEquals(expected, Sj01Clock.encode(instant))
        assertEquals(instant, Sj01Clock.decode(expected))
    }
    @Test fun clockHandlesBeijingMidnight() {
        val instant = java.time.Instant.parse("2026-10-25T16:00:00Z")
        assertArrayEquals(hex("00 00 00 26 10 01 26"), Sj01Clock.encode(instant))
        assertEquals(instant, Sj01Clock.decode(Sj01Clock.encode(instant)))
    }
    @Test(expected = IllegalArgumentException::class) fun clockRejectsInvalidBcd() {
        Sj01Clock.decode(hex("0A 30 14 15 10 04 26"))
    }
    @Test(expected = IllegalArgumentException::class) fun clockRejectsIncorrectWeekday() {
        Sj01Clock.decode(hex("00 30 14 15 10 05 26"))
    }
}
