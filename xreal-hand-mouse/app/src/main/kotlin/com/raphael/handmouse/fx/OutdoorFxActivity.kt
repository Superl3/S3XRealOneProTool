package com.raphael.handmouse.fx

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.SettingsActivity

/** Historical entry point; no screen capture UI or global lift remains. Not registered. */
class OutdoorFxActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(SettingsActivity.dimmingIntent(this))
        finish()
    }
}
