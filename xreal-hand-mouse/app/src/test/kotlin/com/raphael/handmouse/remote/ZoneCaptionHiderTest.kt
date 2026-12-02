package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class ZoneCaptionHiderTest {
    private val task = DexTasks.Task(20, 35, "probe/.Main", DexTasks.Bounds(650,0,1270,530), true)
    private val strip = "name=Embedded{View root of ReusableWindowDecorViewHost#11}, displayId=35, " +
        "frame=[650,0][1270,60], touchableRegion=[650,0][1270,60]"

    @Test fun onlyReachableAlignedCaptionProvidesFullscreenPoint() {
        assertEquals(1156 to 30, ZoneCaptionHider.button(strip, task))
        assertNull(ZoneCaptionHider.button("name=Popup, displayId=35, frame=[1120,0][1200,80]\n$strip", task))
        assertNull(ZoneCaptionHider.button(strip.replace("displayId=35", "displayId=0"), task))
        assertNull(ZoneCaptionHider.button(strip.replace("touchableRegion=[650", "touchableRegion=[1170"), task))
    }

    @Test fun immersiveOwnerIsScopedToDisplay() {
        val state = "Display #34:\nfullImmersiveTaskId=17\nDisplay #35:\nfullImmersiveTaskId=20"
        assertEquals(20, ZoneCaptionHider.immersiveTask(state,35))
        assertNull(ZoneCaptionHider.immersiveTask(state,36))
    }
}
