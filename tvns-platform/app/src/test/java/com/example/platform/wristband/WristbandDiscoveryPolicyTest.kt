package com.example.platform.wristband
import org.junit.Test
import org.junit.Assert.*
class WristbandDiscoveryPolicyTest {
    @Test fun targetAndTransportMustBeDistinguished() {
        assertTrue(WristbandDiscoveryPolicy.isTarget(" HEART-SENSOR-A "))
        assertFalse(WristbandDiscoveryPolicy.isTarget(null))
        assertFalse(WristbandDiscoveryPolicy.isTarget("other"))
        assertFalse(WristbandDiscoveryPolicy.supportsGatt(1))
        assertTrue(WristbandDiscoveryPolicy.supportsGatt(2))
        assertTrue(WristbandDiscoveryPolicy.supportsGatt(3))
    }
}
