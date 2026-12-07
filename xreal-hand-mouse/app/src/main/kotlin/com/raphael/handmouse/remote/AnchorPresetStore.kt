package com.raphael.handmouse.remote

import android.content.Context

/** Shared by the touchpad and detailed dialog. Explicit manual profiles; loading one
 * never changes the hardware mode or applies a DPI override. */
internal object AnchorPresetStore {
    fun read(context:Context,profile:AnchorQuickPolicy.Profile,slot:Int):AnchorPlacement.Spec? {
        val prefs=context.getSharedPreferences("dex_anchor_placement",Context.MODE_PRIVATE)
        val key=AnchorQuickPolicy.key(profile,slot)
        val prefix=if(profile==AnchorQuickPolicy.Profile.FLAT && slot==0 &&
            !prefs.contains("$key.anchor")) "" else "$key."
        if(!prefs.contains(prefix+"anchor") || !prefs.contains(prefix+"width") ||
            !prefs.contains(prefix+"height")) return null
        return runCatching {
            val anchor=AnchorPlacement.Anchor.valueOf(prefs.getString(prefix+"anchor",null)!!)
            val w=prefs.getInt(prefix+"width",0)
            val h=prefs.getInt(prefix+"height",0)
            val ratio=AnchorPlacement.Aspect.stored(prefs.getString(prefix+"ratio",null),
                prefs.getBoolean(prefix+"aspect",true))
            AnchorPlacement.Spec(anchor,w,h,ratio,
                legacyBox=ratio!=AnchorPlacement.Aspect.FREE && !prefs.getBoolean(prefix+"widthBasis",false),
                legacyPortrait=ratio==AnchorPlacement.Aspect.PORTRAIT && !prefs.getBoolean(prefix+"portrait2x3",false))
        }.getOrNull()
    }
    fun write(context:Context,profile:AnchorQuickPolicy.Profile,slot:Int,spec:AnchorPlacement.Spec) {
        val key=AnchorQuickPolicy.key(profile,slot)
        context.getSharedPreferences("dex_anchor_placement",Context.MODE_PRIVATE).edit()
            .putString("$key.anchor",spec.anchor.name)
            .putInt("$key.width",spec.widthPercent).putInt("$key.height",spec.heightPercent)
            .putString("$key.ratio",spec.aspect.name).putBoolean("$key.aspect",spec.wide16x9)
            .putBoolean("$key.widthBasis",!spec.legacyBox)
            .putBoolean("$key.portrait2x3",!spec.legacyPortrait).apply()
    }
}
