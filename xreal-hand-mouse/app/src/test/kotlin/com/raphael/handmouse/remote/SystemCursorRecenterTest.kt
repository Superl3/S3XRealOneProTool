package com.raphael.handmouse.remote

import org.junit.Assert.assertNull
import org.junit.Test

class SystemCursorRecenterTest {
    @Test fun measuredGainConvergesWithoutBouncingOffDisplayEdges() {
        val recenter = SystemCursorRecenter(1920, 1080)
        val first = recenter.next(1919f, 1079f)!!
        val x = 1919f + first.first * 6f
        val y = 1079f + first.second * 6f
        val second = recenter.next(x, y)!!

        assertNull(recenter.next(x + second.first * 6f, y + second.second * 6f))
    }

    @Test fun gainIsLearnedWhenTheCursorHasNoAcceleration() {
        val recenter = SystemCursorRecenter(1920, 1080)
        val first = recenter.next(0f, 0f)!!
        val second = recenter.next(first.first, first.second)!!

        assertNull(recenter.next(first.first + second.first, first.second + second.second))
    }
}
