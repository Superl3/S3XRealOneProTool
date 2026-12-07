package com.raphael.handmouse.remote

/** Generic A/B slots are independent of application identity. Last-position memory is separate. */
internal object AnchorAutoPolicy {
    enum class Mode { OFF, LAST, SLOTS }
    data class Config(val mode:Mode=Mode.OFF,val profile:AnchorQuickPolicy.Profile=AnchorQuickPolicy.Profile.FLAT,
                      val followHardware:Boolean=false) {
        fun effective(detected:AnchorQuickPolicy.Profile?)=if(followHardware) detected else profile
    }
    fun inside(b:DexTasks.Bounds,w:DexTasks.Bounds)=b.width>0 && b.height>0 &&
        b.left>=w.left && b.top>=w.top && b.right<=w.right && b.bottom<=w.bottom
    fun overlaps(a:DexTasks.Bounds,b:DexTasks.Bounds)=
        a.left<b.right && b.left<a.right && a.top<b.bottom && b.top<a.bottom
    fun pkg(t:DexTasks.Task)=t.component.substringBefore('/')
    fun unique(w:AnchorWorkspace,t:DexTasks.Task)=w.observed.count { pkg(it)==pkg(t) }==1
    private fun slot(w:AnchorWorkspace,s:AnchorPlacement.Spec?)=
        s?.let { runCatching { AnchorPlacement.bounds(w.work,it) }.getOrNull() }
            ?.takeIf { inside(it,w.work) }
    private fun slots(w:AnchorWorkspace,s:List<AnchorPlacement.Spec?>):List<DexTasks.Bounds>? {
        if(s.size!=2) return null
        val a=slot(w,s[0])
        val b=slot(w,s[1])
        if(a!=null && b!=null && overlaps(a,b)) return null
        return listOfNotNull(a,b)
    }
    fun newTask(w:AnchorWorkspace,t:DexTasks.Task,config:Config,s:List<AnchorPlacement.Spec?>,
                last:DexTasks.Bounds?):AnchorWorkspace.Action? {
        if(t !in w.tasks || w.tasks.size !in 1..2 || !unique(w,t)) return null
        val others=w.tasks.filter { it.id!=t.id }
        fun free(b:DexTasks.Bounds)=inside(b,w.work) && others.none { overlaps(it.bounds,b) }
        return when(config.mode) {
            Mode.OFF -> null
            Mode.LAST -> last?.takeIf(::free)?.let { AnchorWorkspace.Action.PlaceBounds(t.id,it) }
            Mode.SLOTS -> {
                val available=slots(w,s) ?: return null
                val to=available.firstOrNull(::free) ?: return null
                val spec=s.firstOrNull { slot(w,it)==to } ?: return null
                AnchorWorkspace.Action.Place(t.id,spec)
            }
        }
    }
    fun arrange(w:AnchorWorkspace,s:List<AnchorPlacement.Spec?>):ManualZonePlan.Plan? {
        if(w.tasks.size !in 1..2 || s.size!=2) return null
        val a=slot(w,s[0]) ?: return null
        if(w.tasks.size==1) return ManualZonePlan.Plan(listOf(ManualZonePlan.Move(w.tasks.single(),a)),"ANCHOR_AB")
        val b=slot(w,s[1]) ?: return null
        if(overlaps(a,b)) return null
        val (x,y)=w.tasks
        fun cost(t:DexTasks.Task,d:DexTasks.Bounds)=
            kotlin.math.abs(t.bounds.left.toLong()-d.left)+kotlin.math.abs(t.bounds.top.toLong()-d.top)
        val normal=cost(x,a)+cost(y,b)<=cost(x,b)+cost(y,a)
        return ManualZonePlan.Plan(listOf(ManualZonePlan.Move(x,if(normal)a else b),
            ManualZonePlan.Move(y,if(normal)b else a)),"ANCHOR_AB")
    }

    /** Exact bounds in a relative 10000-unit coordinate system, including non-anchor positions.
     * Persist neither display ID nor task ID. Scope is the user's explicitly selected profile. */
    data class Relative(val l:Int,val t:Int,val r:Int,val b:Int) {
        init { require(l in 0..9999 && t in 0..9999 && r in 1..10000 && b in 1..10000 && r>l && b>t) }
        fun bounds(w:DexTasks.Bounds):DexTasks.Bounds? {
            if(w.width<=0 || w.height<=0) return null
            fun px(v:Int,n:Int)=((v.toLong()*n+5000)/10000).toInt()
            return DexTasks.Bounds(w.left+px(l,w.width),w.top+px(t,w.height),
                w.left+px(r,w.width),w.top+px(b,w.height)).takeIf { inside(it,w) }
        }
        fun encode()="$l,$t,$r,$b"
        companion object {
            fun from(w:DexTasks.Bounds,b:DexTasks.Bounds):Relative? {
                if(!inside(b,w)) return null
                fun rel(v:Int,n:Int)=((v.toLong()*10000+n/2)/n).toInt()
                return runCatching { Relative(rel(b.left-w.left,w.width),rel(b.top-w.top,w.height),
                    rel(b.right-w.left,w.width),rel(b.bottom-w.top,w.height)) }.getOrNull()
            }
            fun decode(raw:String?):Relative?=runCatching {
                val v=raw!!.split(',').map(String::toInt)
                require(v.size==4)
                Relative(v[0],v[1],v[2],v[3])
            }.getOrNull()
        }
    }
}

/** Two stable complete observations; never act on initial census, existing hidden task visibility,
 * ID-reused component changes, incomplete dumps or geometry changes. One attempt per new task. */
internal class AnchorAutoTracker {
    private data class Scope(val target:DexDisplayTuner.Target,val work:DexTasks.Bounds,val density:Int)
    private var scope:Scope?=null
    private var previous:Map<Int,DexTasks.Task>?=null
    private val pending=mutableMapOf<Int,String>()
    private val blocked=mutableMapOf<Int,String>()
    data class Observation(val stable:List<DexTasks.Task>,val candidates:List<DexTasks.Task>)
    fun reset(){scope=null;previous=null;pending.clear();blocked.clear()}
    fun observe(w:AnchorWorkspace):Observation {
        val next=Scope(w.target,w.work,w.density)
        if(w.observed.distinctBy { it.id }.size!=w.observed.size || w.tasks.any { it !in w.observed }) {
            reset();return Observation(emptyList(),emptyList())
        }
        if(scope!=next){reset();scope=next}
        val now=w.observed.associateBy { it.id }
        val old=previous
        previous=now
        if(old==null)return Observation(emptyList(),emptyList())
        pending.entries.removeAll { (id,c)->now[id]?.component!=c }
        blocked.entries.removeAll { (id,c)->now[id]?.component!=c }
        now.values.filter { it.id !in old }.forEach { pending[it.id]=it.component }
        val stable=w.tasks.filter { old[it.id]==it }
        // Even an ambiguous candidate is consumed once and rejected by policy. Do not
        // leave it pending until a sibling closes long after the launch.
        return Observation(stable.filter { it.id !in pending && it.id !in blocked && AnchorAutoPolicy.unique(w,it) },
            stable.filter { pending[it.id]==it.component })
    }
    fun consume(t:DexTasks.Task,preserveMemory:Boolean) {
        pending.remove(t.id)
        if(preserveMemory) blocked[t.id]=t.component
    }
}

/** One-level exact undo, valid only on the same verified task and display geometry.
 * Repeated steps of one held gesture share the original before-image. */
internal class AnchorUndoHistory {
    private data class Scope(val target:DexDisplayTuner.Target,val work:DexTasks.Bounds,val density:Int)
    private data class Entry(val before:DexTasks.Bounds,val after:DexTasks.Task,val group:Any?)
    private var scope:Scope?=null
    private val entries=mutableMapOf<Int,Entry>()
    fun clear(){scope=null;entries.clear()}
    private fun sync(w:AnchorWorkspace){
        val next=Scope(w.target,w.work,w.density)
        if(scope!=next){clear();scope=next}
        entries.entries.removeAll { (id,e)->w.tasks.singleOrNull { it.id==id }!=e.after }
    }
    fun undo(w:AnchorWorkspace,id:Int):AnchorWorkspace.Action.Restore? {
        sync(w)
        return entries[id]?.let { AnchorWorkspace.Action.Restore(id,it.before) }
    }
    fun record(w:AnchorWorkspace,after:AnchorWorkspace,plan:ManualZonePlan.Plan,action:AnchorWorkspace.Action,group:Any?){
        sync(w)
        for(m in plan.moves){
            val actual=after.tasks.singleOrNull { it.id==m.task.id && it.component==m.task.component } ?: continue
            if(action is AnchorWorkspace.Action.Restore){entries.remove(m.task.id);continue}
            if(actual.bounds==m.task.bounds || !AnchorAutoPolicy.inside(m.task.bounds,w.work))continue
            val prior=entries[m.task.id]?.takeIf { group!=null && it.group===group }
            entries[m.task.id]=Entry(prior?.before ?: m.task.bounds,actual,group)
        }
        sync(after)
    }
}
