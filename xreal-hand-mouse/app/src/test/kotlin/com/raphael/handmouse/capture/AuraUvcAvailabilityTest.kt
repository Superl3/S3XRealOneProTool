package com.raphael.handmouse.capture

import org.junit.Assert.assertEquals
import org.junit.Test
import com.raphael.handmouse.capture.AuraCameraPolicy.InterfaceShape
import com.raphael.handmouse.capture.AuraCameraPolicy.UvcAvailability

class AuraUvcAvailabilityTest {
    @Test fun displayAndNetworkOnlyAreNotVideo() {
        assertEquals(UvcAvailability.NOT_EXPOSED, AuraCameraPolicy.uvcAvailability(
            listOf(InterfaceShape(3, 0, 0, true), InterfaceShape(2, 13, 0, true), InterfaceShape(14, 1, 0, true))))
    }
    @Test fun unsupportedAlternateOrTransferDoesNotStartCapture() {
        assertEquals(UvcAvailability.UNSUPPORTED_ENDPOINT, AuraCameraPolicy.uvcAvailability(
            listOf(InterfaceShape(14, 2, 0, false), InterfaceShape(14, 2, 1, true))))
    }
    @Test fun supportedEndpointIsOnlyACandidate() {
        assertEquals(UvcAvailability.BULK_CANDIDATE, AuraCameraPolicy.uvcAvailability(
            listOf(InterfaceShape(14, 2, 1, false), InterfaceShape(14, 2, 0, true))))
    }
    @Test fun emptyEnumerationDoesNotExposeVideo() {
        assertEquals(UvcAvailability.NOT_EXPOSED, AuraCameraPolicy.uvcAvailability(emptyList()))
    }
}
