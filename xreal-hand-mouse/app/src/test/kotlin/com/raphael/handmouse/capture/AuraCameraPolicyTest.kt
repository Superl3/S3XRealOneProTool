package com.raphael.handmouse.capture

import org.junit.Assert.*
import org.junit.Test

class AuraCameraPolicyTest {
    @Test fun hostAndDeviceIdentity() {
        assertTrue(AuraCameraPolicy.isAura(0x3318, 0x043a))
        assertFalse(AuraCameraPolicy.isAura(0x3318, 0x0436))
        assertTrue(AuraCameraPolicy.isPuck("Google", "Aura"))
        assertTrue(AuraCameraPolicy.isPuck("Google", "Android XR Puck"))
        assertFalse(AuraCameraPolicy.isPuck("samsung", "SM-S937N"))
        assertFalse(AuraCameraPolicy.isPuck("Google", "Pixel"))
    }

    @Test fun legacyUsbConfigurationNeverTargetsAuraOrAnUnknownProduct() {
        assertTrue(AuraCameraPolicy.permitsLegacyCameraControl(0x3318, 0x0436))
        assertFalse(AuraCameraPolicy.permitsLegacyCameraControl(0x3318, 0x043a))
        assertFalse(AuraCameraPolicy.permitsLegacyCameraControl(0x3318, 0x0437))
        assertFalse(AuraCameraPolicy.permitsLegacyCameraControl(0x1234, 0x0436))
    }

    private fun iface(id: Int, cls: Int = 14, sub: Int = 2) =
        byteArrayOf(9, 4, id.toByte(), 0, 1, cls.toByte(), sub.toByte(), 0, 0)
    private fun mjpeg(index: Int) = byteArrayOf(7, 0x24, 6, index.toByte(), 1, 0, 1)
    private fun hevc(index: Int, fourcc: String = "HEVC") = ByteArray(28).apply {
        this[0] = 28; this[1] = 0x24; this[2] = 0x10; this[3] = index.toByte()
        fourcc.toByteArray().copyInto(this, 5)
    }
    private fun frame(sub: Int, index: Int, w: Int, h: Int, vararg intervals: Int) =
        ByteArray(26 + intervals.size * 4).apply {
            this[0] = size.toByte(); this[1] = 0x24; this[2] = sub.toByte(); this[3] = index.toByte()
            this[5] = w.toByte(); this[6] = (w shr 8).toByte()
            this[7] = h.toByte(); this[8] = (h shr 8).toByte()
            this[if (sub == 7) 25 else 21] = intervals.size.toByte()
            intervals.forEachIndexed { i, value -> for (j in 0..3) this[26 + 4 * i + j] = (value ushr (8 * j)).toByte() }
        }

    @Test fun parsesDeclaredCodecAndNearestThirtyFpsOnlyOnSelectedInterface() {
        val bytes = iface(3) + mjpeg(1) + frame(7, 1, 1080, 1920, 333333) +
            frame(7, 2, 1920, 1080, 166666, 333333) +
            hevc(2) + frame(0x11, 1, 1920, 1080, 333333) +
            hevc(3, "H264") + frame(0x11, 1, 1280, 720, 333333) +
            iface(4) + mjpeg(9) + frame(7, 1, 1920, 1080, 333333)
        val modes = AuraCameraPolicy.modes(bytes, 3)
        assertEquals(listOf(1, 2), modes.map { it.format })
        assertTrue(modes.all { it.interval100ns == 333333 })
        assertEquals(2, AuraCameraPolicy.order(modes, true, false).first().format)
        assertEquals(1, AuraCameraPolicy.order(modes, false, false).first().format)
    }

    @Test fun malformedDescriptorsAndUnknownModesFailClosed() {
        assertTrue(AuraCameraPolicy.modes(byteArrayOf(100, 4, 0), 0).isEmpty())
        assertTrue(AuraCameraPolicy.modes(iface(3) + hevc(1, "YUY2") + frame(0x11, 1, 1280, 720, 333333), 3).isEmpty())
        assertTrue(AuraCameraPolicy.modes(iface(3) + mjpeg(1) + frame(7, 1, 1280, 720), 3).isEmpty())
    }
}
