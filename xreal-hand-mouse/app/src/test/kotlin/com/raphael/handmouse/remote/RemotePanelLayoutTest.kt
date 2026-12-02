package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class RemotePanelLayoutTest {
    @Test fun portraitSheetLeavesRoomForTouchpadAndFitsPhone() {
        for (height in listOf(320, 400, 480, 600, 720, 900)) {
            for (open in listOf(false, true)) {
                val h = RemotePanelLayout.portrait(height, open)
                assertTrue(h.pad >= 240)
                assertTrue(h.settings <= 320)
                assertTrue(24 + h.pad + h.settings + (if (h.settings > 0) 8 else 0) <= height)
                assertEquals(open, h.settings > 0)
            }
        }
    }

    @Test fun landscapeHeightRespectsBarsAndDisplayScaling() {
        assertEquals(284, RemotePanelLayout.landscapeHeightDp(400))
        assertEquals(256, RemotePanelLayout.landscapeHeightDp(280))
        assertEquals(216, RemotePanelLayout.landscapeHeightDp(240))
    }

    @Test fun singleRailPreservesTouchpadWidth() {
        assertEquals(48, RemotePanelLayout.railWidthDp(360))
        assertEquals(48, RemotePanelLayout.railWidthDp(280))
        assertEquals(42, RemotePanelLayout.railWidthDp(220))
        assertEquals(36, RemotePanelLayout.railWidthDp(200))
    }

    @Test fun landscapeSingleRailFitsBudget() {
        for (width in listOf(360, 400, 480, 600, 720, 900)) {
            for (settingsOpen in listOf(false, true)) {
                val w = RemotePanelLayout.landscape(width, settingsOpen)
                val total = 56 + w.rail + RemotePanelLayout.RAIL_GAP_DP +
                    w.pad + if (settingsOpen) w.settings + 8 else 0
                assertTrue("width=$width settings=$settingsOpen total=$total", total <= width)
                assertTrue(w.pad >= 172)
                assertEquals(settingsOpen, w.settings > 0)
            }
        }
    }
}
