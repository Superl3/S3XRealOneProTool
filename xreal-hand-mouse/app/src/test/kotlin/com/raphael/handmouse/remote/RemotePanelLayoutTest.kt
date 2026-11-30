package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class RemotePanelLayoutTest {
    @Test fun sideRailsKeepControlsReachableInPortrait() {
        assertEquals(44, RemotePanelLayout.railWidthDp(360))
        assertEquals(44, RemotePanelLayout.railWidthDp(280))
        assertEquals(38, RemotePanelLayout.railWidthDp(260))
        assertEquals(36, RemotePanelLayout.railWidthDp(200))
    }

    @Test fun landscapeUsesBothRailsAndStaysWithinBudget() {
        for (width in listOf(360, 400, 480, 600, 720, 900)) {
            for (settingsOpen in listOf(false, true)) {
                val w = RemotePanelLayout.landscape(width, settingsOpen)
                val total = 56 + 2 * (w.rail + RemotePanelLayout.RAIL_GAP_DP) +
                    w.pad + if (settingsOpen) w.settings + 8 else 0
                assertTrue("width=$width settings=$settingsOpen total=$total", total <= width)
                assertTrue(w.pad > 0)
                if (width >= 400) assertTrue(w.pad >= 172)
                assertEquals(settingsOpen, w.settings > 0)
            }
        }
    }
}
