package com.raphael.handmouse.remote

import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Re-check a queued command on its owner's thread immediately before the worker sends it.
 * A stopped or busy owner fails closed; a late main-thread runnable cannot revive the command. */
internal object CommandPreflight {
    fun check(
        post: (Runnable) -> Boolean,
        valid: () -> Boolean,
        timeoutMs: Long = 1_000L,
    ): Boolean {
        val task = FutureTask { runCatching(valid).getOrDefault(false) }
        return try {
            if (!post(task)) false else task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        } finally {
            task.cancel(false)
        }
    }
}
