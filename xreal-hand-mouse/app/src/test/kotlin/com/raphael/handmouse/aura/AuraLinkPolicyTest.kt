package com.raphael.handmouse.aura

import org.junit.Assert.*
import org.junit.Test

class AuraLinkPolicyTest {
    @Test fun observedRoutesAndRejectUnknown() {
        assertEquals(AuraLinkPolicy.Kind.NCM, AuraLinkPolicy.address("169.254.2.10")?.kind)
        assertEquals("169.254.1.1", AuraLinkPolicy.address("169.254.1.10")?.peer)
        listOf("169.254.1.1", "169.254.3.10", "169.254.2.255", "192.168.2.10", "169.254.2.010").forEach {
            assertNull(AuraLinkPolicy.address(it))
        }
    }
    @Test fun imuMustNotFallBackToEcm() {
        assertTrue(AuraLinkPolicy.permitted(AuraLinkPolicy.Service.IMU, AuraLinkPolicy.Kind.NCM))
        assertFalse(AuraLinkPolicy.permitted(AuraLinkPolicy.Service.IMU, AuraLinkPolicy.Kind.ECM))
        assertEquals(52999, AuraLinkPolicy.port(AuraLinkPolicy.Service.CONTROL))
        assertEquals(52995, AuraLinkPolicy.port(AuraLinkPolicy.Service.RGB))
        assertEquals(52997, AuraLinkPolicy.port(AuraLinkPolicy.Service.SLAM))
    }
}
