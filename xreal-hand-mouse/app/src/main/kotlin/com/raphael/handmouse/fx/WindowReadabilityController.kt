package com.raphael.handmouse.fx

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import com.raphael.handmouse.overlay.CursorOverlay
import com.raphael.handmouse.overlay.DisplaySelection
import com.raphael.handmouse.remote.DexTasks
import com.raphael.handmouse.util.PREFS_FILE_NAME
import android.content.Context

/** Only runs while a local preset is explicitly enabled and the verified Aura DeX is selected.
 * Require two identical geometry snapshots before applying; invalidate on mutations, detach,
 * or changed/ambiguous geometry. Polling avoids changing accessibility event subscriptions.
 * An external window move can still take one polling interval to be detected. */
internal class WindowReadabilityController(
    private val service: AccessibilityService,
    private val overlay: CursorOverlay,
    private val context: ()->Pair<DisplaySelection,DexTasks.Bounds>?,
    private val busy: ()->Boolean,
) {
    private val handler=Handler(Looper.getMainLooper())
    private val prefs=service.getSharedPreferences(PREFS_FILE_NAME,Context.MODE_PRIVATE)
    private data class Sample(val selection: DisplaySelection,val work: DexTasks.Bounds,
                              val regions: List<DexTasks.Bounds>)
    private var prior: Sample?=null
    private var running=false
    private var activeKey: Triple<DisplaySelection,String?,String?>?=null
    private val tick=object: Runnable {
        override fun run() {
            if(!running) return
            try { sample() } catch(e: Exception) {
                Log.w("DexReadability","Window region unavailable",e)
                clear()
            }
            if(running) handler.postDelayed(this,350L)
        }
    }

    fun refresh() {
        val preset=prefs.getString(WindowReadabilityPolicy.PRESET_KEY,"off")
        val selection=context()?.first
        if(WindowReadabilityPolicy.Preset.read(preset)==WindowReadabilityPolicy.Preset.OFF || selection==null) {
            stop(); return
        }
        val key=Triple(selection,preset,prefs.getString(WindowReadabilityPolicy.SCOPE_KEY,"all"))
        if(running && activeKey==key) return
        stop()
        activeKey=key
        running=true
        handler.post(tick)
    }

    fun stop() {
        running=false
        activeKey=null
        handler.removeCallbacks(tick)
        clear()
    }

    fun clear() { prior=null; overlay.setWindowReadability(emptyList(),0f,false) }

    private fun sample() {
        val preset=WindowReadabilityPolicy.Preset.read(prefs.getString(WindowReadabilityPolicy.PRESET_KEY,"off"))
        val ctx=context()
        if(preset==WindowReadabilityPolicy.Preset.OFF || ctx==null || busy()) { clear(); return }
        val (selection,work)=ctx
        if(android.os.Build.VERSION.SDK_INT>=34) service.clearCache()
        val windows=service.windowsOnAllDisplays.get(selection.displayId).orEmpty()
        val layers=windows.mapNotNull { w ->
            val r=Rect().also { w.getBoundsInScreen(it) }
            if(r.isEmpty) return@mapNotNull null
            val pkg=runCatching { w.root?.packageName?.toString() }.getOrNull()
            // The non-touchable Eye Tools overlay itself is not an occluder. Unknown overlays
            // are NOT skipped. Everything else above a target is a potential occluder.
            if(w.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && pkg==service.packageName)
                return@mapNotNull null
            val bounds=DexTasks.Bounds(r.left,r.top,r.right,r.bottom)
            val app=w.type==AccessibilityWindowInfo.TYPE_APPLICATION && w.parent==null &&
                pkg!=null && pkg!=service.packageName && pkg!="com.android.systemui" && !DexTasks.isLauncher(pkg)
            val rects=if(app && WindowReadabilityPolicy.eligible(bounds,work)) {
                val region=Region()
                w.getRegionInScreen(region)
                val it=RegionIterator(region)
                val part=Rect()
                buildList { while(it.next(part)) add(DexTasks.Bounds(part.left,part.top,part.right,part.bottom)) }
            } else emptyList()
            WindowReadabilityPolicy.Layer(w.id,w.layer,bounds,rects,app,w.isActive || w.isFocused)
        }
        val regions=WindowReadabilityPolicy.regions(work,layers,
            prefs.getString(WindowReadabilityPolicy.SCOPE_KEY,"all")=="focused")
        val current=Sample(selection,work,regions)
        if(current!=prior || regions.isEmpty()) {
            overlay.setWindowReadability(emptyList(),0f,false)
            prior=current
            return
        }
        overlay.setWindowReadability(regions.map { Rect(it.left,it.top,it.right,it.bottom) },preset.lift,preset.bypassDim)
    }
}
