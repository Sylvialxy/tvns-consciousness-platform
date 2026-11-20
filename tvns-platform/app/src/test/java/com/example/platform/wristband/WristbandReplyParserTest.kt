package com.example.platform.wristband

import org.junit.Assert.*
import org.junit.Test

class WristbandReplyParserTest {
    private fun frame(type: Int, payload: ByteArray): ByteArray {
        val size = payload.size + 1
        val bytes = byteArrayOf(255.toByte(),type.toByte(),(size shr 8).toByte(),size.toByte()) + payload
        return bytes + (bytes.sumOf { it.toInt() and 255 } and 255).toByte()
    }
    @Test fun disableDownsamplingUsesCorrectDeliveredProtocolBytes() {
        assertArrayEquals(byteArrayOf(-1,-16,0,2,6,-9), WristbandProtocol.DISABLE_DOWNSAMPLING)
    }
    @Test fun fragmentedResponseIsParsedBeforeCollectionStarts() {
        val parser = WristbandReplyParser()
        val reply = frame(0xF0,byteArrayOf(1))
        assertTrue(parser.append(reply.copyOfRange(0,3)).isEmpty())
        assertEquals(listOf(0xF0 to 1),parser.append(reply.copyOfRange(3,reply.size)))
    }
    @Test fun payloadThatLooksLikeReplyCannotAcknowledgeControl() {
        val payload = ByteArray(193)
        frame(0xF0,byteArrayOf(1)).copyInto(payload,12)
        val parser = WristbandReplyParser()
        assertTrue(parser.append(frame(0xFA,payload)).isEmpty())
        assertEquals(listOf(0xF0 to 2),parser.append(frame(0xF0,byteArrayOf(2))))
    }
    @Test fun badChecksumDoesNotProduceSuccess() {
        val parser = WristbandReplyParser()
        val bad=frame(0xF0,byteArrayOf(1));bad[5]=0
        assertTrue(parser.append(bad).isEmpty())
        assertEquals(listOf(0xF0 to 1),parser.append(frame(0xF0,byteArrayOf(1))))
    }
}
