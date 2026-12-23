package com.example.platform.wristband
import org.junit.Test
import org.junit.Assert.*
class WristbandConnectionPolicyTest {
    @Test fun retriesOnlyInitialRemoteDisconnectAndNeverRestartsAcquisition() {
        assertTrue(WristbandConnectionPolicy.retryHandshake(19,0,false,false))
        assertTrue(WristbandConnectionPolicy.retryHandshake(19,1,false,false))
        assertFalse(WristbandConnectionPolicy.retryHandshake(19,2,false,false))
        assertFalse(WristbandConnectionPolicy.retryHandshake(19,0,true,false))
        assertFalse(WristbandConnectionPolicy.retryHandshake(19,0,false,true))
        assertFalse(WristbandConnectionPolicy.retryHandshake(133,0,false,false))
    }
}
