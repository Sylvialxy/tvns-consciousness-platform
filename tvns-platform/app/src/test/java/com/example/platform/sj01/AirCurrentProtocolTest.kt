package com.example.platform.sj01

import org.junit.Assert.*
import org.junit.Test

class AirCurrentProtocolTest {
    @Test fun firmware331UsesRawCodeOperationTwo() {
        assertArrayEquals(byteArrayOf(0x55,0xBB.toByte(),3,0x59,2,0xCC.toByte(),0x0C,0x46),
            Sj01Protocol.encode(0x59,AirCurrentProtocol.rawTarget(3276)))
        assertArrayEquals(byteArrayOf(2,-1,-1),AirCurrentProtocol.rawTarget(65535))
        assertArrayEquals(byteArrayOf(2,0,0),AirCurrentProtocol.rawTarget(0))
        assertEquals(65535,AirCurrentProtocol.rawCode("65535"))
        listOf("0","65536","-1","0.7").forEach { value ->
            assertThrows(IllegalArgumentException::class.java) { AirCurrentProtocol.rawCode(value) }
        }
    }
    @Test fun targetUsesExactIntegerMicroampsAndLittleEndian() {
        assertEquals(700,AirCurrentProtocol.microamps("0.7"))
        assertEquals(13300,AirCurrentProtocol.microamps("13.3"))
        assertArrayEquals(byteArrayOf(6,0xBC.toByte(),2),AirCurrentProtocol.target(6,700))
        assertArrayEquals(byteArrayOf(0x55,0xBB.toByte(),3,0x59,6,0xBC.toByte(),2,0x30),
            Sj01Protocol.encode(0x59,AirCurrentProtocol.target(6,700)))
    }
    @Test fun invalidStepsAndLimitsAreRejected() {
        listOf("0","0.01","0.15","13.4","NaN","-0.1").forEach { text ->
            assertThrows(IllegalArgumentException::class.java) { AirCurrentProtocol.microamps(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { AirCurrentProtocol.target(8,0) }
    }
    @Test fun repliesMustEchoRequestedOperation() {
        val data=byteArrayOf(0,0,1,1,1,1,1,0x34,0x12,-1,-1)
        val status=AirCurrentProtocol.decode(data,0)
        assertTrue(status.output);assertFalse(status.zero);assertEquals(0x1234,status.code)
        assertThrows(IllegalArgumentException::class.java) { AirCurrentProtocol.decode(data,5) }
        assertTrue(AirCurrentProtocol.decode(byteArrayOf(0,0,1,0,0,0,0,0,0,-1,-1),0).zero)
    }
}
