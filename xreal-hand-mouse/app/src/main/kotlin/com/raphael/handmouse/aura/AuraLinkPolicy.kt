package com.raphael.handmouse.aura

/** Subnet labels are the observed SM-S937N/Aura mapping, not a USB descriptor proof. */
internal object AuraLinkPolicy {
    enum class Kind { NCM, ECM }
    enum class Service { IMU, RGB, SLAM, CONTROL }

    data class Address(val kind: Kind, val local: String, val peer: String)

    fun address(local: String): Address? {
        val parts = local.split('.')
        if (parts.size != 4 || parts[0] != "169" || parts[1] != "254") return null
        val host = parts[3].toIntOrNull() ?: return null
        if (host !in 2..254 || parts[3] != host.toString()) return null
        val kind = when (parts[2]) {
            "2" -> Kind.NCM
            "1" -> Kind.ECM
            else -> return null
        }
        return Address(kind, local, "169.254."+parts[2]+".1")
    }

    /** Never treat VPN with underlying USB/Ethernet transport as a direct glasses route. */
    fun eligibleTransport(ethernet:Boolean,usb:Boolean,vpn:Boolean):Boolean =
        !vpn && (ethernet || usb)

    // Preserve the established IMU route. ECM is diagnostic only until actual IMU reports prove it.
    fun permitted(service: Service, kind: Kind): Boolean =
        service != Service.IMU || kind == Kind.NCM

    fun port(service: Service): Int = when (service) {
        Service.IMU -> 52998
        Service.RGB -> 52995
        Service.SLAM -> 52997
        Service.CONTROL -> 52999
    }
}
