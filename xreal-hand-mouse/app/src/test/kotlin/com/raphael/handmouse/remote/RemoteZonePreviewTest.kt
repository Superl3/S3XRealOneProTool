package com.raphael.handmouse.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteZonePreviewTest {
    private val preview = RemoteZonePreview("Test", 1920f / 1024f, emptyList())

    @Test fun portraitPadCentersMapWithoutStretchingZones() {
        assertEquals(DexTasks.Bounds(0, 308, 720, 692), preview.mapFrame(720, 1000))
    }

    @Test fun widePadFitsMapToHeight() {
        assertEquals(DexTasks.Bounds(187, 0, 1312, 600), preview.mapFrame(1500, 600))
    }
}
