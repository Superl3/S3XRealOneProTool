package com.raphael.handmouse.capture

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** Separate explicit experiment UI: no automatic camera activation on attach or on probe. */
class AuraControlResearchActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var exportButton: Button
    private lateinit var stopButton: Button
    private val actions = mutableListOf<Button>()
    @Volatile private var cancelled = false
    @Volatile private var resumed = false
    @Volatile private var candidate: ByteArray? = null
    private var exportCopy: ByteArray? = null
    private var candidateName = "aura-tcp-rgb-candidate.hevc"
    private var running = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) line("Camera permission granted. Tap the requested observation or trial again.")
        else line("Camera permission denied. No camera experiment started.")
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = exportCopy
        exportCopy = null
        if (uri != null && bytes != null) Thread {
            val result = runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output")
            }
            runOnUiThread { if (!isDestroyed) line(if (result.isSuccess) "Exported local evidence; inspect and verify real scene before claiming frames." else "Export failed.") }
        }.start()
    }

    private data class Route(val net: Network, val iface: String, val local: String, val peer: String)
    private data class Target(val usbName: String, val usbId: Int, val route: Route)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        body.addView(TextView(this).apply { textSize = 22f; text = "Aura TCP control research" })
        body.addView(TextView(this).apply {
            text = "Galaxy + Aura direct only. Firmware query is read-only; RGB state/config IDs are not validated on Aura. " +
                "After two START rejections, prefer the native observation and factory calibration below. " +
                "The older RGB trial is retained only for separately justified regression testing. " +
                "Close other glasses clients, confirm camera is idle, and observe the camera indicator. No background capture or upload."
        })
        fun action(label: String, mode: AuraRgbExperiment.Mode) {
            body.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    if (needsCamera(mode) && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                        permission.launch(Manifest.permission.CAMERA)
                    else choose(mode)
                }
                actions += this
            })
        }
        action("1. Read software version", AuraRgbExperiment.Mode.VERSION)
        action("2a. Read RGB plugin state (experimental)", AuraRgbExperiment.Mode.RGB_STATE)
        action("2b. Read RGB config (experimental)", AuraRgbExperiment.Mode.RGB_CONFIG)
        action("3. Read factory camera inventory (after IMU is ready)", AuraRgbExperiment.Mode.FACTORY_CALIBRATION)
        action("4. Observe current native OSD mode (no START)", AuraRgbExperiment.Mode.NATIVE_OBSERVE)
        // Legacy START is retained in regression tests only; no Aura activation without new evidence.
        stopButton = Button(this).apply {
            text = "Cancel / clean up"; isEnabled = false
            setOnClickListener { cancelled = true; isEnabled = false; line("Cancelling; waiting for bounded STOP cleanup.") }
        }
        body.addView(stopButton)
        exportButton = Button(this).apply {
            text = "Export local candidate evidence"; isEnabled = false
            setOnClickListener {
                val bytes = candidate ?: return@setOnClickListener
                exportCopy = bytes
                export.launch(candidateName)
            }
        }
        body.addView(exportButton)
        status = TextView(this).apply { text = "Choose one action and one wired route."; setTextIsSelectable(true) }
        body.addView(status)
        setContentView(ScrollView(this).apply { addView(body) })
    }

    override fun onResume() { super.onResume(); resumed = true }

    override fun onPause() {
        resumed = false
        cancelled = true
        candidate = null
        if (::exportButton.isInitialized) exportButton.isEnabled = false
        super.onPause()
    }

    private fun line(s: String) { status.append("\n$s"); Log.i(TAG, s) }
    private fun usb() = getSystemService(UsbManager::class.java).deviceList.values
        .filter { AuraCameraPolicy.isAura(it.vendorId, it.productId) }.singleOrNull()

    @Suppress("DEPRECATION")
    private fun routes(): List<Route> {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.flatMap { net ->
            val lp = cm.getLinkProperties(net) ?: return@flatMap emptyList()
            val caps = cm.getNetworkCapabilities(net) ?: return@flatMap emptyList()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)))
                return@flatMap emptyList()
            lp.linkAddresses.mapNotNull { addr ->
                val local = (addr.address as? Inet4Address)?.hostAddress ?: return@mapNotNull null
                val peer = AuraNetworkEvidence.peer(local) ?: return@mapNotNull null
                Route(net, lp.interfaceName ?: return@mapNotNull null, local, peer)
            }
        }.distinct()
    }

    private fun sameTarget(t: Target): Boolean = runCatching {
        val d = usb() ?: return@runCatching false
        d.deviceName == t.usbName && d.deviceId == t.usbId && t.route in routes()
    }.getOrDefault(false)

    private fun needsCamera(mode: AuraRgbExperiment.Mode) =
        mode == AuraRgbExperiment.Mode.RGB_TRIAL || mode == AuraRgbExperiment.Mode.NATIVE_OBSERVE

    // Aggregate known camera device entries only. Never log raw unit-specific calibration.
    private fun inventory(json: String): String {
        val root = org.json.JSONObject(json)
        fun count(key: String): String {
            val section = root.optJSONObject(key) ?: return "not_present_or_unknown_shape"
            val count = section.keys().asSequence().count {
                it.matches(Regex("device_[0-9]+")) && section.optJSONObject(it) != null
            }
            return count.toString()
        }
        return "RGB_camera entries=${count("RGB_camera")} SLAM_camera entries=${count("SLAM_camera")}; calibration is not live availability"
    }

    private fun choose(mode: AuraRgbExperiment.Mode) {
        if (running || !resumed) return
        if (busy.get()) { line("Previous experiment still cleaning up."); return }
        val device = usb()
        if (device == null) { line("BLOCKED: attach exactly one Aura 3318:043A directly."); return }
        val choices = routes()
        if (choices.isEmpty()) { line("BLOCKED: no eligible wired Network."); return }
        AlertDialog.Builder(this).setTitle("Select one USB network")
            .setItems(choices.map { "${it.iface}: ${it.local} → ${it.peer}" }.toTypedArray()) { _, which ->
                val t = Target(device.deviceName, device.deviceId, choices[which])
                if (mode == AuraRgbExperiment.Mode.RGB_TRIAL) {
                    AlertDialog.Builder(this).setTitle("Explicit experimental camera start")
                        .setMessage("This is a 1S-derived command pair, not established Aura support. " +
                            "Use your own Aura, close other camera/glasses apps, verify camera is idle, and watch its indicator. " +
                            "The test attempts one START, reads for at most 8 seconds / 12 MiB and attempts STOP even if the reply is lost. " +
                            "Do not continue if the glasses become unstable. If stop is uncertain, unplug Aura. Continue?")
                        .setNegativeButton("Cancel", null).setPositiveButton("Run once") { _, _ -> begin(mode, t) }.show()
                } else if (mode == AuraRgbExperiment.Mode.FACTORY_CALIBRATION) {
                    AlertDialog.Builder(this).setTitle("Read factory calibration once")
                        .setMessage("Wait until the glasses and IMU are working normally. Pocket XR reports that an early large calibration read could stall tracking. " +
                            "This reads only the known Aura factory calibration getter, not RGB_CONFIG. Only aggregate camera counts are logged. Stop if tracking changes.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Read once") { _, _ -> begin(mode, t) }.show()
                } else if (mode == AuraRgbExperiment.Mode.NATIVE_OBSERVE) {
                    AlertDialog.Builder(this).setTitle("Observe current glasses OSD mode")
                        .setMessage("Set Spatial Anchor on or off using the glasses' own OSD before this test. Use a nonprivate scene. " +
                            "The app reads the current setting and observes both video ports for up to 8 seconds. No START, STOP or mode changes are sent. " +
                            "Observe the physical camera indicator and verify DeX/IMU still work.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Observe once") { _, _ -> begin(mode, t) }.show()
                } else if (mode != AuraRgbExperiment.Mode.VERSION) {
                    AlertDialog.Builder(this).setTitle("Cross-model read-only query")
                        .setMessage("First reads software version, then one selected camera getter. Aura support is unverified. " +
                            "Stop if DeX or IMU changes. No START/STOP is sent.")
                        .setNegativeButton("Cancel", null).setPositiveButton("Read once") { _, _ -> begin(mode, t) }.show()
                } else begin(mode, t)
            }.show()
    }

    private fun begin(mode: AuraRgbExperiment.Mode, target: Target) {
        if (running || !resumed || !sameTarget(target)) { line("Route/device changed; select again."); return }
        if (needsCamera(mode) && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            line("Camera permission missing; no START sent."); return
        }
        if (!busy.compareAndSet(false, true)) { line("Another experiment is still active."); return }
        cancelled = false
        running = true
        candidate = null
        exportButton.isEnabled = false
        stopButton.isEnabled = true
        actions.forEach { it.isEnabled = false }
        val route = target.route
        status.text = "Mode=$mode route=${route.iface} ${route.local} → ${route.peer}"
        Log.i(TAG, status.text.toString())
        fun report(s: String) {
            Log.i(TAG, s)
            runOnUiThread { if (!isDestroyed) status.append("\n$s") }
        }
        Thread({
            var result: AuraRgbExperiment.Result? = null
            try {
                result = AuraRgbExperiment(
                    open = { port ->
                        check(sameTarget(target)) { "Original USB route gone" }
                        val s = route.net.socketFactory.createSocket()
                        try {
                            s.bind(InetSocketAddress(route.local, 0))
                            s.connect(InetSocketAddress(route.peer, port), 1500)
                            s.soTimeout = 250
                            s.tcpNoDelay = true
                            report("Connected $port on ${route.iface}, local=${s.localAddress.hostAddress}")
                            s
                        } catch (e: Exception) { runCatching { s.close() }; throw e }
                    },
                    sameTarget = { sameTarget(target) },
                    continueReading = { !cancelled && resumed &&
                        (!needsCamera(mode) || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) },
                    log = ::report,
                    calibrationSummary = ::inventory,
                ).run(mode)
                report("Verdict=${result.verdict}; actual decoded camera scene remains unverified.")
            } catch (e: Exception) {
                report("Experiment failed: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                val sample = result?.sample
                busy.set(false)
                runOnUiThread {
                    if (!isDestroyed) {
                        running = false
                        candidate = if (!cancelled && resumed) sample else null
                        candidateName = result?.sampleName ?: "aura-tcp-rgb-candidate.hevc"
                        actions.forEach { it.isEnabled = true }
                        stopButton.isEnabled = false
                        exportButton.isEnabled = candidate != null
                    }
                }
            }
        }, "AuraRgbControlExperiment").start()
    }

    companion object {
        private const val TAG = "AuraRgbControl"
        private val busy = com.raphael.handmouse.aura.AuraHardwareGate.controlBusy
    }
}
