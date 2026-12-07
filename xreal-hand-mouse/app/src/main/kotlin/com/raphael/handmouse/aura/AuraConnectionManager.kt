package com.raphael.handmouse.aura

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.raphael.handmouse.capture.AuraCameraPolicy
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Process-scoped ownership of direct-Aura USB networking. Never changes the default network,
 * display, USB configuration or routing table. Each service owns one independently bound socket.
 * Route choices are explicit; TCP connect is not proof of a stream. No automatic ECM IMU fallback.
 */
internal class AuraConnectionManager private constructor(context: Context) {
    companion object {
        @Volatile private var instance: AuraConnectionManager? = null
        fun get(context: Context): AuraConnectionManager = instance ?: synchronized(this) {
            instance ?: AuraConnectionManager(context.applicationContext).also { instance = it }
        }
    }

    data class Route(val network: Network, val iface: String, val address: AuraLinkPolicy.Address)
    data class State(val generation: Long, val device: String?, val routes: List<Route>, val uvc: Boolean) {
        val attached: Boolean get() = device != null
    }

    inner class Lease internal constructor(
        val generation: Long, val service: AuraLinkPolicy.Service, val route: Route, val socket: Socket
    ) : AutoCloseable {
        fun current(): Boolean = synchronized(lock) {
            state.generation == generation && leases[service] === this
        }
        override fun close() {
            synchronized(lock) {
                if (leases[service] === this) leases.remove(service)
                runCatching { socket.close() }
            }
        }
    }

    private val app = context.applicationContext
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val usb = app.getSystemService(UsbManager::class.java)
    private val lock = Any()
    private var state = State(0, null, emptyList(), false)
    private val leases = mutableMapOf<AuraLinkPolicy.Service, Lease>()
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { refresh() }
        override fun onLost(network: Network) {
            synchronized(lock) {
                if (state.routes.any { it.network == network }) {
                    AuraDiagnostics.event(app,AuraDiagnostics.Event.WIRED_ROUTE_LOST)
                    invalidateLocked()
                }
            }
            refresh()
        }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { refresh() }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) { refresh() }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            if (!AuraCameraPolicy.isAura(d.vendorId, d.productId)) return
            AuraDiagnostics.event(app,if(intent.action==UsbManager.ACTION_USB_DEVICE_DETACHED)
                AuraDiagnostics.Event.USB_DETACHED else AuraDiagnostics.Event.USB_ATTACHED)
            synchronized(lock) { invalidateLocked() }
            refresh()
        }
    }

    init {
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities()
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_USB).build(), callback)
        }
        runCatching {
            app.registerReceiver(receiver, IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, Context.RECEIVER_NOT_EXPORTED)
        }
        refresh()
    }

    private fun invalidateLocked() {
        state = State(state.generation + 1, null, emptyList(), false)
        val old = leases.values.toList()
        leases.clear()
        old.forEach { runCatching { it.socket.close() } }
    }

    @Suppress("DEPRECATION")
    fun refresh(): State = synchronized(lock) {
        val devices = runCatching { usb.deviceList.values.filter { AuraCameraPolicy.isAura(it.vendorId, it.productId) } }
            .getOrDefault(emptyList())
        // Ambiguous device identity is not a target.
        val d = devices.singleOrNull()
        val identity = d?.let { it.deviceName + "#" + it.deviceId }
        val routes = if (identity == null) emptyList() else runCatching {
            cm.allNetworks.flatMap { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@flatMap emptyList()
                if (!AuraLinkPolicy.eligibleTransport(
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_USB),
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))) return@flatMap emptyList()
                val lp = cm.getLinkProperties(n) ?: return@flatMap emptyList()
                val iface = lp.interfaceName ?: return@flatMap emptyList()
                lp.linkAddresses.mapNotNull { link ->
                    val ip = link.address as? Inet4Address ?: return@mapNotNull null
                    val address = AuraLinkPolicy.address(ip.hostAddress.orEmpty()) ?: return@mapNotNull null
                    Route(n, iface, address)
                }
            }.distinct().sortedWith(compareBy<Route> { it.address.kind }.thenBy { it.network.networkHandle }.thenBy { it.address.local })
        }.getOrDefault(emptyList())
        val uvc = d?.let { device ->
            (0 until device.interfaceCount).any {
                val i = device.getInterface(it)
                i.interfaceClass == 14 && i.interfaceSubclass == 2
            }
        } ?: false
        if (identity != state.device || routes != state.routes || uvc != state.uvc) {
            invalidateLocked()
        }
        state = State(state.generation, identity, routes, uvc)
        state
    }

    /** Explicit route; ambiguous same-kind routes are rejected. Socket is published before connect
     * so an unplug/network generation change can cancel a connection in progress. */
    fun acquire(service: AuraLinkPolicy.Service, kind: AuraLinkPolicy.Kind): Lease {
        require(AuraLinkPolicy.permitted(service, kind)) { "Unverified route for service" }
        return synchronized(lock) {
            val current = refresh()
            check(current.attached) { "Aura unavailable" }
            val route = current.routes.filter { it.address.kind == kind }.singleOrNull()
                ?: error("No unique "+kind+" route")
            check(service !in leases) { "Service already has an owner: "+service }
            val socket = route.network.socketFactory.createSocket()
            try {
                socket.bind(InetSocketAddress(route.address.local, 0))
                Lease(current.generation, service, route, socket).also { leases[service] = it }
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
    }

    fun connect(lease: Lease, timeoutMs: Int = 1500) {
        check(lease.current()) { "Stale Aura connection" }
        lease.socket.tcpNoDelay = true
        lease.socket.connect(InetSocketAddress(lease.route.address.peer, AuraLinkPolicy.port(lease.service)), timeoutMs)
        check(lease.current()) { "Aura route changed during connect" }
    }
}
