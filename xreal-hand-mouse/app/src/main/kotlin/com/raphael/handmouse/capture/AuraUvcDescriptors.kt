package com.raphael.handmouse.capture

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import com.raphael.handmouse.R

/** Read-only inspection of this USB enumeration. Does not open, claim or reconfigure it. */
internal fun auraUvcAvailability(device: UsbDevice): AuraCameraPolicy.UvcAvailability =
    AuraCameraPolicy.uvcAvailability((0 until device.interfaceCount).map { i ->
        val intf = device.getInterface(i)
        val bulkIn = (0 until intf.endpointCount).any { e ->
            val ep = intf.getEndpoint(e)
            ep.direction == UsbConstants.USB_DIR_IN && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK
        }
        AuraCameraPolicy.InterfaceShape(intf.interfaceClass, intf.interfaceSubclass, intf.alternateSetting, bulkIn)
    })

internal fun AuraCameraPolicy.UvcAvailability.failureResource(): Int = when (this) {
    AuraCameraPolicy.UvcAvailability.NOT_EXPOSED -> R.string.aura_direct_camera_unavailable
    AuraCameraPolicy.UvcAvailability.UNSUPPORTED_ENDPOINT -> R.string.aura_direct_unsupported_endpoint
    AuraCameraPolicy.UvcAvailability.BULK_CANDIDATE -> error("A bulk candidate is not a preflight failure")
}
