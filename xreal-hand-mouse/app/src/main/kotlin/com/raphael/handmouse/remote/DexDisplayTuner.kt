package com.raphael.handmouse.remote

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.raphael.handmouse.R
import java.util.UUID

/** Android adapter for the testable trial controller. Recovery text is committed before mutation.
 * It is an instruction for a human, never an automatic mutation of a reconnected display. */
internal class DexDisplayTuner(
    private val context: Context,
    target: () -> Target?, bridge: () -> RemoteShellBridge,
    otherBusy: () -> Boolean, private val modeInfo: () -> String,
    onChanged: () -> Unit,
) {
    data class Target(val id: Int, val usbDeviceId: Int, val name: String,
                      val usbGeneration: Long = 0, val physicalModeId: Int = 0, val hardwareEpoch: Long = 0)
    private val prefs = context.getSharedPreferences("dex_display_trial_recovery", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var ownedRecoveryToken: String? = null
    private fun recoveryNotes() = DexRecoveryJournal.Notes(prefs.getString("manual", null),
        prefs.getString("manual_owner", null), prefs.getStringSet("manual_previous", emptySet()).orEmpty().toSet())
    private fun editRecovery(notes: DexRecoveryJournal.Notes) = prefs.edit()
        .putString("manual", notes.current).putString("manual_owner", notes.owner)
        .putStringSet("manual_previous", notes.previous)
    private fun recoveryText(): String {
        val notes = recoveryNotes()
        val parts = mutableListOf<String>()
        notes.current?.let { parts += it }
        if (notes.previous.isNotEmpty()) {
            parts += context.getString(R.string.dex_tune_previous_recovery)
            parts += notes.previous.sorted().mapIndexed { index, note -> "${index + 1}. $note" }
        }
        return parts.joinToString("\n")
    }
    init {
        // The singleton can outlive an accessibility-service instance within the same process.
        // A replacement controller must not inherit its old busy/confirmation buttons.
        DexTuneUiState.publish(DexTuneUiState.State())
    }
    private val controller = DexDisplayTrial(
        target = { target()?.let { DexDisplayTrial.Target(it.id, it.usbDeviceId, it.name, it.usbGeneration, it.physicalModeId, it.hardwareEpoch) } },
        permission = { bridge().permissionGranted }, otherBusy = otherBusy,
        command = { args, valid, result -> bridge().runCommandIf(args, valid, result) },
        later = { delay, action -> handler.postDelayed({ action() }, delay) },
        now = SystemClock::elapsedRealtime,
        retain = { trial ->
            val args = DexDisplayOverrides.command(trial.target.id, trial.preset, trial.before)
            val command = "adb shell " + args.drop(1).dropLast(1).joinToString(" ", "wm ") + " <Aura ID>"
            val token = UUID.randomUUID().toString()
            val notes = DexRecoveryJournal.retain(recoveryNotes(), ownedRecoveryToken, token,
                context.getString(R.string.dex_tune_recovery, command))
            editRecovery(notes).commit().also { if (it) ownedRecoveryToken = token }
        },
        forgetRecovery = {
            editRecovery(DexRecoveryJournal.clearOwned(recoveryNotes(), ownedRecoveryToken)).apply()
            ownedRecoveryToken = null
        },
        publish = { state ->
            val message = if (state.message == DexDisplayTrial.Message.NO_PERMISSION) bridge().permissionHint()
                else message(state)
            val detail = state.snapshot?.let { snapshot ->
                "\n" + modeInfo() + "\n" + context.getString(R.string.dex_tune_snapshot,
                    snapshot.baseSize.toString(), snapshot.size?.toString() ?: context.getString(R.string.dex_tune_none),
                    snapshot.baseDpi, snapshot.dpi?.toString() ?: context.getString(R.string.dex_tune_none))
            }.orEmpty()
            val note = recoveryText().takeIf { it.isNotEmpty() }?.let { "\n$it" }.orEmpty()
            DexTuneUiState.publish(DexTuneUiState.State(message + detail + note, state.busy,
                state.confirming, state.canUndo, state.secondsRemaining))
            Log.i("DexDisplayTune", state.message.name)
        },
        changed = onChanged,
    )
    val busy get() = controller.busy
    fun inspect() = controller.inspect()
    fun start(preset: DexDisplayOverrides.Preset) = controller.start(preset)
    fun keep() = controller.keep()
    fun undo() = controller.undo()
    fun detached() {
        controller.detached()
        ownedRecoveryToken = null
    }
    fun showRecovery() {
        val note = recoveryText()
        if (!busy && note.isNotEmpty()) {
            DexTuneUiState.publish(DexTuneUiState.value.copy(message = context.getString(R.string.dex_tune_saved_recovery) + "\n" + note))
        }
    }
    private fun message(state: DexDisplayTrial.Status): String = when (state.message) {
        DexDisplayTrial.Message.CONFIRM -> context.getString(R.string.dex_tune_confirm, state.secondsRemaining ?: 0)
        else -> context.getString(when (state.message) {
            DexDisplayTrial.Message.BUSY -> R.string.dex_tune_busy
            DexDisplayTrial.Message.NO_TARGET -> R.string.dex_tune_no_target
            DexDisplayTrial.Message.NO_PERMISSION -> R.string.dex_tune_no_permission
            DexDisplayTrial.Message.READING -> R.string.dex_tune_reading
            DexDisplayTrial.Message.READ_FAILED -> R.string.dex_tune_read_failed
            DexDisplayTrial.Message.CURRENT -> R.string.dex_tune_current
            DexDisplayTrial.Message.SAVING -> R.string.dex_tune_saving
            DexDisplayTrial.Message.BEFORE_UNKNOWN -> R.string.dex_tune_before_unknown
            DexDisplayTrial.Message.ALREADY_SET -> R.string.dex_tune_already_set
            DexDisplayTrial.Message.SAVE_FAILED -> R.string.dex_tune_save_failed
            DexDisplayTrial.Message.COMMAND_ERROR -> R.string.dex_tune_command_error
            DexDisplayTrial.Message.NOT_APPLIED -> R.string.dex_tune_not_applied
            DexDisplayTrial.Message.MISMATCH -> R.string.dex_tune_mismatch
            DexDisplayTrial.Message.KEPT -> R.string.dex_tune_kept
            DexDisplayTrial.Message.NOTHING_TO_UNDO -> R.string.dex_tune_nothing_to_undo
            DexDisplayTrial.Message.RESTORING -> R.string.dex_tune_restoring
            DexDisplayTrial.Message.RESTORE_READ_FAILED -> R.string.dex_tune_restore_read_failed
            DexDisplayTrial.Message.ORIGINAL_VERIFIED -> R.string.dex_tune_original_verified
            DexDisplayTrial.Message.EXTERNAL_CHANGE -> R.string.dex_tune_external_change
            DexDisplayTrial.Message.RESTORED -> R.string.dex_tune_restored
            DexDisplayTrial.Message.RESTORE_UNVERIFIED -> R.string.dex_tune_restore_unverified
            DexDisplayTrial.Message.DISCONNECTED -> R.string.dex_tune_disconnected
            DexDisplayTrial.Message.CONNECTION_CHANGED -> R.string.dex_tune_connection_changed
            DexDisplayTrial.Message.TIMEOUT -> R.string.dex_tune_timeout
            DexDisplayTrial.Message.TIMEOUT_FINISHED -> R.string.dex_tune_timeout_finished
            DexDisplayTrial.Message.ERROR -> R.string.dex_tune_error
            DexDisplayTrial.Message.EXPIRED_WAITING -> R.string.dex_tune_expired_waiting
            DexDisplayTrial.Message.RECOVERY_FIRST -> R.string.dex_tune_recovery_first
            DexDisplayTrial.Message.CONFIRM -> R.string.dex_tune_confirm
        })
    }
}
