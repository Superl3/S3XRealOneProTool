package com.raphael.handmouse.aura

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Camera control research and hardware control may not compete on TCP control.
 * Only actual display mutations block DeX window changes; camera research does not. */
internal object AuraHardwareGate {
    val controlBusy=AtomicBoolean(false)
    val displayBusy=AtomicBoolean(false)
    val modeEpoch=AtomicLong(0)
}
