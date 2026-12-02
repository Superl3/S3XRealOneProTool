package com.raphael.handmouse.remote

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.raphael.handmouse.overlay.CursorOverlay
import com.raphael.handmouse.overlay.DisplaySelection
import com.raphael.handmouse.util.PREFS_FILE_NAME

/** Opt-in read-only sampling. One bounded query in flight, no input or task changes.
 * Clear on uncertainty, mutations and detach; a manually moved window may leave a stale mask
 * until the next sample. Geometry cannot prove optical occlusion. */
internal class CaptionMaskController(
    context: Context, private val overlay: CursorOverlay,
    private val selection: ()->DisplaySelection?,
    private val busy: ()->Boolean,
    private val bridge: ()->RemoteShellBridge,
    private val getLayers: (Int,List<DexTasks.Task>)->Map<Int,Int>,
    private val getBlockers: (Int,List<DexTasks.Task>,Map<Int,Int>,List<SystemCursorQuery.Frame>)->List<DexTasks.Bounds>?,
) {
    private val prefs=context.getSharedPreferences(PREFS_FILE_NAME,Context.MODE_PRIVATE)
    private val ownPackage=context.packageName
    private val handler=Handler(Looper.getMainLooper())
    private var active: DisplaySelection?=null
    private val query=CaptionQueryLease()
    private var prior: List<DexTasks.Bounds>?=null
    private var strength=0f
    private val tick=Runnable { sample() }
    private val expire=Runnable { clear() }

    fun clear() { query.invalidate(); prior=null; handler.removeCallbacks(expire); overlay.setCaptionMask(emptyList(),0f) }
    fun stop() { active=null; handler.removeCallbacks(tick); clear() }
    fun refresh() {
        val s=selection()
        val alpha=CaptionMaskPolicy.alpha(prefs.getString(CaptionMaskPolicy.KEY,"off"))
        if(s==null || alpha==0f) { stop(); return }
        if(active==s && strength==alpha) return
        stop(); active=s; strength=alpha
        handler.post(tick)
    }
    private fun later() { handler.removeCallbacks(tick); if(active!=null) handler.postDelayed(tick,1500L) }
    private fun sample() {
        val s=active ?: return
        if(selection()!=s) { refresh(); return }
        if(busy()) { clear(); later(); return }
        val b=bridge()
        if(!b.permissionGranted) { clear(); later(); return }
        val ticket=query.begin(b) ?: run { later(); return }
        handler.postDelayed({
            if(query.isCurrent(ticket) && ticket.valid) { clear(); later() }
        },5000L)
        b.runCommandIf(CaptionMaskPolicy.COMMAND,
            { ticket.valid && active==s && selection()==s && !busy() && b.permissionGranted }) callback@ { code,output ->
            if(!query.finish(ticket)) { later(); return@callback }
            try {
                if(code!=0 || selection()!=s || busy() || !b.permissionGranted) { clear(); return@callback }
                val parts=output.split(CaptionMaskPolicy.MARKER,limit=2)
                if(parts.size!=2) { clear(); return@callback }
                val report=DexTasks.snapshot(parts[0])
                if(!report.completeFor(s.displayId)) { clear(); return@callback }
                val tasks=report.tasks.filter { t ->
                    val p=t.component.substringBefore('/')
                    t.displayId==s.displayId && t.visible && t.bounds.width>0 && t.bounds.height>0 &&
                        '/' in t.component && p!=ownPackage && p!="com.android.systemui" && !DexTasks.isLauncher(p)
                }
                val frames=CaptionMaskPolicy.frames(parts[1],s.displayId)
                val layers=getLayers(s.displayId,tasks)
                val blockers=getBlockers(s.displayId,tasks,layers,frames)
                if(blockers==null) { clear(); return@callback }
                val regions=CaptionMaskPolicy.regions(DexTasks.Bounds(0,0,s.width,s.height),tasks,frames,layers,blockers)
                if(regions!=prior) {
                    overlay.setCaptionMask(emptyList(),0f)
                    prior=regions
                } else {
                    overlay.setCaptionMask(regions.map { Rect(it.left,it.top,it.right,it.bottom) },strength)
                    handler.removeCallbacks(expire)
                    handler.postDelayed(expire,3500L)
                }
            } catch(e: Exception) {
                clear(); Log.w("DexCaptionMask","Caption geometry unavailable",e)
            } finally { later() }
        }
    }
}
