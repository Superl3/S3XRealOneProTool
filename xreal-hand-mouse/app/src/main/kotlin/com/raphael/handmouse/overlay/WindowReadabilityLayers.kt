package com.raphael.handmouse.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/** Draw only in existing overlay coordinates. No screen capture and no new display/window. */
internal class ScopedDimView(context: Context): View(context) {
    var exclusions: List<Rect> = emptyList()
        set(value) { if(field!=value) { field=value; invalidate() } }
    override fun onDraw(canvas: Canvas) {
        val at=IntArray(2)
        getLocationOnScreen(at)
        val save=canvas.save()
        for (r in exclusions) canvas.clipOutRect(r.left-at[0],r.top-at[1],r.right-at[0],r.bottom-at[1])
        canvas.drawColor(Color.BLACK)
        canvas.restoreToCount(save)
    }
}
internal class ScopedLiftView(context: Context): View(context) {
    private val paint=Paint()
    private var regions: List<Rect> = emptyList()
    private var strength=0f
    fun set(rects: List<Rect>,alpha: Float) {
        val a=alpha.coerceIn(0f,0.10f)
        if(regions==rects && strength==a) return
        regions=rects
        strength=a
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        if(strength<=0f || regions.isEmpty()) return
        val at=IntArray(2)
        getLocationOnScreen(at)
        paint.color=Color.argb((strength*255+0.5f).toInt(),255,255,255)
        for(r in regions) canvas.drawRect((r.left-at[0]).toFloat(),(r.top-at[1]).toFloat(),
            (r.right-at[0]).toFloat(),(r.bottom-at[1]).toFloat(),paint)
    }
}
