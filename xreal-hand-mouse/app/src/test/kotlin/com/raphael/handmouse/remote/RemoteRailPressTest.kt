package com.raphael.handmouse.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRailPressTest {
    @Test fun holdFeedbackArmsOnceAndMovingStillCancels() {
        val p=RemoteRailPress(12f)
        p.down(0,0f,0f)
        assertFalse(p.tick(499))
        assertTrue(p.tick(500))
        assertFalse(p.tick(600))
        p.move(20f,0f)
        assertEquals(PressClassifier.Outcome.NONE,p.up(700,0f,0f))
    }

    @Test fun releaseCommitsOneLongAction() {
        val p=RemoteRailPress(12f)
        p.down(0,0f,0f)
        p.tick(500)
        assertEquals(PressClassifier.Outcome.LONG,p.up(600,0f,0f))
        assertEquals(PressClassifier.Outcome.NONE,p.up(601,0f,0f))
    }
    @Test fun cancellationNeverCommitsEvenAfterTimer() {
        val p=RemoteRailPress(12f)
        p.down(0,0f,0f)
        p.tick(500)
        p.cancel(550,0f,0f)
        assertEquals(PressClassifier.Outcome.NONE,p.up(600,0f,0f))
        p.down(1000,0f,0f)
        p.cancel(1100,0f,0f)
        assertEquals(PressClassifier.Outcome.NONE,p.up(1200,0f,0f))
    }
    @Test fun onlyExplicitOrdinaryFilterTapCanRecover() {
        val p=RemoteRailPress(12f)
        p.down(0,0f,0f)
        assertEquals(PressClassifier.Outcome.TAP,p.cancel(50,0f,0f,true))
        p.down(1000,0f,0f)
        p.tick(1500)
        assertEquals(PressClassifier.Outcome.NONE,p.cancel(1550,0f,0f,true))
    }
    @Test fun tapAndSlop() {
        val p=RemoteRailPress(12f)
        p.down(0,0f,0f)
        assertEquals(PressClassifier.Outcome.TAP,p.up(100,0f,0f))
        p.down(1000,0f,0f)
        p.tick(1500)
        assertEquals(PressClassifier.Outcome.NONE,p.up(1600,20f,0f))
    }
}
