package com.raphael.handmouse

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.button.MaterialButton

class ShizukuSetupPreference(context:Context, attrs:AttributeSet?):Preference(context,attrs) {
    private var state=ShizukuSetupState.UNKNOWN
    private var installed=false
    private var pending=false
    internal var primaryAction:()->Unit={}
    internal var managerAction:()->Unit={}
    init { layoutResource=R.layout.preference_shizuku_setup; isPersistent=false; isSelectable=false }
    internal fun update(next:ShizukuSetupState,manager:Boolean,requestPending:Boolean) {
        if(state==next && installed==manager && pending==requestPending)return
        state=next;installed=manager;pending=requestPending;notifyChanged()
    }
    override fun onBindViewHolder(holder:PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val status=holder.findViewById(R.id.shizukuStatus) as TextView
        val dot=holder.findViewById(R.id.shizukuDot)
        val primary=holder.findViewById(R.id.shizukuPrimary) as MaterialButton
        val secondary=holder.findViewById(R.id.shizukuManager) as MaterialButton
        status.setText(if(pending)R.string.shizuku_requesting else when(state){
            ShizukuSetupState.MISSING -> R.string.shizuku_missing
            ShizukuSetupState.STOPPED -> R.string.shizuku_stopped
            ShizukuSetupState.UNSUPPORTED -> R.string.shizuku_old
            ShizukuSetupState.NEEDS_PERMISSION -> R.string.shizuku_permission_needed
            ShizukuSetupState.DENIED -> R.string.shizuku_denied
            ShizukuSetupState.READY -> R.string.shizuku_ready
            ShizukuSetupState.UNKNOWN -> R.string.shizuku_unknown
        })
        val color=when {
            state==ShizukuSetupState.READY && !pending -> R.color.hm_accent
            state==ShizukuSetupState.MISSING || state==ShizukuSetupState.UNKNOWN -> R.color.hm_text_secondary
            else -> R.color.hm_warning
        }
        dot.backgroundTintList=ColorStateList.valueOf(ContextCompat.getColor(context,color))
        val action=ShizukuSetupPolicy.action(state)
        primary.setText(when(action) {
            ShizukuSetupAction.REQUEST_PERMISSION -> R.string.shizuku_request_permission
            ShizukuSetupAction.REFRESH -> R.string.shizuku_refresh
            ShizukuSetupAction.OPEN_MANAGER -> if(installed)R.string.shizuku_open_manager else R.string.shizuku_install
        })
        primary.isEnabled=!pending
        primary.setOnClickListener { primaryAction() }
        secondary.visibility=if(installed && action!=ShizukuSetupAction.OPEN_MANAGER)View.VISIBLE else View.GONE
        secondary.setOnClickListener { managerAction() }
    }
}
