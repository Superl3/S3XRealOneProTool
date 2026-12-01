package com.raphael.handmouse.fx

import org.junit.Assert.*
import org.junit.Test

class FxSettingsTest {
    @Test fun identityAndBlackLift() {
        for (i in 0..255) {
            val x = i / 255f
            assertEquals(x, FxSettings.ORIGINAL.direct(x), 0.00001f)
            assertEquals(x, FxSettings.ORIGINAL.rgb(x, x, x)[0], 0.00001f)
        }
        val v = FxSettings(lift = 0.2f)
        assertEquals(0.2f, v.direct(0f), 0.00001f)
        assertEquals(1f, v.direct(1f), 0.00001f)
        assertEquals(0.6f, v.direct(0.5f), 0.00001f)
    }

    @Test fun gammaDirectionsAndClipping() {
        assertTrue(FxSettings(gamma = 2f).rgb(0.25f, 0.25f, 0.25f)[0] > 0.25f)
        assertTrue(FxSettings(gamma = 0.5f).rgb(0.25f, 0.25f, 0.25f)[0] < 0.25f)
        assertEquals(1f, FxSettings.SUNLIGHT.rgb(1f, 1f, 1f)[0], 0.00001f)
        assertEquals(0.2f, FxSettings.SUNLIGHT.rgb(0f, 0f, 0f)[0], 0.00001f)
    }

    @Test fun saturationAndMalformedPreferences() {
        val out = FxSettings(saturation = 0f).rgb(1f, 0f, 0f)
        out.forEach { assertEquals(0.2126f, it, 0.00001f) }
        val v = FxSettings(Float.NaN, 99f, Float.POSITIVE_INFINITY, -10f, -1f).bounded()
        assertEquals(FxSettings(1f, 0.4f, 1f, 0.5f, 0f), v)
    }
}
