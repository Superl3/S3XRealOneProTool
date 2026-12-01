package com.raphael.handmouse.fx

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Presentation
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import com.raphael.handmouse.overlay.DexDisplayMonitor
import com.raphael.handmouse.service.HandMouseAccessibilityService
import kotlin.math.roundToInt

/** User-authorized phone-display capture only; output is a separate presentation on Aura. */
class FxProjectionService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: FxPrefs
    private lateinit var displays: DisplayManager
    private var monitor: DexDisplayMonitor? = null
    private var output: Presentation? = null
    private var gl: GLSurfaceView? = null
    private var renderer: FxRenderer? = null
    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var inputTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var outputId = Display.INVALID_DISPLAY
    private var width = 1920
    private var height = 1080
    private var density = 160
    private var closing = false
    private var projectionCreated = false
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key?.startsWith("fx_") == true) {
            renderer?.settings = prefs.settings
            gl?.requestRender()
        }
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!closing) stopSelf() }
        override fun onCapturedContentResize(w: Int, h: Int) {
            if (closing || w <= 0 || h <= 0) return
            setSize(w, h)
            renderer?.sourceWidth = width
            renderer?.sourceHeight = height
            try {
                inputTexture?.setDefaultBufferSize(width, height)
                vd?.resize(width, height, density)
                gl?.requestRender()
            } catch (e: Exception) { abort("Capture resize: ${e.message}") }
        }
    }

    private val checkConnection = object : Runnable {
        override fun run() {
            if (closing || !active) return
            if (!FxPrefs.auraConnected(this@FxProjectionService) || displays.getDisplay(outputId)?.isValid != true) {
                abort("Aura disconnected")
            } else main.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = FxPrefs(this)
        displays = getSystemService(DisplayManager::class.java)
        prefs.raw.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (active || closing) return START_NOT_STICKY
        val token = intent?.getParcelableExtra("consent", Intent::class.java)
        if (intent == null || token == null || intent.getIntExtra("result", 0) != Activity.RESULT_OK ||
            !FxPrefs.auraConnected(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            // Consent must precede this foreground service, and startForeground must precede getMediaProjection.
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val selector = DexDisplayMonitor(this)
            monitor = selector
            selector.start()
            val target = selector.currentDexDisplay?.takeIf {
                it.displayId != Display.DEFAULT_DISPLAY && it.isValid
            } ?: error("No external DeX display")
            outputId = target.displayId
            // Do not retarget to another display on reconnect.
            selector.listener = DexDisplayMonitor.Listener { if (it?.displayId != outputId && !closing) stopSelf() }
            setSize(intent.getIntExtra("width", 1080), intent.getIntExtra("height", 2340))
            density = intent.getIntExtra("density", 160).coerceAtLeast(80)
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, token)
                ?: error("MediaProjection unavailable")
            projection = p
            p.registerCallback(callback, main)
            active = true
            HandMouseAccessibilityService.instance?.refreshDisplayFx()
            OutdoorFxTile.refresh(this)

            val presentation = Presentation(this, target)
            output = presentation
            val view = GLSurfaceView(presentation.context).apply {
                setEGLContextClientVersion(2)
                preserveEGLContextOnPause = true
            }
            gl = view
            val r = FxRenderer(view, width, height, ::inputReady, ::abort)
            renderer = r
            r.settings = prefs.settings
            view.setRenderer(r)
            view.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            presentation.setContentView(view)
            presentation.window?.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            presentation.setOnDismissListener { if (!closing) stopSelf() }
            presentation.show()
            presentation.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            view.onResume()
            Log.i(TAG, "Starting GPU mirror to display=$outputId, input=${width}x${height}")
            main.post(checkConnection)
            main.postDelayed({
                if (!closing && vd == null) abort("GL input surface not created")
            }, 10000L)
        } catch (e: Exception) { abort(e.message ?: "Projection start failed") }
        return START_NOT_STICKY
    }

    private fun inputReady(st: SurfaceTexture, surface: Surface) {
        if (closing || !active || projectionCreated || projection == null) {
            surface.release(); st.release()
            if (!closing) abort("Duplicate or stale GL input")
            return
        }
        inputTexture = st
        inputSurface = surface
        try {
            st.setDefaultBufferSize(width, height)
            projectionCreated = true
            vd = projection!!.createVirtualDisplay("EyeTools-OutdoorFX-source", width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main)
                ?: error("Capture virtual display creation failed")
        } catch (e: Exception) { abort(e.message ?: "Virtual display failed") }
    }

    private fun setSize(w: Int, h: Int) {
        val scale = minOf(1f, 1920f / maxOf(w, h, 1))
        width = (w * scale).roundToInt().coerceAtLeast(1)
        height = (h * scale).roundToInt().coerceAtLeast(1)
    }

    private fun abort(message: String) {
        if (closing) return
        Log.e(TAG, message)
        Toast.makeText(this, "Outdoor FX: $message", Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Outdoor FX projection", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 711, Intent(this, FxProjectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 712, Intent(this, OutdoorFxActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Outdoor FX · Phone screen to Aura")
            .setContentText("Live GPU processing · no recording")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "Stop", stop).build()).build()
    }

    override fun onDestroy() {
        closing = true
        active = false
        main.removeCallbacksAndMessages(null)
        prefs.raw.unregisterOnSharedPreferenceChangeListener(prefListener)
        monitor?.stop(); monitor = null
        runCatching { vd?.release() }; vd = null
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }; projection = null
        runCatching { gl?.onPause() }
        runCatching { output?.dismiss() }; output = null
        runCatching { inputSurface?.release() }; inputSurface = null
        runCatching { inputTexture?.release() }; inputTexture = null
        gl = null; renderer = null
        HandMouseAccessibilityService.instance?.refreshDisplayFx()
        OutdoorFxTile.refresh(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "OutdoorFx"
        private const val ACTION_STOP = "com.raphael.handmouse.fx.STOP"
        private const val CHANNEL = "outdoor_fx"
        private const val NOTIFICATION_ID = 713
        @Volatile var active = false
            private set
    }
}
