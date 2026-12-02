package com.raphael.handmouse.remote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class CommandPreflightTest {
    @Test fun invalidationWhileQueuedPreventsExecution() {
        val valid = AtomicBoolean(true)
        val queued = AtomicReference<Runnable>()
        val posted = CountDownLatch(1)
        val result = AtomicBoolean(true)
        val worker = Thread {
            result.set(CommandPreflight.check({ queued.set(it); posted.countDown(); true }, valid::get))
        }
        worker.start()
        assertTrue(posted.await(1, TimeUnit.SECONDS))
        valid.set(false) // a detach, new display, or expired UI operation before dispatch
        queued.get().run()
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertFalse(result.get())
    }

    @Test fun stalledOwnerCannotReviveExpiredCommand() {
        var queued: Runnable? = null
        var checks = 0
        assertFalse(CommandPreflight.check({ queued = it; true }, { checks++; true }, timeoutMs = 5))
        queued!!.run()
        assertEquals(0, checks)
    }

    @Test fun liveOwnerAllowsExecutionAndFailuresDenyIt() {
        assertTrue(CommandPreflight.check({ it.run(); true }, { true }))
        assertFalse(CommandPreflight.check({ false }, { true }))
        assertFalse(CommandPreflight.check({ it.run(); true }, { error("display vanished") }))
    }
}
