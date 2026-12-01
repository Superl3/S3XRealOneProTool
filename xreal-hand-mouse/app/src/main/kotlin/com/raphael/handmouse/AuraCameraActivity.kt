package com.raphael.handmouse

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.capture.AuraCameraPolicy
import kotlin.math.abs

/** Experimental foreground-only Camera2 view on the Android XR puck. No USB writes or
 * network transport, and no fallback to a handset selfie or rear camera. */
class AuraCameraActivity : AppCompatActivity(), TextureView.SurfaceTextureListener {
    private lateinit var preview: TextureView
    private lateinit var viewport: FrameLayout
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private lateinit var manager: CameraManager
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var opening = false
    private var resumed = false
    private var generation = 0
    private var requestedPermission = false
    private var output: Size? = null
    private var frames = 0
    private var since = 0L
    private var activeCameraId = ""

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) tryOpen() else status.text = "Camera permission denied. Use Android settings and Retry."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AuraCameraPolicy.isPuck(Build.MANUFACTURER, Build.MODEL)) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        manager = getSystemService(CameraManager::class.java)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }
        status = TextView(this).apply { text = "Aura RGB camera • connecting…" }
        layout.addView(status)
        viewport = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = TextureView(this).apply { surfaceTextureListener = this@AuraCameraActivity }
        viewport.addView(preview, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitPreview() }
        layout.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        val buttons = LinearLayout(this)
        buttons.addView(Button(this).apply {
            text = "Retry / 다시 시도"
            setOnClickListener {
                closeCamera()
                requestedPermission = false
                tryOpen()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "Close / 닫기"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        layout.addView(buttons)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        if (!::preview.isInitialized) return
        resumed = true
        tryOpen()
    }

    override fun onPause() {
        resumed = false
        closeCamera()
        super.onPause()
    }

    private fun fitPreview() {
        val size = output ?: return
        if (viewport.width <= 0 || viewport.height <= 0) return
        val scale = minOf(viewport.width.toFloat() / size.width, viewport.height.toFloat() / size.height)
        val w = (size.width * scale).toInt().coerceAtLeast(1)
        val h = (size.height * scale).toInt().coerceAtLeast(1)
        val lp = preview.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            preview.layoutParams = lp
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryOpen() {
        if (!resumed || !preview.isAvailable || camera != null || opening) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!requestedPermission) {
                requestedPermission = true
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
            return
        }
        val token = ++generation
        try {
            val candidates = manager.cameraIdList.map { id -> id to manager.getCameraCharacteristics(id) }
            val selected = candidates.firstOrNull {
                it.first == "0" && it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: candidates.firstOrNull {
                it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
            } ?: error("Aura world camera unavailable; no other camera opened")
            val (id, characteristics) = selected
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: error("Camera2 returned no stream configuration")
            val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.filter { it.width >= it.height }.orEmpty()
            val size = sizes.minByOrNull { abs(it.width - 1920) + abs(it.height - 1080) }
                ?: error("No landscape preview size advertised")
            output = size
            fitPreview()
            activeCameraId = id
            val texture = preview.surfaceTexture ?: return
            texture.setDefaultBufferSize(size.width, size.height)
            val target = Surface(texture)
            surface = target
            opening = true
            status.text = "Opening Aura camera $id • ${size.width}×${size.height}"
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (token != generation || !resumed) { device.close(); return }
                    opening = false
                    camera = device
                    try {
                        device.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(configured: CameraCaptureSession) {
                                if (token != generation || !resumed) { configured.close(); return }
                                session = configured
                                try {
                                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(target)
                                        val ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
                                        val fps = ranges.firstOrNull { it.lower == 30 && it.upper == 30 }
                                            ?: ranges.filter { 30 in it.lower..it.upper }.maxByOrNull { it.lower }
                                        if (fps != null) set(android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                                    }
                                    configured.setRepeatingRequest(request.build(), null, main)
                                    frames = 0
                                    since = SystemClock.elapsedRealtime()
                                    status.text = "Waiting for actual Aura camera frames…"
                                } catch (e: Exception) { fail(token, "Preview request: ${e.message}") }
                            }
                            override fun onConfigureFailed(configured: CameraCaptureSession) {
                                configured.close()
                                fail(token, "Camera2 rejected preview configuration")
                            }
                        }, main)
                    } catch (e: Exception) { fail(token, "Capture session: ${e.message}") }
                }
                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    fail(token, "Aura camera disconnected")
                }
                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    fail(token, "Camera2 error $error. Close other camera apps, then Retry.")
                }
            }, main)
            main.postDelayed({
                if (token == generation && resumed && frames == 0 && session == null)
                    fail(token, "Camera2 opening timed out. Retry after closing other camera apps.")
            }, 10_000)
            main.postDelayed({
                if (token == generation && resumed && session != null && frames == 0 && since > 0L &&
                    SystemClock.elapsedRealtime() - since >= 4_000L)
                    status.text = "No displayed frames. Camera may be busy or restricted. Retry."
            }, 15_000)
        } catch (e: Exception) {
            fail(token, e.message ?: "Could not open Aura world camera")
        }
    }

    private fun fail(token: Int, message: String) {
        if (token != generation) return
        closeCamera()
        status.text = message
    }

    private fun closeCamera() {
        generation++
        opening = false
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        surface?.release()
        surface = null
        frames = 0
        since = 0L
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = tryOpen()
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        closeCamera()
        return true
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!resumed || session == null || since == 0L) return
        frames++
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - since
        if (elapsed >= 1000) {
            val size = output ?: return
            status.text = "Aura RGB camera $activeCameraId • ${size.width}×${size.height} • ${"%.1f".format(frames * 1000.0 / elapsed)} displayed fps"
            frames = 0
            since = now
        }
    }
}
