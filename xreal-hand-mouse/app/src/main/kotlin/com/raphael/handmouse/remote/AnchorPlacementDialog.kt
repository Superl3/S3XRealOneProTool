package com.raphael.handmouse.remote

import android.content.Context
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.raphael.handmouse.R

/** The 3x3 points are anchors, not nine competing tiles. Width and height are independent. */
internal object AnchorPlacementDialog {
    fun show(context: Context, apply: (AnchorPlacement.Spec) -> Unit) {
        val prefs=context.getSharedPreferences("dex_anchor_placement",Context.MODE_PRIVATE)
        var anchor=runCatching { AnchorPlacement.Anchor.valueOf(prefs.getString("anchor","CENTER")!!) }
            .getOrDefault(AnchorPlacement.Anchor.CENTER)
        var width=prefs.getInt("width",60).coerceIn(1,100)
        var height=prefs.getInt("height",60).coerceIn(1,100)
        val body=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        val dp=(16*context.resources.displayMetrics.density).toInt()
        body.setPadding(dp,0,dp,0)
        val buttons=mutableMapOf<AnchorPlacement.Anchor,Button>()
        fun refresh() {
            buttons.forEach { (key,b) -> b.isSelected=key==anchor; b.alpha=if(key==anchor) 1f else .55f }
        }
        val labels=intArrayOf(R.string.anchor_tl,R.string.anchor_t,R.string.anchor_tr,
            R.string.anchor_l,R.string.anchor_c,R.string.anchor_r,
            R.string.anchor_bl,R.string.anchor_b,R.string.anchor_br)
        AnchorPlacement.Anchor.entries.take(9).chunked(3).forEachIndexed { row, anchors ->
            body.addView(LinearLayout(context).apply {
                anchors.forEachIndexed { col,key ->
                    val b=Button(context).apply {
                        text=context.getString(labels[row*3+col])
                        setOnClickListener { anchor=key; refresh() }
                    }
                    buttons[key]=b
                    addView(b,LinearLayout.LayoutParams(0,-2,1f))
                }
            })
        }
        body.addView(Button(context).apply {
            setText(R.string.anchor_full)
            buttons[AnchorPlacement.Anchor.FULL]=this
            setOnClickListener { anchor=AnchorPlacement.Anchor.FULL; refresh() }
        })
        fun slider(label: Int, start: Int, changed: (Int)->Unit) {
            val caption=TextView(context)
            fun update(v:Int) { caption.text=context.getString(label,v) }
            update(start); body.addView(caption)
            body.addView(SeekBar(context).apply {
                max=99; progress=start-1
                setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar:SeekBar, value:Int, user:Boolean) {
                        update(value+1); changed(value+1)
                    }
                    override fun onStartTrackingTouch(bar:SeekBar)=Unit
                    override fun onStopTrackingTouch(bar:SeekBar)=Unit
                })
            })
        }
        slider(R.string.anchor_width,width) { width=it }
        slider(R.string.anchor_height,height) { height=it }
        val aspect=CheckBox(context).apply {
            setText(R.string.anchor_aspect)
            isChecked=prefs.getBoolean("aspect",true)
        }
        body.addView(aspect)
        body.addView(TextView(context).apply { setText(R.string.anchor_hint) })
        refresh()
        AlertDialog.Builder(context).setTitle(R.string.anchor_title).setView(body)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.anchor_apply) { _,_ ->
                prefs.edit().putString("anchor",anchor.name).putInt("width",width)
                    .putInt("height",height).putBoolean("aspect",aspect.isChecked).apply()
                apply(AnchorPlacement.Spec(anchor,width,height,aspect.isChecked))
            }.show()
    }
}
