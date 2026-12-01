package com.raphael.handmouse.imu

import android.content.Context
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.util.Log
import com.raphael.handmouse.aura.AuraConnectionManager
import com.raphael.handmouse.aura.AuraLinkPolicy
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Subscription facade; recorder and head compensation share a single IMU reader. No dependency on
 * camera or display. Every socket has its own parser, clock and valid-sample watchdog.
 */
class XrealImuClient(context: Context, private val onFailure: (String) -> Unit, private val listener: Listener) {
    fun interface Listener {
        /** IMU thread. localNs uses System.nanoTime's clock. */
        fun onImuSample(sample: ImuSample, localNs: Long)
    }
    companion object {
        const val HOST = "169.254.2.1"
        const val PORT = 52998
        fun failureMessage(failure: String): String =
            if ("EPERM" in failure) "안경 IMU 연결 실패: VPN이 막고 있습니다. VPN 앱(AdGuard 등)에서 이 앱을 제외해야 자이로 로그와 머리 보정이 동작합니다."
            else "Glasses IMU: $failure"
        @Volatile private var shared: Hub? = null
        private fun hub(context: Context): Hub = shared ?: synchronized(this) {
            shared ?: Hub(context.applicationContext).also { shared = it }
        }
        internal fun diagnostics(context: Context): ImuStatus = hub(context).status()
    }

    internal data class ImuStatus(val phase: String, val lastValidNs: Long? = null, val hz: Double? = null) {
        val streaming get() = phase == "STREAMING" && lastValidNs?.let { System.nanoTime() - it in 0 until ImuStreamHealth.LIVE_NS } == true
    }

    private val hub = hub(context)
    private var token = 0L
    @Volatile private var running = false
    val isStreaming: Boolean get() = running && hub.status().streaming

    @Synchronized fun start() {
        if (running) return
        running = true
        token++
        hub.add(this, token)
    }

    @Synchronized fun stop() {
        if (!running) return
        running = false
        token++
        hub.remove(this)
    }

    @Synchronized private fun sample(expected: Long, sample: ImuSample, local: Long) {
        if (running && token == expected) listener.onImuSample(sample, local)
    }
    @Synchronized private fun failure(expected: Long, message: String) {
        if (running && token == expected) onFailure(message)
    }

    private class Hub(private val app: Context) {
        private val lock = Any()
        private val manager = AuraConnectionManager.get(app)
        private val cm = app.getSystemService(ConnectivityManager::class.java)
        private val usb = app.getSystemService(UsbManager::class.java)
        private val subscribers = LinkedHashMap<XrealImuClient, Long>()
        private class Session {
            lateinit var thread: Thread
            var socket: Socket? = null // guarded by Hub.lock
            var lease: AuraConnectionManager.Lease? = null
        }
        private var session: Session? = null
        @Volatile private var snapshot = ImuStatus("IDLE")

        fun status(): ImuStatus {
            val s = snapshot
            return if (s.phase == "STREAMING" && !s.streaming) s.copy(phase = "STALE") else s
        }

        fun add(client: XrealImuClient, token: Long) = synchronized(lock) {
            subscribers[client] = token
            if (session == null) {
                val s = Session()
                session = s
                snapshot = ImuStatus("CONNECTING")
                s.thread = Thread({ run(s) }, "XrealImuShared").apply { isDaemon = true }
                s.thread.start()
            }
        }
        fun remove(client: XrealImuClient) = synchronized(lock) {
            subscribers.remove(client)
            if (subscribers.isEmpty()) {
                session?.let { s ->
                    session = null
                    s.lease?.close()
                    runCatching { s.socket?.close() }
                    s.thread.interrupt()
                }
                snapshot = ImuStatus("IDLE")
            }
        }

        private fun active(s: Session): Boolean = synchronized(lock) { session === s }
        private fun publish(s: Session, status: ImuStatus) = synchronized(lock) {
            if (session === s) snapshot = status
        }
        private fun listeners(s: Session): List<Pair<XrealImuClient, Long>> = synchronized(lock) {
            if (session === s) subscribers.toList() else emptyList()
        }
        private fun register(s: Session, socket: Socket, lease: AuraConnectionManager.Lease?) = synchronized(lock) {
            check(session === s) { "IMU subscription ended" }
            s.socket = socket
            s.lease = lease
        }

        // Legacy path kept separate from Aura. Never select ECM for Aura, even if NCM is silent.
        @Suppress("DEPRECATION")
        private fun legacySocket(): Socket {
            check(usb.deviceList.values.any { it.vendorId == 0x3318 && it.productId != 0x043a }) {
                "No XREAL USB device"
            }
            val candidates = cm.allNetworks.mapNotNull { n ->
                val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
                val local = lp.linkAddresses.map { it.address.hostAddress.orEmpty() }.firstOrNull { it.startsWith("169.254.") }
                    ?: return@mapNotNull null
                Triple(n, lp.interfaceName.orEmpty(), local)
            }.sortedBy { it.second }
            val route = candidates.firstOrNull { it.third.startsWith("169.254.2.") }
                ?: candidates.firstOrNull() ?: error("No glasses USB network")
            return route.first.socketFactory.createSocket()
        }

        private fun run(s: Session) {
            var failures = 0
            var lastFailure: String? = null
            while (active(s)) {
                var lease: AuraConnectionManager.Lease? = null
                var socket: Socket? = null
                var produced = false
                try {
                    publish(s, ImuStatus("CONNECTING"))
                    val aura = manager.refresh()
                    if (aura.attached) lease = manager.acquire(AuraLinkPolicy.Service.IMU, AuraLinkPolicy.Kind.NCM)
                    val sock = lease?.socket ?: legacySocket()
                    socket = sock
                    register(s, sock, lease)
                    if (lease != null) manager.connect(lease) else {
                        sock.tcpNoDelay = true
                        sock.connect(InetSocketAddress(HOST, PORT), 1500)
                    }
                    sock.soTimeout = 500
                    publish(s, ImuStatus("TCP_CONNECTED"))
                    val parser = XrealImuParser()
                    val clock = ImuClock()
                    val health = ImuStreamHealth(System.nanoTime())
                    val input = sock.getInputStream()
                    val buf = ByteArray(4096)
                    var rateStart = System.nanoTime()
                    var count = 0L
                    var hz: Double? = null
                    while (active(s)) {
                        if (lease != null && !lease.current()) error("Aura network generation changed")
                        val n = try { input.read(buf) } catch (_: SocketTimeoutException) { 0 }
                        if (n < 0) error("IMU stream closed")
                        val now = System.nanoTime()
                        if (health.expired(now)) error("IMU watchdog: no valid reports for 2 seconds")
                        if (lease != null && !lease.current()) error("Aura network generation changed")
                        val fresh = if (n > 0) parser.feed(buf, n).filter { health.accept(it, now) } else emptyList()
                        if (now - rateStart >= 1_000_000_000L) {
                            hz = count * 1e9 / (now - rateStart)
                            count = 0
                            rateStart = now
                            if (lease != null) {
                                manager.refresh()
                                check(lease.current()) { "Aura route changed" }
                            }
                        }
                        if (fresh.isEmpty()) continue
                        produced = true
                        lastFailure = null
                        count += fresh.size
                        publish(s, ImuStatus("STREAMING", health.lastValidNs, hz))
                        val locals = clock.toLocal(LongArray(fresh.size) { fresh[it].deviceTimeNs }, now)
                        for ((i, sample) in fresh.withIndex()) {
                            if (!active(s) || (lease != null && !lease.current())) break
                            for ((client, token) in listeners(s)) {
                                runCatching { client.sample(token, sample, locals[i]) }.onFailure {
                                    Log.w("XrealImu", "Subscriber rejected IMU sample", it)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!active(s)) break
                    val message = e.message ?: e.javaClass.simpleName
                    publish(s, ImuStatus("RECOVERING"))
                    if (message != lastFailure) {
                        Log.w("XrealImu", message)
                        listeners(s).forEach { (client, token) -> runCatching { client.failure(token, message) } }
                        lastFailure = message
                    }
                } finally {
                    lease?.close()
                    runCatching { socket?.close() }
                    synchronized(lock) { if (session === s) { s.lease = null; s.socket = null } }
                }
                if (!active(s)) break
                if (produced) failures = 0
                val delay = ImuStreamHealth.backoffMs(failures)
                failures = (failures + 1).coerceAtMost(4)
                try { Thread.sleep(delay) } catch (_: InterruptedException) { break }
            }
        }
    }
}
