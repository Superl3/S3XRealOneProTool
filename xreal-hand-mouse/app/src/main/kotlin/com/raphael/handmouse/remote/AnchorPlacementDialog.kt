package com.raphael.handmouse.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.raphael.handmouse.R

/** Handset-only click picker. Current tasks and proposed bounds are different visual states.
 * No drag, swipe, long press, automatic mode switch or automatic preset application. */
internal object AnchorPlacementDialog {
    fun show(context: Context, initial: AnchorWorkspace,
             apply: (AnchorWorkspace,AnchorWorkspace.Action,(String,AnchorWorkspace?)->Unit)->Boolean): AlertDialog {
        val korean=context.resources.configuration.locales[0].language=="ko"
        fun tr(ko:String,en:String)=if(korean) ko else en
        fun dp(n:Int)=(n*context.resources.displayMetrics.density+.5f).toInt()
        var workspace:AnchorWorkspace?=initial
        var selected=initial.preferredTaskId ?: initial.tasks.singleOrNull()?.id
        var profile=AnchorQuickPolicy.Profile.FLAT
        var slot=0
        var busy=false
        fun load():AnchorPlacement.Spec =
            AnchorPresetStore.read(context,profile,slot) ?: AnchorQuickPolicy.defaultSpec
        var spec=load()
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; setPadding(dp(12),0,dp(12),dp(12)) }
        val status=TextView(context).apply { text=tr("실제 DeX 창을 선택하세요. 흰 윤곽: 현재, 파란 윤곽: 요청.",
            "Choose a real DeX task. White outline: current, blue outline: requested.") }
        body.addView(status)
        body.addView(TextView(context).apply {
            text=tr("앱별 좌우 음향: 제어 백엔드 미확인 · 비활성","Per-app stereo: backend unverified · disabled")
        })
        val taskRow=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        body.addView(taskRow)
        val preview=AnchorPreview(context)
        body.addView(preview,LinearLayout.LayoutParams(-1,dp(96)))
        val actual=TextView(context)
        body.addView(actual)
        body.addView(TextView(context).apply {
            text=tr("저장 프로필 (수동 선택 · 하드웨어 모드 변경 없음)","Saved profile (manual selection; does not change hardware mode)")
        })
        val profileButtons=mutableMapOf<AnchorQuickPolicy.Profile,Button>()
        val slotButtons=mutableMapOf<Int,Button>()
        val anchors=mutableMapOf<AnchorPlacement.Anchor,Button>()
        val taskButtons=mutableMapOf<Int,Button>()
        val width=TextView(context)
        val height=TextView(context)
        val aspects=mutableMapOf<AnchorPlacement.Aspect,Button>()
        val applyButton=Button(context).apply { text=tr("선택 창에 적용","Apply to selected window"); minHeight=dp(48) }
        val swapButton=Button(context).apply { text=tr("두 창 위치 교환","Swap two windows"); minHeight=dp(48) }
        val widthButtons=mutableListOf<Button>()
        val heightButtons=mutableListOf<Button>()
        fun row()=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL; body.addView(this) }
        fun button(row:LinearLayout,label:String,action:()->Unit):Button=Button(context).apply {
            text=label; minHeight=dp(48)
            setOnClickListener { action() }
            row.addView(this,LinearLayout.LayoutParams(0,-2,1f))
        }
        fun mark(b:Button,active:Boolean) { b.isSelected=active; b.alpha=if(active) 1f else .67f }
        fun refresh() {
            val w=workspace
            val task=w?.tasks?.singleOrNull { it.id==selected }
            val proposed=w?.let { runCatching { AnchorPlacement.bounds(it.work,spec) }.getOrNull() }
            taskButtons.forEach { (id,b) -> mark(b,id==selected); b.isEnabled=!busy && w!=null }
            profileButtons.forEach { (id,b) -> mark(b,id==profile); b.isEnabled=!busy }
            slotButtons.forEach { (id,b) -> mark(b,id==slot); b.isEnabled=!busy }
            anchors.forEach { (id,b) -> mark(b,id==spec.anchor); b.isEnabled=!busy }
            val locked=spec.aspect!=AnchorPlacement.Aspect.FREE
            val actualWidthPercent=if(w!=null && proposed!=null) (100L*proposed.width+w.work.width/2)/w.work.width else null
            width.text=context.getString(R.string.anchor_width,spec.widthPercent)+
                if(locked && actualWidthPercent!=null) tr(" · 실제 폭 "," · fitted width ")+actualWidthPercent+"%" else ""
            height.text=if(locked) tr("높이: 비율에 맞춰 자동 조정","Height: automatic with ratio")+
                if(spec.legacyPortrait) tr(" · 기존 가로 폭 유지"," · legacy width preserved")
                else if(spec.legacyBox) tr(" · 기존 프리셋 유지"," · legacy preset preserved") else ""
                else context.getString(R.string.anchor_height,spec.heightPercent)
            val adjustable=!busy && spec.anchor!=AnchorPlacement.Anchor.FULL
            widthButtons.forEach { it.isEnabled=adjustable }
            heightButtons.forEach { it.isEnabled=adjustable && !locked }
            aspects.forEach { (id,b) -> mark(b,id==spec.aspect); b.isEnabled=adjustable }
            applyButton.isEnabled=!busy && task!=null && proposed!=null
            swapButton.isEnabled=!busy && w?.plan(AnchorWorkspace.Action.Swap)!=null
            preview.show(w,selected,proposed?.takeIf { task!=null })
            fun size(b:DexTasks.Bounds?)=b?.let { "${it.width}×${it.height} @ ${it.left},${it.top}" } ?: "—"
            actual.text=tr("현재: ","Current: ")+size(task?.bounds)+"\n"+tr("요청: ","Requested: ")+size(proposed?.takeIf { task!=null })
        }
        initial.tasks.forEach { task ->
            val pkg=task.component.substringBefore('/')
            val label=runCatching {
                context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg,0)).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
            taskRow.addView(Button(context).apply {
                text="$label · #${task.id}"
                minHeight=dp(48)
                setOnClickListener { selected=task.id; refresh() }
                taskButtons[task.id]=this
            })
        }
        val profiles=row()
        val names=listOf("2D","UW","SBS")
        AnchorQuickPolicy.Profile.entries.forEachIndexed { i,id ->
            profileButtons[id]=button(profiles,names[i]) { profile=id; spec=load(); refresh() }
        }
        val slots=row()
        (0..1).forEach { i ->
            slotButtons[i]=button(slots,if(i==0) "A" else "B") { slot=i; spec=load(); refresh() }
        }
        val labels=intArrayOf(R.string.anchor_tl,R.string.anchor_t,R.string.anchor_tr,
            R.string.anchor_l,R.string.anchor_c,R.string.anchor_r,R.string.anchor_bl,R.string.anchor_b,R.string.anchor_br)
        AnchorPlacement.Anchor.entries.take(9).chunked(3).forEachIndexed { r,ids ->
            val line=row()
            ids.forEachIndexed { c,id ->
                anchors[id]=button(line,context.getString(labels[r*3+c])) { spec=spec.copy(anchor=id); refresh() }
            }
        }
        anchors[AnchorPlacement.Anchor.FULL]=button(row(),context.getString(R.string.anchor_full)) {
            spec=spec.copy(anchor=AnchorPlacement.Anchor.FULL); refresh()
        }
        fun sizeControl(caption:TextView, isWidth:Boolean) {
            body.addView(caption)
            val controls=if(isWidth) widthButtons else heightButtons
            val line=row()
            listOf(-5,-1,1,5).forEach { delta ->
                controls+=button(line,if(delta>0) "+$delta" else "$delta") {
                    // A relative click starts from fitted width, not an out-of-range request.
                    val base=if(isWidth && spec.aspect!=AnchorPlacement.Aspect.FREE)
                        AnchorPlacement.editBasis(initial.work,spec) else spec.copy(legacyBox=false,legacyPortrait=false)
                    spec=if(isWidth) base.copy(widthPercent=AnchorQuickPolicy.step(base.widthPercent,delta))
                         else base.copy(heightPercent=AnchorQuickPolicy.step(base.heightPercent,delta))
                    refresh()
                }
            }
            val common=row()
            listOf(10,25,50,75,100).forEach { value ->
                controls+=button(common,"$value%") {
                    spec=if(isWidth) spec.copy(widthPercent=value,legacyBox=false,legacyPortrait=false)
                         else spec.copy(heightPercent=value,legacyBox=false,legacyPortrait=false)
                    refresh()
                }
            }
        }
        sizeControl(width,true)
        sizeControl(height,false)
        val ratioRow=row()
        AnchorPlacement.Aspect.entries.forEach { ratio ->
            aspects[ratio]=button(ratioRow,if(ratio==AnchorPlacement.Aspect.FREE) tr("자유","Free") else ratio.label) {
                if(spec.aspect!=ratio)
                    spec=AnchorPlacement.editBasis(initial.work,spec).copy(aspect=ratio,legacyBox=false,legacyPortrait=false)
                refresh()
            }
        }
        val save=Button(context).apply {
            text=tr("현재 위치·크기 프리셋 저장","Save current placement preset")
            minHeight=dp(48)
            setOnClickListener {
                if(busy) return@setOnClickListener
                AnchorPresetStore.write(context,profile,slot,spec)
                status.text=tr("프리셋 저장됨 (창 변경 없음)","Preset saved; windows unchanged")
            }
        }
        body.addView(save)
        val footer=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; addView(applyButton); addView(swapButton) }
        val root=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            addView(ScrollView(context).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
            addView(footer)
        }
        val dialog=AlertDialog.Builder(context).setTitle(R.string.anchor_title).setView(root)
            .setNegativeButton(android.R.string.cancel,null).create()
        fun submit(action:AnchorWorkspace.Action) {
            val snapshot=workspace ?: return
            if(busy || snapshot.plan(action)==null) return
            busy=true; status.text=tr("실제 창 확인 중…","Verifying actual windows…"); refresh()
            val accepted=apply(snapshot,action) { message, verified ->
                if(!dialog.isShowing) return@apply
                busy=false; workspace=verified
                status.text=if(verified!=null) message else message+"\n"+tr("닫고 다시 열어 확인하세요.","Close and reopen to refresh.")
                refresh()
            }
            if(!accepted) {
                busy=false; workspace=null
                status.text=tr("대상 변경 또는 제어 중. 닫고 다시 열어 확인하세요.","Target changed or busy. Close and reopen to refresh.")
                refresh()
            }
        }
        applyButton.setOnClickListener { selected?.let { submit(AnchorWorkspace.Action.Place(it,spec)) } }
        swapButton.setOnClickListener { submit(AnchorWorkspace.Action.Swap) }
        refresh()
        dialog.show()
        // The footer stays available while the controls scroll on shorter handsets.
        dialog.window?.setLayout(-1, (context.resources.displayMetrics.heightPixels*.82f).toInt())
        return dialog
    }

    private class AnchorPreview(context:Context):View(context) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        private var snapshot:AnchorWorkspace?=null
        private var selected:Int?=null
        private var proposed:DexTasks.Bounds?=null
        fun show(w:AnchorWorkspace?,id:Int?,p:DexTasks.Bounds?) { snapshot=w; selected=id; proposed=p; invalidate() }
        override fun onDraw(canvas:Canvas) {
            super.onDraw(canvas)
            val w=snapshot ?: return
            if(w.work.width<=0 || w.work.height<=0 || width<=8 || height<=8) return
            val scale=minOf((width-8f)/w.work.width,(height-8f)/w.work.height)
            val x=(width-w.work.width*scale)/2
            val y=(height-w.work.height*scale)/2
            fun rect(b:DexTasks.Bounds)=RectF(x+(b.left-w.work.left)*scale,y+(b.top-w.work.top)*scale,
                x+(b.right-w.work.left)*scale,y+(b.bottom-w.work.top)*scale)
            paint.style=Paint.Style.FILL; paint.color=Color.rgb(29,32,38); canvas.drawRect(rect(w.work),paint)
            canvas.save(); canvas.clipRect(rect(w.work))
            w.tasks.forEach { task ->
                paint.style=Paint.Style.FILL; paint.color=Color.rgb(60,64,72); canvas.drawRect(rect(task.bounds),paint)
                paint.style=Paint.Style.STROKE; paint.strokeWidth=if(task.id==selected) 3f else 1f
                paint.color=Color.WHITE; canvas.drawRect(rect(task.bounds),paint)
            }
            proposed?.let { b ->
                paint.style=Paint.Style.STROKE; paint.strokeWidth=4f; paint.color=Color.rgb(90,170,255)
                canvas.drawRect(rect(b),paint)
            }
            canvas.restore()
        }
    }
}
