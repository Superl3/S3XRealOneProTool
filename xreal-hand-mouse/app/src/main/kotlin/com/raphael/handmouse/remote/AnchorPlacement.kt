package com.raphael.handmouse.remote

/** Anchors denote the invariant point on the real work area, not tiles or resize limits. */
internal object AnchorPlacement {
    enum class Anchor(val x: Int, val y: Int) {
        TOP_LEFT(0,0), TOP(1,0), TOP_RIGHT(2,0),
        LEFT(0,1), CENTER(1,1), RIGHT(2,1),
        BOTTOM_LEFT(0,2), BOTTOM(1,2), BOTTOM_RIGHT(2,2), FULL(1,1)
    }
    enum class Aspect(val w:Int,val h:Int,val label:String) {
        FREE(0,0,"Free"), LANDSCAPE(16,9,"16:9"), PORTRAIT(2,3,"2:3");
        companion object {
            fun stored(name:String?,legacyWide:Boolean):Aspect =
                entries.singleOrNull { it.name==name } ?: if(legacyWide) LANDSCAPE else FREE
        }
    }
    /** Percent of actual work-area width, not percent of each aspect's own maximum.
     * Legacy flags exist only for saved presets. Old 9:16 portrait presets preserve their
     * previously fitted horizontal coverage but use the new, shorter 2:3 aspect. */
    data class Spec(val anchor:Anchor,val widthPercent:Int,val heightPercent:Int,val aspect:Aspect,
                    val legacyBox:Boolean=false,val legacyPortrait:Boolean=false) {
        constructor(anchor:Anchor,widthPercent:Int,heightPercent:Int,wide16x9:Boolean):
            this(anchor,widthPercent,heightPercent,if(wide16x9) Aspect.LANDSCAPE else Aspect.FREE)
        init { require(widthPercent in 1..100 && heightPercent in 1..100) }
        val wide16x9 get()=aspect==Aspect.LANDSCAPE
    }
    data class Pixels(val anchor:Anchor,val width:Int,val height:Int,val aspect:Aspect=Aspect.FREE) {
        init { require(width>0 && height>0) }
    }
    fun pixels(work:DexTasks.Bounds,spec:Spec):Pixels {
        val w=(work.width.toLong()*spec.widthPercent/100).toInt().coerceAtLeast(1)
        val h=(work.height.toLong()*spec.heightPercent/100).toInt().coerceAtLeast(1)
        val ratio=spec.aspect
        if(spec.legacyPortrait && ratio==Aspect.PORTRAIT && spec.anchor!=Anchor.FULL) {
            // Before the ratio change, a stored width could have been capped by 9:16.
            // Preserve that effective width, not the newly available larger maximum.
            val oldHeight=if(spec.legacyBox) minOf(h,work.height) else work.height
            val oldUnits=minOf(w/9,oldHeight/16,work.width/9)
            require(oldUnits>0) { "Legacy portrait preset does not fit" }
            return Pixels(spec.anchor,oldUnits*9,oldUnits*16,ratio)
        }
        if(spec.legacyBox && ratio!=Aspect.FREE && spec.anchor!=Anchor.FULL) {
            val units=minOf(w/ratio.w,h/ratio.h)
            require(units>0) { "Legacy preset does not fit" }
            return Pixels(spec.anchor,units*ratio.w,units*ratio.h,ratio)
        }
        return Pixels(spec.anchor,w,h,ratio)
    }

    fun maxUnits(work:DexTasks.Bounds,aspect:Aspect):Int {
        require(aspect!=Aspect.FREE && work.width>0 && work.height>0)
        return minOf(work.width/aspect.w,work.height/aspect.h)
    }

    /** Normalize an old or clamped draft to its actual preview before editing it. */
    fun editBasis(work:DexTasks.Bounds,spec:Spec):Spec {
        if(spec.anchor==Anchor.FULL) return spec.copy(legacyBox=false,legacyPortrait=false)
        val b=runCatching { bounds(work,spec) }.getOrNull() ?: return spec.copy(legacyBox=false,legacyPortrait=false)
        fun percent(value:Int,span:Int)=((100L*value+span/2)/span).coerceIn(1,100).toInt()
        return Spec(spec.anchor,percent(b.width,work.width),percent(b.height,work.height),spec.aspect)
    }
    fun bounds(work:DexTasks.Bounds,spec:Spec):DexTasks.Bounds = bounds(work,pixels(work,spec))

    fun bounds(work:DexTasks.Bounds,spec:Pixels):DexTasks.Bounds {
        require(work.width>0 && work.height>0)
        if(spec.anchor==Anchor.FULL) return work
        var w=spec.width.coerceAtMost(work.width)
        var h=spec.height.coerceAtMost(work.height)
        if(spec.aspect!=Aspect.FREE) {
            // Horizontal occlusion is the size reference. Ignore the old rectangle's height
            // when changing ratio; reduce width only when the real workspace cannot fit the
            // derived height (or exact integral ratio requires rounding).
            val limit=maxUnits(work,spec.aspect)
            require(limit>0) { "Requested aspect does not fit" }
            val units=(w/spec.aspect.w).coerceIn(1,limit)
            w=spec.aspect.w*units; h=spec.aspect.h*units
        }
        val left=work.left+(work.width-w)*spec.anchor.x/2
        val top=work.top+(work.height-h)*spec.anchor.y/2
        return DexTasks.Bounds(left,top,left+w,top+h)
    }

    /** Preserve exact measured dimensions. Nearest anchor is inferred only for unknown windows. */
    fun fromBounds(work:DexTasks.Bounds,actual:DexTasks.Bounds):Pixels? {
        if(work.width<=0 || work.height<=0 || actual.width<=0 || actual.height<=0 ||
            actual.left<work.left || actual.top<work.top || actual.right>work.right || actual.bottom>work.bottom) return null
        if(actual==work) return Pixels(Anchor.FULL,actual.width,actual.height)
        fun axis(start:Int,span:Int,at:Int,size:Int):Int =
            listOf(1,0,2).minBy { k -> kotlin.math.abs(at.toLong()-start-(span-size).toLong()*k/2) }
        val x=axis(work.left,work.width,actual.left,actual.width)
        val y=axis(work.top,work.height,actual.top,actual.height)
        return Pixels(Anchor.entries.first { it!=Anchor.FULL && it.x==x && it.y==y },actual.width,actual.height)
    }
}
