package com.raphael.handmouse.fx

import android.content.Context
import android.hardware.usb.UsbManager
import com.raphael.handmouse.util.PREFS_FILE_NAME

class FxPrefs(context: Context) {
    val raw = context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)

    var directLift: Boolean
        get() = raw.getBoolean("fx_direct_lift", false)
        set(value) { raw.edit().putBoolean("fx_direct_lift", value).apply() }

    var settings: FxSettings
        get() = FxSettings(raw.getFloat("fx_gamma", 1.8f), raw.getFloat("fx_lift", 0.10f),
            raw.getFloat("fx_gain", 1.15f), raw.getFloat("fx_contrast", 1f),
            raw.getFloat("fx_saturation", 1.08f)).bounded()
        set(value) {
            val v = value.bounded()
            raw.edit().putFloat("fx_gamma", v.gamma).putFloat("fx_lift", v.lift)
                .putFloat("fx_gain", v.gain).putFloat("fx_contrast", v.contrast)
                .putFloat("fx_saturation", v.saturation).apply()
        }

    companion object {
        fun auraConnected(context: Context): Boolean = runCatching {
            context.getSystemService(UsbManager::class.java).deviceList.values.any {
                it.vendorId == 0x3318 && it.productId == 0x043a
            }
        }.getOrDefault(false)
    }
}
