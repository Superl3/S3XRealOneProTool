package com.raphael.handmouse.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/** Draw only verified visible caption rectangles in the existing non-touchable DeX overlay.
 * Above local lift so an opaque black caption remains black. Never intercepts caption controls. */
internal class ScopedCaptionMaskView(context: Context): View(context) {
    private val paint=Paint()
    private var regions=emptyList<Rect>()
    private var strength=0f
    fun set(rects: List<Rect>,alpha: Float) {
        val a=alpha.coerceIn(0f,1f)
        if(regions==rects && strength==a) return
        regions=rects.map { Rect(it) }; strength=a; invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        if(strength<=0f || regions.isEmpty()) return
        val at=IntArray(2)
        getLocationOnScreen(at)
        paint.color=Color.argb((strength*255+0.5f).toInt(),0,0,0)
        for(r in regions) canvas.drawRect((r.left-at[0]).toFloat(),(r.top-at[1]).toFloat(),
            (r.right-at[0]).toFloat(),(r.bottom-at[1]).toFloat(),paint)
    }
}
