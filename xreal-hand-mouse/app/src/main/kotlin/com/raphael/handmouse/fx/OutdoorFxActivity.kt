package com.raphael.handmouse.fx

import android.app.Activity
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.service.HandMouseAccessibilityService

/** Explicit control screen on the handset. No capture without the system consent dialog. */
class OutdoorFxActivity : AppCompatActivity() {
    private lateinit var prefs: FxPrefs
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && FxPrefs.auraConnected(this)) {
            val dm = getSystemService(DisplayManager::class.java)
            val phone = dm.getDisplay(Display.DEFAULT_DISPLAY)
            if (phone == null || display?.displayId != Display.DEFAULT_DISPLAY) {
                status.text = "Start on the phone's own display, not the DeX screen."
                return@registerForActivityResult
            }
            val ctx = createDisplayContext(phone)
            val bounds = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val intent = Intent(this, FxProjectionService::class.java)
                .putExtra("consent", data).putExtra("result", result.resultCode)
                .putExtra("width", bounds.width()).putExtra("height", bounds.height())
                .putExtra("density", ctx.resources.displayMetrics.densityDpi)
            runCatching { startForegroundService(intent) }
                .onFailure { status.text = "Start failed: ${it.message}" }
        } else status.text = "Projection cancelled or Aura disconnected."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = FxPrefs(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) status.text = currentStatus()
    }

    private fun currentStatus() = when {
        !FxPrefs.auraConnected(this) -> "Aura USB not detected (3318:043A)"
        FxProjectionService.active -> "GPU shader session active • phone screen → Aura"
        prefs.directLift -> "DeX lift enabled • requires accessibility overlay"
        else -> "Aura detected • FX off"
    }

    private fun render() {
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        setContentView(ScrollView(this).apply { addView(body) })
        status = TextView(this).apply { text = currentStatus(); textSize = 16f }
        body.addView(TextView(this).apply { text = "Outdoor Vision FX · Alpha"; textSize = 22f })
        body.addView(status)
        body.addView(Switch(this).apply {
            text = "DeX Black Lift · current external screen"
            isChecked = prefs.directLift
            setOnCheckedChangeListener { _, checked ->
                prefs.directLift = checked
                OutdoorFxTile.refresh(this@OutdoorFxActivity)
                status.text = if (checked && HandMouseAccessibilityService.instance == null)
                    "Enable Eye Tools accessibility service for DeX lift." else currentStatus()
            }
        })
        body.addView(TextView(this).apply {
            text = "DeX lift blends white with the existing screen. Only the Lift slider applies there. " +
                "Gamma, gain, contrast and saturation require the separate GPU mirror."
        })
        val row = LinearLayout(this)
        listOf("Original" to FxSettings.ORIGINAL, "Outdoor" to FxSettings.OUTDOOR,
            "Sunlight" to FxSettings.SUNLIGHT, "Shadow" to FxSettings.SHADOW).forEach { (label, p) ->
            row.addView(Button(this).apply {
                text = label; textSize = 11f
                setOnClickListener { prefs.settings = p; render() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(row)
        slider("Gamma", 50, 300, { it.gamma }, { v, f -> v.copy(gamma = f) })
        slider("Black Lift", 0, 40, { it.lift }, { v, f -> v.copy(lift = f) })
        slider("Exposure gain", 50, 200, { it.gain }, { v, f -> v.copy(gain = f) })
        slider("Contrast", 50, 150, { it.contrast }, { v, f -> v.copy(contrast = f) })
        slider("Saturation", 0, 200, { it.saturation }, { v, f -> v.copy(saturation = f) })
        body.addView(Button(this).apply {
            text = "Start GPU shader mirror (phone screen)"
            setOnClickListener {
                if (!FxPrefs.auraConnected(this@OutdoorFxActivity) || display?.displayId != Display.DEFAULT_DISPLAY) {
                    status.text = "Connect Aura directly and open this screen on the phone."
                } else if (FxProjectionService.active) status.text = "Already running. Stop before restarting."
                else {
                    val manager = getSystemService(MediaProjectionManager::class.java)
                    consent.launch(manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()))
                }
            }
        })
        body.addView(Button(this).apply {
            text = "Stop GPU shader mirror / Return to DeX"
            setOnClickListener {
                stopService(Intent(this@OutdoorFxActivity, FxProjectionService::class.java))
                status.text = "Stopping mirror. Existing DeX settings are retained."
            }
        })
        body.addView(TextView(this).apply {
            text = "The GPU path captures the phone display with Android consent, processes SDR pixels on the GPU, " +
                "and presents a separate view on Aura. It is NOT a filter injected into current DeX apps. " +
                "Play and control video on the phone; audio stays on its normal route. Secure video may be blank. " +
                "Do not select the output display if the OEM changes the capture chooser. Stop via the notification or this screen."
        })
    }

    private fun slider(label: String, lo: Int, hi: Int, get: (FxSettings) -> Float,
                       set: (FxSettings, Float) -> FxSettings) {
        val title = TextView(this)
        fun text(v: Float) { title.text = "$label  ${"%.2f".format(v)}" }
        text(get(prefs.settings))
        body.addView(title)
        body.addView(SeekBar(this).apply {
            max = hi - lo
            progress = (get(prefs.settings) * 100 + 0.5f).toInt().coerceIn(lo, hi) - lo
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, user: Boolean) {
                    if (!user) return
                    val v = (value + lo) / 100f
                    text(v)
                    prefs.settings = set(prefs.settings, v)
                }
                override fun onStartTrackingTouch(s: SeekBar) = Unit
                override fun onStopTrackingTouch(s: SeekBar) = Unit
            })
        })
    }
}
