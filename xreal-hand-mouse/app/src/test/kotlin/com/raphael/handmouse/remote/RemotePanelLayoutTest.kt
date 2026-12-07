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

    @Test fun windowEditorKeepsLargeRowsAndFitsAvailableHeight() {
        assertEquals(320,RemotePanelLayout.editorHeightDp(600))
        assertEquals(256,RemotePanelLayout.editorHeightDp(280))
        assertEquals(216,RemotePanelLayout.editorHeightDp(240))
        assertEquals(48,RemotePanelLayout.EDITOR_ROW_DP)
        for(h in listOf(160,240,280,344,720))
            assertTrue(RemotePanelLayout.editorHeightDp(h)+24<=h)
    }
    @Test fun speedButtonsUseExistingPrecisionAndLimits() {
        assertEquals(1.60f,RemotePanelLayout.speedStep(1.55f,1,.5f,3f),.0001f)
        assertEquals(1.50f,RemotePanelLayout.speedStep(1.55f,-1,.5f,3f),.0001f)
        assertEquals(.25f,RemotePanelLayout.speedStep(.25f,-1,.25f,3f),.0001f)
        assertEquals(3f,RemotePanelLayout.speedStep(3f,1,.5f,3f),.0001f)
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
