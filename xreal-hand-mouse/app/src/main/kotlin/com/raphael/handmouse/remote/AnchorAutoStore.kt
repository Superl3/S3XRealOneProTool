package com.raphael.handmouse.remote

import android.content.Context

/** Local-only bounded per-package history. Generic A/B continues to use AnchorPresetStore. */
internal object AnchorAutoStore {
    private fun prefs(c:Context)=c.getSharedPreferences("dex_anchor_auto",Context.MODE_PRIVATE)
    fun config(c:Context):AnchorAutoPolicy.Config {
        val p=prefs(c)
        val mode=AnchorAutoPolicy.Mode.entries.singleOrNull { it.name==p.getString("mode",null) } ?: AnchorAutoPolicy.Mode.OFF
        val profile=AnchorQuickPolicy.Profile.entries.singleOrNull { it.name==p.getString("profile",null) } ?: AnchorQuickPolicy.Profile.FLAT
        return AnchorAutoPolicy.Config(mode,profile,p.getBoolean("followHardware",false))
    }
    fun configure(c:Context,config:AnchorAutoPolicy.Config) {
        prefs(c).edit().putString("mode",config.mode.name).putString("profile",config.profile.name)
            .putBoolean("followHardware",config.followHardware).apply()
    }
    fun read(c:Context,profile:AnchorQuickPolicy.Profile,pkg:String,w:DexTasks.Bounds):DexTasks.Bounds?=
        AnchorAutoPolicy.Relative.decode(prefs(c).getString("last.${profile.name}.$pkg",null))?.bounds(w)
    fun remember(c:Context,profile:AnchorQuickPolicy.Profile,w:AnchorWorkspace,t:DexTasks.Task){
        if(!AnchorAutoPolicy.unique(w,t))return
        val encoded=AnchorAutoPolicy.Relative.from(w.work,t.bounds)?.encode() ?: return
        val key="last.${profile.name}.${AnchorAutoPolicy.pkg(t)}"
        val p=prefs(c)
        if(p.getString(key,null)==encoded)return
        // A bounded LRU list avoids an indefinitely growing app history.
        val order=p.getString("order","").orEmpty().split('|').filter { it.startsWith("last.") && it!=key }.distinct()+key
        val editor=p.edit().putString(key,encoded).putString("order",order.takeLast(96).joinToString("|"))
        order.dropLast(96).forEach { editor.remove(it) }
        editor.apply()
    }
}
