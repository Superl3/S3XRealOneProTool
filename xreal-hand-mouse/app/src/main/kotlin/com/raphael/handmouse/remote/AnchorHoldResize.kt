package com.raphael.handmouse.remote

import kotlin.math.roundToInt

/** Bounded acceleration, independent of RPC latency. Only latest intent is sampled after
 * a verified transaction; callers never queue repeated writes. */
internal object AnchorHoldResize {
    const val DELAY_MS=400L
    const val TICK_MS=100L
    fun percent(heldMs:Long):Double {
        val seconds=((heldMs-DELAY_MS).coerceAtLeast(0))/1000.0
        // Integral of a piecewise increasing rate (3 -> 10 -> 26% per second).
        val a=seconds.coerceAtMost(0.6)
        val b=(seconds-0.6).coerceIn(0.0,1.0)
        val c=(seconds-1.6).coerceAtLeast(0.0)
        return (3*a+7*a*a/1.2+10*b+8*b*b+26*c).coerceAtMost(100.0)
    }
    fun target(w:DexTasks.Bounds,start:AnchorPlacement.Pixels,axis:AnchorQuickEditor.Axis,
               direction:Int,heldMs:Long):AnchorPlacement.Pixels {
        require(direction==1 || direction==-1)
        val amount=percent(heldMs)*direction/100
        val anchor=if(start.anchor==AnchorPlacement.Anchor.FULL) AnchorPlacement.Anchor.CENTER else start.anchor
        val locked=start.aspect!=AnchorPlacement.Aspect.FREE
        val width=(start.width+if(axis==AnchorQuickEditor.Axis.HEIGHT && !locked) 0.0 else w.width*amount)
            .roundToInt().coerceIn(1,w.width)
        val height=(start.height+if(axis==AnchorQuickEditor.Axis.WIDTH || locked) 0.0 else w.height*amount)
            .roundToInt().coerceIn(1,w.height)
        val requested=AnchorPlacement.Pixels(anchor,width,height,start.aspect)
        val actual=AnchorPlacement.bounds(w,requested)
        return requested.copy(width=actual.width,height=actual.height)
    }
}
