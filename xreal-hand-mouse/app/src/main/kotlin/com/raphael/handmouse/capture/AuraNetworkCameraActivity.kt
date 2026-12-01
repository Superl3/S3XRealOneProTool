package com.raphael.handmouse.capture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference

/** Foreground, user-initiated passive video probe. No vendor commands, USB writes, network
 * reconfiguration, root, default-network fallback or automatic background capture. */
class AuraNetworkCameraActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var runButton: Button
    private lateinit var exportButton: Button
    private val socket = AtomicReference<Socket?>(null)
    @Volatile private var generation = 0
    @Volatile private var running = false
    @Volatile private var candidate: ByteArray? = null
    private var exportCopy: ByteArray? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startProbe() else line("Camera permission denied; no probe started.")
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("video/hevc")) { uri ->
        val data = exportCopy
        exportCopy = null
        if (uri != null && data != null) {
            Thread {
                val result = runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(data) } ?: error("No output stream")
                }
                runOnUiThread { if (!isDestroyed) line(if (result.isSuccess) "Candidate HEVC sample exported; decode and verify externally." else "Export failed: ${result.exceptionOrNull()?.message}") }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        body.addView(TextView(this).apply {
            text = "Aura direct camera research"; textSize = 22f
        })
        body.addView(TextView(this).apply {
            text = "Passive read of reported RGB/SLAM TCP candidates over the Aura USB network. " +
                "No camera start command is sent. Close other glasses apps first; observe the privacy LED. " +
                "No recording or image upload. A candidate is NOT a decoded camera frame."
        })
        runButton = Button(this).apply {
            text = "Probe Aura USB network"
            setOnClickListener {
                if (running) stopProbe()
                else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                    permission.launch(Manifest.permission.CAMERA)
                else startProbe()
            }
        }
        body.addView(runButton)
        body.addView(Button(this).apply {
            text = "TCP control / RGB start-stop experiment"
            setOnClickListener {
                if (!running) startActivity(Intent(this@AuraNetworkCameraActivity, AuraControlResearchActivity::class.java))
                else line("Stop the passive probe before opening the control experiment.")
            }
        })
        exportButton = Button(this).apply {
            text = "Export candidate HEVC (local file)"; isEnabled = false
            setOnClickListener {
                val sample = candidate ?: return@setOnClickListener
                exportCopy = sample
                export.launch("aura-network-candidate.hevc")
            }
        }
        body.addView(exportButton)
        status = TextView(this).apply { text = "Ready. Connect Aura 3318:043A to Galaxy directly."; setTextIsSelectable(true) }
        body.addView(status)
        setContentView(ScrollView(this).apply { addView(body) })
    }

    override fun onPause() {
        stopProbe()
        candidate = null
        exportButton.isEnabled = false
        super.onPause()
    }

    private fun attached() = runCatching {
        getSystemService(UsbManager::class.java).deviceList.values.any { AuraCameraPolicy.isAura(it.vendorId, it.productId) }
    }.getOrDefault(false)

    private data class Route(val network: Network, val iface: String, val local: String, val peer: String)
    @Suppress("DEPRECATION")
    private fun routes(): List<Route> {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.flatMap { net ->
            val lp = cm.getLinkProperties(net) ?: return@flatMap emptyList()
            val caps = cm.getNetworkCapabilities(net) ?: return@flatMap emptyList()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)))
                return@flatMap emptyList()
            lp.linkAddresses.mapNotNull { address ->
                val ip = address.address as? Inet4Address ?: return@mapNotNull null
                val local = ip.hostAddress ?: return@mapNotNull null
                val peer = AuraNetworkEvidence.peer(local) ?: return@mapNotNull null
                Route(net, lp.interfaceName.orEmpty(), local, peer)
            }
        }.distinctBy { Triple(it.network, it.local, it.peer) }.take(4)
    }

    private fun line(message: String) {
        status.append("\n$message")
        Log.i("AuraNetworkCamera", message)
    }

    private fun startProbe() {
        if (running || !attached() || isFinishing) {
            if (!attached()) line("BLOCKED: Aura USB not attached")
            return
        }
        candidate = null
        exportButton.isEnabled = false
        status.text = "Starting bounded passive probe"
        val token = ++generation
        running = true
        runButton.text = "Stop probe"
        fun live() = generation == token && running && attached() &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        fun report(s: String) = runOnUiThread { if (generation == token && !isDestroyed) line(s) }
        Thread({
            try {
                val paths = routes()
                if (paths.isEmpty()) report("BLOCKED: Android exposes no eligible wired Network on 169.254.1/2. Inspect kernel interfaces via ADB; no route changed.")
                for (route in paths) {
                    if (!live()) break
                    report("Route ${route.iface} ${route.local} -> ${route.peer} (candidate address; not hardware proof)")
                    for (port in listOf(AuraNetworkEvidence.RGB_PORT, AuraNetworkEvidence.SLAM_PORT)) {
                        if (!live()) break
                        val evidence = AuraNetworkEvidence()
                        var attemptSocket: Socket? = null
                        try {
                            val s = route.network.socketFactory.createSocket()
                            attemptSocket = s
                            s.use {
                                val registered = synchronized(this@AuraNetworkCameraActivity) {
                                    if (!live()) false else { socket.set(s); true }
                                }
                                if (!registered) return@use
                                if (!live()) return@use
                                it.bind(InetSocketAddress(route.local, 0))
                                it.connect(InetSocketAddress(route.peer, port), 1500)
                                it.soTimeout = 500
                                report("TCP $port connected, local=${it.localAddress.hostAddress}; observing, no payload sent")
                                val buffer = ByteArray(32 * 1024)
                                val input = it.getInputStream()
                                val deadline = SystemClock.elapsedRealtime() + 3500
                                while (live() && SystemClock.elapsedRealtime() < deadline && evidence.bytes < AuraNetworkEvidence.MAX_SAMPLE) {
                                    val count = try { input.read(buffer) } catch (_: SocketTimeoutException) { continue }
                                    if (count < 0) break
                                    evidence.feed(buffer, count)
                                }
                            }
                            report("TCP $port ${evidence.summary()}")
                            if (port == AuraNetworkEvidence.RGB_PORT && evidence.candidate && live()) {
                                candidate = evidence.sample()
                                report("HEVC_CANDIDATE_ONLY: validate decoded frames and optical scene before claiming RGB.")
                            } else if (evidence.bytes > 0) report("DATA_ONLY: no confirmed camera frame")
                            else report("NETWORK_SERVICE_ONLY: no unsolicited bytes")
                        } catch (e: Exception) {
                            if (live()) report("TCP $port failed: ${e.javaClass.simpleName}: ${e.message}")
                        } finally {
                            attemptSocket?.let { s ->
                                socket.compareAndSet(s, null)
                                runCatching { s.close() }
                            }
                        }
                    }
                }
            } catch (e: Exception) { report("Probe error: ${e.message}") }
            finally {
                runOnUiThread {
                    if (generation == token && !isDestroyed) {
                        running = false
                        runButton.text = "Probe Aura USB network"
                        exportButton.isEnabled = candidate != null
                        line("Finished. No activation commands sent. RGB not confirmed by this probe.")
                    }
                }
            }
        }, "AuraNetworkProbe").apply { isDaemon = true; start() }
    }

    @Synchronized
    private fun stopProbe() {
        generation++
        running = false
        socket.getAndSet(null)?.let { runCatching { it.close() } }
        if (::runButton.isInitialized) runButton.text = "Probe Aura USB network"
    }
}
