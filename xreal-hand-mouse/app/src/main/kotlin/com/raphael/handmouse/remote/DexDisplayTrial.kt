package com.raphael.handmouse.remote

/** Main-thread state machine for one explicitly requested display override. The injected clock and
 * command transport make deadline, delayed dispatch and recovery behavior testable without a phone. */
internal class DexDisplayTrial(
    private val target: () -> Target?,
    private val permission: () -> Boolean,
    private val otherBusy: () -> Boolean,
    private val command: (Array<String>, () -> Boolean, (Int, String) -> Unit) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val now: () -> Long,
    private val retain: (Trial) -> Boolean,
    private val forgetRecovery: () -> Unit,
    private val publish: (Status) -> Unit,
    private val changed: () -> Unit,
) {
    data class Target(val id: Int, val usbDeviceId: Int, val name: String,
                      val usbGeneration: Long = 0, val physicalModeId: Int = 0, val hardwareEpoch: Long = 0)
    data class Trial(val target: Target, val preset: DexDisplayOverrides.Preset,
                     val before: DexDisplayOverrides.Snapshot)
    enum class Message {
        BUSY, NO_TARGET, NO_PERMISSION, READING, READ_FAILED, CURRENT, SAVING, BEFORE_UNKNOWN,
        ALREADY_SET, SAVE_FAILED, CONFIRM, COMMAND_ERROR, NOT_APPLIED, MISMATCH, KEPT, NOTHING_TO_UNDO,
        RESTORING, RESTORE_READ_FAILED, ORIGINAL_VERIFIED, EXTERNAL_CHANGE, RESTORED, RESTORE_UNVERIFIED,
        DISCONNECTED, CONNECTION_CHANGED, TIMEOUT, TIMEOUT_FINISHED, ERROR, EXPIRED_WAITING, RECOVERY_FIRST,
    }
    data class Status(val message: Message, val snapshot: DexDisplayOverrides.Snapshot? = null,
                      val busy: Boolean = false, val confirming: Boolean = false,
                      val canUndo: Boolean = false, val secondsRemaining: Int? = null)
    private class Request { @Volatile var valid = true }
    private var request: Request? = null
    private var pending = false
    private var trial: Trial? = null
    private var uncertain = false
    private var confirming = false
    private var deadline = 0L
    private var confirmGeneration = 0
    private var operationGeneration = 0
    val busy get() = pending || request != null || confirming

    private fun status(message: Message, snapshot: DexDisplayOverrides.Snapshot? = null) {
        val remaining = if (confirming) ((deadline - now()).coerceAtLeast(0) + 999L) / 1000L else null
        publish(Status(message, snapshot, pending || request != null || (confirming && remaining == 0L),
            confirming && remaining != 0L, trial != null && !pending && request == null && remaining != 0L,
            remaining?.toInt()))
    }
    private fun matches(t: Target) = target() == t && t.id > 0
    private fun ready(mutating: Boolean): Target? {
        if (busy || otherBusy()) { status(Message.BUSY); return null }
        if (mutating && uncertain && trial != null) { status(Message.RECOVERY_FIRST); return null }
        val t = target()
        if (t == null || t.id <= 0) { status(Message.NO_TARGET); return null }
        if (!permission()) { status(Message.NO_PERMISSION); return null }
        return t
    }
    private fun fail(message: Message) {
        pending = false; confirming = false; confirmGeneration++; operationGeneration++
        uncertain = trial != null
        status(message); changed()
    }
    private fun forget() { trial = null; uncertain = false; forgetRecovery() }
    private fun exec(t: Target, args: Array<String>, next: (Int, String) -> Unit) {
        if (!matches(t) || !permission()) { fail(Message.CONNECTION_CHANGED); return }
        check(request == null) { "Only one display command may be in flight" }
        val ticket = Request()
        request = ticket
        later(20_000L) {
            if (request === ticket && ticket.valid) {
                // Invalidate dispatch, but retain the in-flight lease until the transport answers.
                // A watchdog must not permit a second trial while the first command can still run.
                ticket.valid = false
                fail(Message.TIMEOUT)
            }
        }
        try {
            command(args, { ticket.valid && matches(t) && permission() }) callback@ { code, output ->
                if (request !== ticket) return@callback
                request = null
                if (!ticket.valid) { status(Message.TIMEOUT_FINISHED); changed(); return@callback }
                ticket.valid = false
                if (!matches(t) || !permission()) { fail(Message.CONNECTION_CHANGED); return@callback }
                try { next(code, output) } catch (_: Exception) { fail(Message.ERROR) }
            }
        } catch (_: Exception) {
            ticket.valid = false; request = null; fail(Message.ERROR)
        }
    }
    private fun read(t: Target, next: (DexDisplayOverrides.Snapshot?) -> Unit) =
        exec(t, DexDisplayOverrides.query(t.id)) { code, output ->
            next(if (code == 0) DexDisplayOverrides.parse(output) else null)
        }

    fun inspect() {
        val t = ready(false) ?: return
        pending = true; status(Message.READING)
        read(t) { snapshot ->
            pending = false
            val a = trial
            if (snapshot != null && a != null && matches(a.target) &&
                DexDisplayOverrides.sameField(a.preset, a.before, snapshot)) forget()
            status(if (snapshot == null) Message.READ_FAILED else Message.CURRENT, snapshot)
            changed()
        }
    }
    fun start(preset: DexDisplayOverrides.Preset) {
        val t = ready(true) ?: return
        val operation = ++operationGeneration
        pending = true; status(Message.SAVING)
        read(t) readBefore@ { before ->
            if (before == null) { fail(Message.BEFORE_UNKNOWN); return@readBefore }
            if (DexDisplayOverrides.matches(preset, before)) {
                pending = false; status(Message.ALREADY_SET, before); changed(); return@readBefore
            }
            val a = Trial(t, preset, before)
            if (!retain(a)) { fail(Message.SAVE_FAILED); return@readBefore }
            trial = a; uncertain = false
            exec(t, DexDisplayOverrides.command(t.id, preset)) { code, _ ->
                later(600L) {
                    if (operation != operationGeneration || trial !== a || !pending) return@later
                    read(t) readActual@ { actual ->
                        if (actual != null && DexDisplayOverrides.matches(preset, actual)) {
                            pending = false
                            if (code != 0) { status(Message.COMMAND_ERROR); undo(); return@readActual }
                            confirming = true; deadline = now() + 15_000L
                            val confirmation = ++confirmGeneration
                            status(Message.CONFIRM, actual); changed()
                            confirmationTick(confirmation, actual)
                        } else if (actual != null && DexDisplayOverrides.sameField(preset, before, actual)) {
                            forget(); fail(Message.NOT_APPLIED)
                        } else fail(Message.MISMATCH)
                    }
                }
            }
        }
    }
    private fun confirmationTick(generation: Int, snapshot: DexDisplayOverrides.Snapshot) {
        later(minOf(1_000L, (deadline - now()).coerceAtLeast(1L))) {
            if (!confirming || generation != confirmGeneration) return@later
            if (!matches(trial?.target ?: return@later) || !permission()) {
                fail(Message.CONNECTION_CHANGED); return@later
            }
            if (now() >= deadline) {
                if (otherBusy()) {
                    status(Message.EXPIRED_WAITING)
                    later(250L) { if (confirming && generation == confirmGeneration) confirmationTick(generation, snapshot) }
                } else undo()
            } else {
                status(Message.CONFIRM, snapshot)
                confirmationTick(generation, snapshot)
            }
        }
    }
    fun keep() {
        if (!confirming) return
        // The handler may be delayed by a busy UI; a late Keep must not extend the real deadline.
        if (now() >= deadline) { if (!otherBusy()) undo() else status(Message.EXPIRED_WAITING); return }
        if (!matches(trial?.target ?: return) || !permission()) { fail(Message.CONNECTION_CHANGED); return }
        confirming = false; confirmGeneration++; uncertain = false
        status(Message.KEPT); changed()
    }
    fun undo() {
        val a = trial ?: run { status(Message.NOTHING_TO_UNDO); return }
        if (pending || request != null || otherBusy()) return
        confirming = false; confirmGeneration++
        if (!matches(a.target) || !permission()) { fail(Message.CONNECTION_CHANGED); return }
        val operation = ++operationGeneration
        pending = true; status(Message.RESTORING)
        read(a.target) readCurrent@ { current ->
            if (current == null) { fail(Message.RESTORE_READ_FAILED); return@readCurrent }
            if (DexDisplayOverrides.sameField(a.preset, a.before, current)) {
                forget(); pending = false; status(Message.ORIGINAL_VERIFIED, current); changed(); return@readCurrent
            }
            if (!DexDisplayOverrides.matches(a.preset, current)) {
                fail(Message.EXTERNAL_CHANGE); return@readCurrent
            }
            exec(a.target, DexDisplayOverrides.command(a.target.id, a.preset, a.before)) { _, _ ->
                later(600L) {
                    if (operation != operationGeneration || trial !== a || !pending) return@later
                    read(a.target) { result ->
                        if (result != null && DexDisplayOverrides.sameField(a.preset, a.before, result)) {
                            forget(); pending = false; status(Message.RESTORED, result); changed()
                        } else fail(Message.RESTORE_UNVERIFIED)
                    }
                }
            }
        }
    }
    fun detached() {
        if (trial == null && !busy) return
        request?.valid = false; request = null; trial = null
        fail(Message.DISCONNECTED)
    }
}
