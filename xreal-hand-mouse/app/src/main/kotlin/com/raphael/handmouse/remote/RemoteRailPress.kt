package com.raphael.handmouse.remote

/** Commit only on a real lift. A cancelled gesture never becomes a close or FOV mutation. */
internal class RemoteRailPress(private val slop: Float) {
    private val press = PressClassifier(slop)
    private var armed = false
    private var startX = 0f
    private var startY = 0f
    private var moved = false
    val nextDeadlineMs get() = press.nextDeadlineMs
    fun down(at: Long,x: Float,y: Float) {
        armed = false; moved = false; startX = x; startY = y
        press.down(at,x,y)
    }
    fun move(x: Float,y: Float) {
        if (kotlin.math.abs(x-startX)+kotlin.math.abs(y-startY)>slop) moved = true
        press.move(x,y)
    }
    fun tick(at: Long) {
        if (press.tick(at)==PressClassifier.Outcome.LONG) armed = true
    }
    fun up(at: Long,x: Float,y: Float): PressClassifier.Outcome {
        move(x,y)
        val result = press.up(at)
        val hold = armed || result==PressClassifier.Outcome.LONG
        armed = false
        return if (moved) PressClassifier.Outcome.NONE
            else if (hold) PressClassifier.Outcome.LONG else result
    }
    fun cancel(at: Long,x: Float,y: Float) {
        press.cancel(at,x,y,false)
        armed = false
        moved = true
    }
}
