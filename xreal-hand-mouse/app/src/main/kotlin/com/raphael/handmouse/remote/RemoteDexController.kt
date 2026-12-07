package com.raphael.handmouse.remote

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.raphael.handmouse.R
import com.raphael.handmouse.input.GestureInjector
import com.raphael.handmouse.input.WindowController
import com.raphael.handmouse.overlay.CursorOverlay
import com.raphael.handmouse.overlay.DisplaySelection
import com.raphael.handmouse.tracking.DisplayBounds
import kotlin.math.roundToInt

/**
 * Carries out the Remote panel's actions on the selected DeX display, with one of two cursors
 * (spec 2026-11-17, section E):
 * - **System cursor**: while [RemoteDockPrefs.systemCursor] is on, a DeX display is selected and
 *   holds the system mouse pointer ([PointerDisplayCheck]), the shell bridge's virtual uinput mouse is open
 *   ([RemoteShellBridge.mouseReady]), its input device exists ([VirtualMouseDeviceWatch]) and no
 *   display-mismatch fallback was taken in this display session, motion, clicks, drags and the
 *   wheel go to the DeX system cursor as mouse events ([SystemMouseEncoder] →
 *   [RemoteShellBridge.mouseEvents]). The window buttons aim at the cursor position
 *   [systemCursor] tracked (the active window without one).
 * - **Overlay cursor** (sections A–D): the app's [CursorOverlay] and [GestureInjector]. It serves
 *   whenever the system cursor is not usable (no Shizuku, the mouse not open yet or its device
 *   gone, not a DeX desktop display, switched off).
 *
 * A held drag stays on the cursor it began with. The virtual mouse opens when a display is
 * selected with the mode on, and closes (a held system drag is released first) when the display
 * goes away, the mode is switched off, the fallback is taken, or [destroy] runs. A failed open is
 * retried only as [SystemMouseRetry] allows. Main thread.
 *
 * Every virtual-mouse batch carries its [MouseSource]: the shell drops air-mouse ([MouseSource.AIR])
 * motion for a moment after a finger lands on the phone, because Android's accessibility input filter
 * cancels a touch when another device's event lands in it (spec section O). Pad input, and air motion
 * that moves a held drag, are [MouseSource.PAD].
 *
 * While the panel is open with the system cursor switched on, the touchscreen's raw frames read by
 * the shell service feed the panel's touchpad ([updateRawTouches]), since that filter never sees
 * them; without them (no Shizuku, no readable touchscreen) the window's touch events do.
 *
 * A touchpad press ([padPress]) captures the air mouse's motion instead of dropping it: a tap
 * discards it and clicks where the press began; a long-press drag presses the button there and then
 * replays it; a stroke or more fingers drop it and keep the air mouse still until the press +
 * [RemoteControlMath.TAP_MAX_MS]. Each press's outcome is logged with what the air held.
 *
 * While the air mouse runs with [RemoteDockPrefs.headCompensation] on, a [HeadMotionSource] feeds
 * it the glasses' head rates. [showKeyboard] lets the soft keyboard show next to a hardware one
 * (the mode before is restored by [destroy]).
 *
 * Diagnostics (spec 2026-11-17 section J, items 1 and 2): every panel action is logged with its
 * outcome; system-cursor moves are counted and logged once per second, and a move that takes the
 * overlay path although [RemoteDockPrefs.systemCursor] is on logs why, at most once per second.
 */
class RemoteDexController(
    private val service: AccessibilityService,
    private val cursor: CursorOverlay,
    private val gestures: GestureInjector,
    /** Closes the window under the cursor (the same path as the palm menu and voice "닫기"). */
    private val windowController: WindowController,
    private val selectionProvider: () -> DisplaySelection?,
    /** Position of the system (DeX) cursor from observed mouse events; stays unknown unless it can be enabled. */
    private val systemCursor: SystemCursorTracker,
    /** The window the system cursor last hovered; how the window buttons aim when [systemCursor] cannot be enabled. */
    private val hoverTarget: HoverTargetTracker,
    /** Called on every touchpad pointer event so hand tracking yields the cursor and injector;
     * the argument is whether a Remote drag is held (the hand stays off until it ends). */
    private val onPointerInput: (holding: Boolean) -> Unit = {},
) : RemoteActions {
    private val logTag = "RemoteDexController"
    private val prefs = RemoteDockPrefs(service)
    private val windows = RemoteWindowActions(service, gestures)

    /** Shared by Back/Home and the virtual mouse; made on first use, destroyed with the display. */
    private var shell: RemoteShellBridge? = null
    private val airMouse = AirMouse(service) { dx, dy -> moveCursorBy(dx, dy, fromAir = true) }

    /** The glasses IMU for head compensation of the air mouse; made on first use. */
    private var head: HeadMotionSource? = null

    /** [head] was started (successfully or not) for the air mouse running now; cleared by [stopHeadMotion]. */
    private var headAttempted = false

    /** [head] started and feeds [airMouse]. */
    private var headStarted = false

    /** The head liveness last reported to the panel; it is told again when this changes. */
    private var reportedHeadLive = false

    /** When [head] was last seen live (uptime ms); [headMotionLive] bridges short gaps with it. */
    private var headLiveSeenAt = 0L

    /** While [headStarted]: tells the panel when the glasses IMU comes alive or goes quiet. */
    private val headLiveCheck = object : Runnable {
        override fun run() {
            if (!headStarted) return
            notifyHeadLiveIfChanged()
            mainHandler.postDelayed(this, HEAD_LIVE_CHECK_MS)
        }
    }

    /** The soft keyboard show mode before [showKeyboard] changed it; [destroy] restores it. */
    private var savedKeyboardShowMode: Int? = null

    // Diagnostics (spec J): when each rate-limited kind last logged, and the system-cursor move
    // counts of the current one-second window (flushed by moveStatsFlush).
    private val diagLoggedAt = HashMap<String, Long>()
    private var moveSent = 0
    private var moveDropped = 0
    private var moveSubPixel = 0
    private var movesFromPad = 0
    private var movesFromAir = 0
    private var moveStatsPending = false
    private val moveStatsFlush = Runnable { flushMoveStats() }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val encoder = SystemMouseEncoder()
    private val displayManager = service.getSystemService(DisplayManager::class.java)

    /** Whether the virtual mouse's input device exists; followed while an open is wanted. */
    private val mouseDevice = VirtualMouseDeviceWatch(service) { onMouseDeviceChanged(it) }

    /** Display of the current display session; the fallback and a failed open last one session. */
    private var sessionDisplayId: Int? = null

    /** The virtual mouse's events landed on another display: overlay cursor until the session ends. */
    private var displayFallback = false
    private var mismatchCount = 0
    private var lastCheckedOurs: SystemCursorTracker.Sample? = null

    /** Bumped by every open and stop: the answer to an older open is ignored. */
    private var openRequest = 0

    /** An open is under way: waiting for the shell's answer, or then for the input device. */
    private var openPending = false

    /** The shell answered "ok" and the open now waits for [mouseDevice] (or [MOUSE_DEVICE_WAIT_MS]). */
    private var awaitingDevice = false

    /** An open was sent since the last stop, so the shell may hold a mouse to close. */
    private var mouseRequested = false

    /**
     * Why the last open in this display session failed, or null. It is retried only as
     * [SystemMouseRetry] allows (never after a shell error) until the session or the toggle changes.
     */
    private var openFailure: MouseOpenResult? = null
    private var trackerTried = false
    private var lastMouseCheckAt = 0L

    /** The mode the panel last rendered; it re-renders when this changes. */
    private var reportedSystemMode = false

    /** Bumped to cancel a recenter still waiting for its next step (touchpad motion does too). */
    private var recenterGeneration = 0

    /**
     * One `dumpsys input` ([SystemCursorQuery]) runs at a time on the shell's single worker; callers
     * that come while it runs wait for the next one, which starts after it ([querySystemCursor]).
     */
    private var cursorQueryRunning = false
    private val cursorQueryWaiters = ArrayList<Pair<Int, (SystemCursorQuery.Snapshot?) -> Unit>>()

    /** Bumped by [dropShell]: the answer of a query sent to a destroyed bridge is ignored. */
    private var cursorQueryEpoch = 0

    /**
     * A window button waits for its cursor reading (at most [WINDOW_ACTION_SHELL_WAIT_MS]); further
     * window buttons are ignored meanwhile.
     */
    private var windowActionPending = false
    private var windowMutationBusy = false
    // A timeout is not proof that a dispatched shell command stopped. Retain the lease on this bridge.
    private var anchorCommandLease: Any? = null
    private val anchorHistory=AnchorUndoHistory()
    private val anchorEdits=AnchorQuickMemory()
    private val anchorAuto=AnchorAutoTracker()
    private var autoConfig=AnchorAutoStore.config(service)
    private var autoReadBusy=false
    private var autoStableFingerprint:List<DexTasks.Task>?=null
    private var autoEpoch=0
    private var autoDestroyed=false
    private val autoTick=object:Runnable {
        override fun run() {
            if(autoDestroyed || autoConfig.mode==AnchorAutoPolicy.Mode.OFF || selectionProvider()==null)return
            scanAnchorAuto()
            mainHandler.postDelayed(this,1500L)
        }
    }

    internal fun anchorAutoConfig()=autoConfig
    internal fun configureAnchorAuto(config:AnchorAutoPolicy.Config) {
        if(config==autoConfig)return
        autoConfig=config
        AnchorAutoStore.configure(service,config)
        resetAnchorAuto()
        scheduleAnchorAuto()
    }
    private fun resetAnchorAuto() {
        autoEpoch++
        autoReadBusy=false
        autoStableFingerprint=null
        anchorAuto.reset()
    }
    private fun scheduleAnchorAuto() {
        mainHandler.removeCallbacks(autoTick)
        if(!autoDestroyed && autoConfig.mode!=AnchorAutoPolicy.Mode.OFF && selectionProvider()!=null)
            mainHandler.postDelayed(autoTick,400L)
    }
    private fun scanAnchorAuto() {
        if(autoReadBusy || windowOperationInProgress || anchorMenuOpen || zonePicker!=null ||
            !panel.autoPlacementAllowed() || padPressAt!=null) return
        val config=autoConfig
        val token=autoEpoch
        autoReadBusy=true
        fun current()=token==autoEpoch && config==autoConfig && !autoDestroyed
        fun idle()=current() && panel.autoPlacementAllowed() && !anchorMenuOpen &&
            !windowOperationInProgress && padPressAt==null
        val accepted=readAnchorSnapshot(interactive=false) { w ->
            if(!current())return@readAnchorSnapshot
            if(w==null) {autoReadBusy=false;anchorAuto.reset();autoStableFingerprint=null;return@readAnchorSnapshot}
            if(!idle()) {autoReadBusy=false;return@readAnchorSnapshot}
            val observed=anchorAuto.observe(w)
            fun handle(proof:com.raphael.handmouse.aura.AuraModeEvidence.Proof?) {
                if(!current())return
                autoReadBusy=false
                if(!idle())return
                val detected=proof?.let { AnchorQuickPolicy.profile(it.mode) }
                val profile=config.effective(detected)
                if(profile==null) {
                    // Never fall back to a manual profile when Follow is enabled. Consume
                    // this candidate once, not an unexpected delayed move minutes later.
                    observed.candidates.forEach { anchorAuto.consume(it,true) }
                    autoStableFingerprint=observed.stable
                    return
                }
                fun proofCurrent()=!config.followHardware || proof?.valid(SystemClock.elapsedRealtime(),
                    com.raphael.handmouse.aura.AuraModeProbe.key(service,w.target.id))==true
                if(tuneTarget()!=w.target || !proofCurrent()) {
                    anchorAuto.reset();autoStableFingerprint=null;return
                }
                observed.stable.forEach { AnchorAutoStore.remember(service,profile,w,it) }
                autoStableFingerprint=observed.stable
                val task=observed.candidates.firstOrNull() ?: return
                val slots=(0..1).map { AnchorPresetStore.read(service,profile,it) }
                val last=AnchorAutoStore.read(service,profile,AnchorAutoPolicy.pkg(task),w.work)
                val action=AnchorAutoPolicy.newTask(w,task,config,slots,last)
                anchorAuto.consume(task,preserveMemory=last!=null)
                if(action==null)return
                applyAnchorPlacement(w,action,quiet=true,rememberProfile=profile,autoStart={
                    current() && panel.autoPlacementAllowed() && padPressAt==null && proofCurrent()
                }) { _,_ -> Unit }
            }
            if(config.followHardware) {
                // A new task always needs a fresh hardware read, even at unchanged 3840x1080.
                // Stable unchanged geometry alone never causes continuous control RPC traffic.
                if(observed.candidates.isEmpty() && autoStableFingerprint==observed.stable) {
                    autoReadBusy=false;return@readAnchorSnapshot
                }
                if(!readAuraMode(w.target,::handle))handle(null)
            } else handle(null)
        }
        if(!accepted && token==autoEpoch){autoReadBusy=false;anchorAuto.reset();autoStableFingerprint=null}
    }

    private fun readAuraMode(target:DexDisplayTuner.Target,
                            complete:(com.raphael.handmouse.aura.AuraModeEvidence.Proof?)->Unit):Boolean {
        if(windowOperationInProgress || tuneTarget()!=target)return false
        val key=com.raphael.handmouse.aura.AuraModeProbe.key(service,target.id) ?: return false
        if(key.generation!=target.usbGeneration || key.epoch!=target.hardwareEpoch || key.modeId!=target.physicalModeId)return false
        return com.raphael.handmouse.aura.AuraModeProbe.start(service,key) { proof ->
            complete(proof?.takeIf { !autoDestroyed && !windowOperationInProgress && tuneTarget()==target })
        }
    }

    /** Inspect actual installed audio APIs and visible-task UID matches, without gain writes.
     * No package list or UID is included in diagnostics. Shared/unknown UIDs are skipped. */
    internal fun inspectZoneAudio(complete:(com.raphael.handmouse.audio.ZoneAudioProbeReport?)->Unit):Boolean {
        if(windowOperationInProgress || !anchorMenuAvailable())return false
        val bridge=shellBridge()
        if(!bridge.permissionGranted)return false
        val epoch=windowMutationEpoch
        val target=tuneTarget() ?: return false
        var done=false
        fun finish(report:com.raphael.handmouse.audio.ZoneAudioProbeReport?) {
            if(done)return
            done=true;complete(report)
        }
        fun live()=!done && !autoDestroyed && bridge.permissionGranted && shell===bridge &&
            windowMutationEpoch==epoch && tuneTarget()==target && !windowOperationInProgress
        mainHandler.postDelayed({ finish(null) },12_000L)
        val accepted=readAnchorSnapshot(interactive=false) { w ->
            if(w==null || !live() || w.target!=target) {finish(null);return@readAnchorSnapshot}
            val pm=service.packageManager
            val packages=w.tasks.map { AnchorAutoPolicy.pkg(it) }.distinct()
            val uids=if(packages.size>2) intArrayOf() else packages.mapNotNull { pkg ->
                runCatching {
                    val uid=pm.getApplicationInfo(pkg,0).uid
                    uid.takeIf { it>=10000 && pm.getPackagesForUid(it)?.toList()==listOf(pkg) }
                }.getOrNull()
            }.distinct().toIntArray()
            bridge.probeZoneAudio(uids,::live) { code,out ->
                finish(if(code==0 && live()) com.raphael.handmouse.audio.ZoneAudioProbeReport.decode(out) else null)
            }
        }
        if(!accepted) {done=true;return false}
        return true
    }

    internal fun detectAuraProfile(complete:(AnchorQuickPolicy.Profile?)->Unit):Boolean {
        val target=tuneTarget() ?: return false
        return readAuraMode(target) { proof -> complete(proof?.let { AnchorQuickPolicy.profile(it.mode) }) }
    }
    internal fun anchorUndo(w:AnchorWorkspace,id:Int)=anchorHistory.undo(w,id)
    internal fun anchorEdit(w:AnchorWorkspace,id:Int)=anchorEdits.resolve(w,id)
    private fun clearAnchorHistory(){anchorHistory.clear();anchorEdits.clear()}
    private var windowMutationEpoch = 0
    private val fovSession = FovZoneSession()
    private class ZonePicker(
        val epoch: Int, val display: DisplaySelection, val work: DexTasks.Bounds,
        val density: Int, val config: FovZones.Config, val count: Int,
        val minimum: FovZones.Minimum, val slots: List<FovZones.Slot>,
        val closed: ()->Unit,
    ) {
        var tasks: List<DexTasks.Task> = emptyList()
        var source: DexTasks.Task? = null
        var plans: Map<String, ManualZonePlan.Plan> = emptyMap()
        var ready = false
        var moving = false
    }
    private var zonePicker: ZonePicker? = null
    private var fovDisplay: DisplaySelection? = null
    private var fovGeometry: Pair<DexTasks.Bounds,Int>? = null
    private var fovHardwareTarget: DexDisplayTuner.Target? = null
    private val captionMask = CaptionMaskController(service,cursor,
        selection={ readabilityContext()?.first },busy={ windowOperationInProgress },
        bridge=::shellBridge,getLayers=windows::fovLayers,getBlockers=windows::captionMaskBlockers)
    internal fun refreshCaptionMask() = captionMask.refresh()
    private val displayTuner = DexDisplayTuner(service,
        target=::tuneTarget,bridge=::shellBridge,
        otherBusy={ windowMutationBusy || anchorCommandLease != null || windowActionPending || dragging || com.raphael.handmouse.aura.AuraHardwareGate.displayBusy.get() },
        modeInfo=::tuneModeInfo,onChanged={ refreshFovContext(); captionMask.refresh() })
    private fun tuneTarget(): DexDisplayTuner.Target? {
        val s=bounds() ?: return null
        if(!isAuraDex(s)) return null
        val usb=service.getSystemService(android.hardware.usb.UsbManager::class.java)
        val device=usb.deviceList.values.singleOrNull { it.vendorId==0x3318 && it.productId==0x043a } ?: return null
        val d=displayManager.getDisplay(s.displayId) ?: return null
        val state=com.raphael.handmouse.aura.AuraConnectionManager.get(service).refresh()
        if(!state.attached) return null
        return DexDisplayTuner.Target(s.displayId,device.deviceId,d.name,state.generation,d.mode.modeId,
            com.raphael.handmouse.aura.AuraHardwareGate.modeEpoch.get())
    }
    private fun tuneModeInfo(): String {
        val d=bounds()?.let { displayManager.getDisplay(it.displayId) } ?: return "물리 모드 확인 불가"
        val m=d.mode
        return "출력 모드 ${m.physicalWidth}×${m.physicalHeight} @${m.refreshRate}Hz\n지원 모드: "+
            d.supportedModes.joinToString { "${it.physicalWidth}×${it.physicalHeight}@${it.refreshRate}" }
    }
    internal fun requestDexTune(preset: DexDisplayOverrides.Preset?) {
        if(preset==null) displayTuner.inspect() else {
            captionMask.clear()
            cursor.setWindowReadability(emptyList(),0f,false)
            displayTuner.start(preset)
        }
    }
    internal fun keepDexTune() = displayTuner.keep()
    internal fun undoDexTune() = displayTuner.undo()
    internal fun showDexTuneRecovery() = displayTuner.showRecovery()
    internal fun showRemote(): Boolean {
        syncDisplay()
        return selectionProvider() != null && panel.requestOpen()
    }
    internal fun refreshDisplayContext() {
        refreshFovContext()
        captionMask.refresh()
    }

    /** Acts for the waiting window button without the shell's reading; dropped with the shell. */
    private var windowActionTimeout: Runnable? = null

    /** Landing time (uptime) of the touchpad press in progress ([padPress]); null when none. */
    private var padPressAt: Long? = null

    /** The bridge whose raw touchscreen frames feed the panel's touchpad ([updateRawTouches]), or null. */
    private var rawTouchBridge: RemoteShellBridge? = null

    private val panel = RemoteControllerOverlay(service, prefs, this)
    private var dragging = false

    /** The held drag is a system-cursor one (BTN_LEFT held down) rather than an injected gesture. */
    private var dragSystem = false
    private var dragToken = -1
    private var lastSwipeAt = 0L
    private var panelExpanded = false
    private var anchorMenuOpen = false

    internal fun setAnchorMenuOpen(open:Boolean) {
        if(anchorMenuOpen==open) return
        anchorMenuOpen=open
        resetAnchorAuto() // never reinterpret tasks opened during manual editing as fresh launches
        if(!open) scheduleAnchorAuto()
        if(open) {
            if(dragging) endDrag()
            recenterGeneration++
            finishPadPress("anchor menu")
        }
        updateAirMouse()
        updateRawTouches()
    }

    override val systemCursorActive: Boolean
        get() = systemMode()

    /**
     * Head rates arrive now or did within [HEAD_QUIET_MS], so a short gap in the IMU stream does not
     * flip the panel's status line.
     */
    override val headMotionLive: Boolean
        get() {
            if (!headStarted) return false
            val now = SystemClock.uptimeMillis()
            if (head?.isLive == true) headLiveSeenAt = now
            return headLiveSeenAt != 0L && now - headLiveSeenAt <= HEAD_QUIET_MS
        }

    fun syncDisplay() {
        val selection = selectionProvider()
        // Samsung may replace one external display directly with another without a null event.
        // The old uinput mouse and queued keys must not survive into that new display session.
        if (sessionDisplayId != null && selection?.displayId != sessionDisplayId) {
            if (dragging) endDrag()
            stopSystemMouse()
            restoreKeyboardShowMode()
            dropShell()
        }
        if (selection != fovDisplay) {
            resetAnchorAuto()
            clearAnchorHistory()
            cancelZonePicker()
            panel.invalidateAnchorMenu()
            if (dragging) endDrag()
            fovSession.clear()
            restoreBounds.clear()
            fovGeometry = null
            fovDisplay = selection
            windowMutationEpoch++
            windowMutationBusy = false
            windowActionPending = false
            windowActionTimeout?.let(mainHandler::removeCallbacks)
            windowActionTimeout = null
            FovZoneUiState.update { FovZoneUiState.State(message =
                if (it.busy) "CANCELLED · DeX 화면 변경" else "DeX 화면 변경 · 다시 조회 필요") }
            refreshFovContext()
        }
        if (selection?.displayId != sessionDisplayId) {
            displayTuner.detached()
            windowMutationEpoch++
            windowMutationBusy = false
            restoreBounds.clear()
        }
        android.util.Log.d(logTag, "syncDisplay selection=" + selection)
        if (selection == null) {
            // The panel goes away, so its ACTION_UP never comes: end a drag in progress here.
            if (dragging) endDrag()
            panel.hide()
            restoreKeyboardShowMode()
            updateSystemMouse()
            dropShell()
        } else {
            panel.show(selection.displayId)
            updateSystemMouse()
        }
        updateAirMouse()
        captionMask.refresh()
        scheduleAnchorAuto()
    }

    fun destroy() {
        autoDestroyed=true
        mainHandler.removeCallbacks(autoTick)
        resetAnchorAuto()
        clearAnchorHistory()
        captionMask.stop()
        if (dragging) endDrag()
        stopSystemMouse()
        panel.destroy()
        airMouse.stop()
        stopHeadMotion()
        restoreKeyboardShowMode()
        mainHandler.removeCallbacks(moveStatsFlush)
        dropShell()
    }

    /**
     * Destroys the shell bridge, which then answers nothing more: the cursor query it ran and a
     * window action waiting on it are forgotten, so the next ones start afresh on a new bridge.
     */
    private fun dropShell() {
        resetAnchorAuto()
        clearAnchorHistory()
        cancelZonePicker()
        panel.invalidateAnchorMenu()
        displayTuner.detached()
        captionMask.stop()
        shell?.destroy()
        anchorCommandLease = null // This bridge is retired; never reuse its geometry or callbacks.
        // A destroyed bridge says nothing more: its raw frames end here, so the window feeds the touchpad.
        if (rawTouchBridge != null && rawTouchBridge === shell) {
            rawTouchBridge = null
            panel.rawTouchStatus(false)
        }
        shell = null
        cursorQueryEpoch++
        cursorQueryRunning = false
        cursorQueryWaiters.clear()
        windowActionPending = false
        windowMutationBusy = false
        windowMutationEpoch++
        restoreBounds.clear()
        fovSession.clear()
        fovDisplay = null
        fovGeometry = null
        FovZoneUiState.update { FovZoneUiState.State(message = "CANCELLED · DeX 연결 종료") }
        windowActionTimeout?.let(mainHandler::removeCallbacks)
        windowActionTimeout = null
    }

    /**
     * Call after every mouse event [systemCursor] recorded. The safety net of spec E: when
     * [DISPLAY_MISMATCH_LIMIT] events in a row from the virtual mouse land on a display other than
     * the selected DeX one, the mouse closes and the overlay cursor serves the rest of this
     * display session.
     */
    fun onMouseEventObserved() {
        val sample = systemCursor.lastOurs() ?: return
        // The same sample as last time: this event came from another mouse.
        if (sample === lastCheckedOurs) return
        lastCheckedOurs = sample
        val s = selectionProvider() ?: return
        if (!systemMode() || sample.displayId == Display.INVALID_DISPLAY) return
        if (sample.displayId == s.displayId) {
            mismatchCount = 0
            return
        }
        if (++mismatchCount < DISPLAY_MISMATCH_LIMIT) return
        android.util.Log.w(
            logTag,
            "virtual mouse events land on display ${sample.displayId}, not the DeX display ${s.displayId}; " +
                "overlay cursor for this display session",
        )
        displayFallback = true
        stopSystemMouse()
    }

    override fun movePointer(dx: Float, dy: Float) {
        if (zonePicker != null || anchorMenuOpen) return
        // The finger takes over: a recenter still correcting would pull the cursor back.
        recenterGeneration++
        moveCursorBy(dx, dy, fromAir = false)
    }

    /**
     * Moves the cursor by ([dx], [dy]) and returns the motion actually applied, which is less at a
     * display edge; (0, 0) without a display. The air mouse records this for its rewind. The
     * system cursor's edges are not known here, so all of it counts as applied there (which is why
     * [padTouch] does not replay a rewind on the system cursor). [fromAir] labels the diagnostics
     * and the batch: air motion is [MouseSource.AIR] (the shell drops it just after a finger lands)
     * unless it moves a held drag, whose finger is on the touchpad.
     */
    private fun moveCursorBy(dx: Float, dy: Float, fromAir: Boolean): Pair<Float, Float> {
        val s = selectionProvider() ?: return Pair(0f, 0f)
        if (useSystemCursor()) {
            onPointerInput(dragging)
            val events = encoder.move(dx, dy)
            val source = if (fromAir && !dragging) MouseSource.AIR else MouseSource.PAD
            countSystemMove(fromAir, if (events == null) null else sendMouse(events, source))
            return Pair(dx, dy)
        }
        if (prefs.systemCursor) {
            logEvery("overlayMove") {
                "move (${if (fromAir) "air" else "pad"}) on the overlay cursor although the system cursor is on: " +
                    systemModeBlockers()
            }
        }
        val (x0, y0) = cursor.cursorPosition ?: (s.width / 2f to s.height / 2f)
        val point = placeCursor(s, x0 + dx, y0 + dy)
        return Pair(point.x - x0, point.y - y0)
    }

    /** Recenter the system cursor using measured positions so pointer acceleration is accounted for. */
    override fun recenter() {
        if (zonePicker != null || anchorMenuOpen) return
        val s = selectionProvider()
        if (s == null) {
            logAction("recenter: no display")
            return
        }
        if (!useSystemCursor()) {
            placeCursor(s, s.width / 2f, s.height / 2f)
            logAction("recenter overlay display=${s.displayId}")
            return
        }
        onPointerInput(dragging)
        val generation = ++recenterGeneration
        val correction = SystemCursorRecenter(s.width, s.height)
        encoder.reset()
        val start = systemCursor.position(s.displayId, SYSTEM_CURSOR_MAX_AGE_MS)
        if (start != null) {
            logAction("recenter system from tracked $start display=${s.displayId}")
            recenterSystem(s, generation, correction, start, 1)
            return
        }
        querySystemCursor(s.displayId) { snapshot ->
            if (generation != recenterGeneration || !useSystemCursor()) return@querySystemCursor
            val position = snapshot?.cursor
            if (position != null) {
                logAction("recenter system from dumpsys $position display=${s.displayId}")
                recenterSystem(s, generation, correction, position, 1)
            } else {
                val sent = sendMouse(encoder.move(-RECENTER_PUSH_PX, -RECENTER_PUSH_PX), MouseSource.OTHER)
                logAction("recenter system corner push sent=$sent display=${s.displayId}")
                if (sent) readRecenterPosition(s, generation) { corner ->
                    recenterSystem(s, generation, correction, corner, 1)
                }
            }
        }
    }

    private fun recenterSystem(
        s: DisplaySelection,
        generation: Int,
        correction: SystemCursorRecenter,
        position: Pair<Float, Float>,
        move: Int,
    ) {
        val delta = correction.next(position.first, position.second)
        if (delta == null || move > RECENTER_MAX_MOVES) {
            logAction("recenter system readback $position moves=${move - 1} display=${s.displayId}")
            return
        }
        onPointerInput(dragging)
        if (sendMouse(encoder.move(delta.first, delta.second), MouseSource.OTHER)) {
            readRecenterPosition(s, generation) { next ->
                recenterSystem(s, generation, correction, next, move + 1)
            }
        }
    }

    private fun readRecenterPosition(s: DisplaySelection, generation: Int, read: (Pair<Float, Float>) -> Unit) {
        // Read after the system cursor has consumed the virtual mouse report.
        mainHandler.postDelayed({
            if (generation != recenterGeneration || !useSystemCursor()) return@postDelayed
            querySystemCursor(s.displayId) { snapshot ->
                val next = snapshot?.cursor
                if (next == null || generation != recenterGeneration || !useSystemCursor()) return@querySystemCursor
                read(next)
            }
        }, RECENTER_QUERY_SETTLE_MS)
    }

    /**
     * Reads the system cursor and the window decorations on [displayId] from `dumpsys input` through
     * the shell ([SystemCursorQuery]); null when the shell cannot answer (no Shizuku). Main thread.
     *
     * The shell runs one command at a time, so concurrent callers are coalesced: a caller that comes
     * while a dump runs joins the next one, started when that answer is in. Every caller thus gets
     * a dump begun after its call, and presses or recenter steps never pile up dumps on the worker.
     */
    private fun querySystemCursor(displayId: Int, onResult: (SystemCursorQuery.Snapshot?) -> Unit) {
        cursorQueryWaiters += displayId to onResult
        if (!cursorQueryRunning) runCursorQuery()
    }

    private fun runCursorQuery() {
        val batch = cursorQueryWaiters.toList()
        cursorQueryWaiters.clear()
        cursorQueryRunning = true
        val epoch = cursorQueryEpoch
        shellBridge().runCommand(SystemCursorQuery.COMMAND) { code, output ->
            if (epoch != cursorQueryEpoch) return@runCommand
            cursorQueryRunning = false
            val prefer = mouseDevice.deviceIds
            for ((displayId, callback) in batch) {
                val snapshot = if (code == 0) SystemCursorQuery.parse(output, displayId, prefer) else null
                if (snapshot?.cursor == null) {
                    logAction("system cursor query display=$displayId code=$code -> cursor unknown")
                }
                callback(snapshot)
            }
            if (cursorQueryWaiters.isNotEmpty() && !cursorQueryRunning) runCursorQuery()
        }
    }

    /**
     * Runs [block] for a window button with the point it aims at, where that came from, and the
     * decoration frames on the display (null when unread; [RemoteWindowActions] then taps no caption
     * of a display-sized window). The point is the overlay cursor at the press; in the system
     * cursor mode the tracked position, else the one `dumpsys input` reports, else the last hovered
     * window ([hoverPoint]); null means the active window.
     *
     * It waits for one shell reading (the decorations, and the system cursor), but never longer than
     * [WINDOW_ACTION_SHELL_WAIT_MS]: a shell that is slow (a dump on a busy phone) or not bound
     * would otherwise leave the button dead. Then it acts without the reading (no decorations, no
     * dumpsys position: the tracked or hovered point, else the active window) and ignores the late
     * answer. One window action is in flight at a time: presses meanwhile are ignored, and it is
     * dropped when the display changed meanwhile.
     */
    private fun withActionCursor(
        s: DisplayBounds,
        name: String,
        block: (Pair<Float, Float>?, String, List<SystemCursorQuery.Frame>?) -> Unit,
    ) {
        if (windowActionPending) {
            logAction("$name ignored: the previous window action still waits for the shell")
            return
        }
        val systemMode = useSystemCursor()
        val selectionAtPress = selectionProvider()
        val mutationAtPress = windowMutationEpoch
        val overlay = if (systemMode) null else cursor.cursorPosition
        val trackedAtPress = if (systemMode) systemCursor.position(s.displayId,SYSTEM_CURSOR_MAX_AGE_MS) else null
        val hoveredAtPress = if (systemMode) hoverPoint(s) else null
        windowActionPending = true
        var done = false
        fun act(snapshot: SystemCursorQuery.Snapshot?) {
            if (done) return
            done = true
            // This callback may belong to a timed-out operation from before a DPI/display change.
            // It must not clear the pending flag or watchdog of a newer button press.
            if (selectionProvider() != selectionAtPress || mutationAtPress != windowMutationEpoch) {
                logAction("$name dropped: display or operation changed while waiting for the shell")
                return
            }
            windowActionPending = false
            windowActionTimeout?.let(mainHandler::removeCallbacks)
            windowActionTimeout = null
            val decor = snapshot?.decorFrames
            if (!systemMode) {
                block(overlay, "overlay", decor)
                return
            }
            when {
                trackedAtPress != null -> block(trackedAtPress, "tracked-at-press", decor)
                snapshot?.cursor != null -> block(snapshot.cursor, "dumpsys", decor)
                else -> block(hoveredAtPress, "hover-at-press", decor)
            }
        }
        if (!shellBridge().permissionGranted) {
            act(null)
            return
        }
        val timeout = Runnable {
            logAction("$name: no shell answer within $WINDOW_ACTION_SHELL_WAIT_MS ms; acting without it")
            act(null)
        }
        windowActionTimeout = timeout
        mainHandler.postDelayed(timeout, WINDOW_ACTION_SHELL_WAIT_MS)
        querySystemCursor(s.displayId) { snapshot ->
            if (done) {
                logAction("$name: late shell answer ignored")
                return@querySystemCursor
            }
            act(snapshot)
        }
    }

    /**
     * The one path that moves the overlay cursor for the Remote (touchpad, air mouse, recenter):
     * hand tracking yields, the point is clamped to the display, and a held drag follows. Returns
     * the clamped point.
     */
    private fun placeCursor(s: DisplaySelection, x: Float, y: Float): RemotePoint {
        onPointerInput(dragging)
        val point = RemoteControlMath.movePointer(x, y, 0f, 0f, s.width, s.height)
        cursor.moveTo(point.x, point.y)
        if (dragging) gestures.updateDrag(point.x, point.y, dragToken)
        return point
    }

    override fun setAirMouse(enabled: Boolean) {
        prefs.airMouse = enabled
        updateAirMouse()
        logAction("setAirMouse enabled=$enabled running=${airMouse.isRunning} head=$headStarted")
    }

    override fun setAirSensitivity(sensitivity: Float) {
        prefs.airSensitivity = sensitivity
        // Straight to a running air mouse: the slider applies while it is dragged.
        airMouse.gainPxPerRad = AirMouseMath.BASE_GAIN_PX_PER_RAD * prefs.airSensitivity
        logEvery("airSensitivity") { "action setAirSensitivity ${prefs.airSensitivity} gain=${airMouse.gainPxPerRad}" }
    }

    override fun setHeadCompensation(enabled: Boolean) {
        prefs.headCompensation = enabled
        if (enabled && airMouse.isRunning) startHeadMotion() else stopHeadMotion()
        logAction("setHeadCompensation enabled=$enabled started=$headStarted live=$headMotionLive")
    }

    override fun setPanelExpanded(expanded: Boolean) {
        panelExpanded = expanded
        if (!expanded) cancelZonePicker()
        updateAirMouse()
        updateRawTouches()
    }

    /**
     * The touchscreen's raw frames ([RemoteShellBridge.subscribeTouches]) feed the panel's touchpad
     * while the panel is expanded and usable on a display with the system cursor switched on (spec
     * 2026-11-17 section P). That is when the virtual mouse's events make the accessibility input
     * filter cancel the touchpad's own window touch (section O), and the shell service runs anyway
     * then: no new process, and the subscription never asks for the Shizuku permission. Otherwise,
     * and whenever the shell cannot read the touchscreen, the window's touch events serve as before.
     * A subscription ended here also ends its frames in the panel (a touchpad touch they fed is
     * cancelled), because an unsubscribed bridge calls nothing more.
     */
    private fun updateRawTouches() {
        val wanted = zonePicker == null && !anchorMenuOpen && panelExpanded && prefs.systemCursor && selectionProvider() != null
        val bridge = if (wanted) shellBridge() else null
        if (bridge === rawTouchBridge) return
        rawTouchBridge?.unsubscribeTouches()
        rawTouchBridge = bridge
        panel.rawTouchStatus(false)
        logAction(if (bridge != null) "raw touch frames subscribed" else "raw touch frames unsubscribed")
        bridge?.subscribeTouches(onFrame = panel::rawTouchFrame, onStatus = panel::rawTouchStatus)
    }

    override fun padTouch(down: Boolean) {
        if (down) recheckSystemMouse()
        if (!airMouse.isRunning) return
        val now = SystemClock.uptimeMillis()
        if (down) {
            // Pressing the panel (or adding a finger) jolts the phone: undo what the gyro just
            // moved the cursor, then hold still for the tap window. A button's action or a
            // two-finger right click, which acts at the cursor, runs inside that hold. The system
            // cursor only gets the hold: the motion is dropped, not replayed backwards, because
            // its edges are unknown (motion pinned at an edge counts as applied) and one large
            // reverse report is accelerated more than the small reports it would undo.
            val (rx, ry) = airMouse.rewind(AIR_REWIND_MS)
            if ((rx != 0f || ry != 0f) && !useSystemCursor()) movePointer(rx, ry)
            // A pad press keeps its capture (the pad's listener ran first, see RotatedFrame);
            // only this finger's jolt is dropped from it.
            if (airMouse.isCapturing) {
                airMouse.extendCaptureJolt(now + AIR_PRESS_JOLT_MS)
            } else {
                airMouse.freezeUntil(now + RemoteControlMath.TAP_MAX_MS)
            }
        } else {
            // A press the touchpad did not resolve (it should have) ends with the lift.
            if (airMouse.isCapturing) finishPadPress("ended by the lift")
            airMouse.freezeUntil(now + AIR_RELEASE_FREEZE_MS)
        }
    }

    override fun padPress(atMs: Long) {
        padPressAt = atMs
        // The hand yields while the press decides; nothing else would tell it before a move.
        onPointerInput(dragging)
        if (!airMouse.isRunning) return
        airMouse.beginCapture(atMs, AIR_PRESS_JOLT_MS, AIR_SHADOW_DRAG_RAD * airMouse.gainPxPerRad)
    }

    override fun padPressAbandoned(atMs: Long) {
        val pressAt = padPressAt
        val held = finishPadPress("abandoned")
        // As before the capture: still until press + TAP_MAX_MS, so the jolt of a stroke's start
        // or of the fingers joining does not reach the pointer.
        if (held != null && pressAt != null) airMouse.freezeUntil(pressAt + RemoteControlMath.TAP_MAX_MS)
    }

    /**
     * Ends the pad press: its air capture stops (the result is returned, to replay or drop). A
     * press the air mouse captured is logged with its outcome, what the air held, the jolt it
     * dropped, and when an early air drag would have fired (shadow only, to calibrate one; never
     * acted on).
     */
    private fun finishPadPress(outcome: String): AirPressCapture.Result? {
        val pressAt = padPressAt
        padPressAt = null
        val held = airMouse.endCapture()
        if (pressAt != null && held != null) {
            logAction(
                "pad press $outcome after ${SystemClock.uptimeMillis() - pressAt} ms: air held " +
                    "(${held.dx.roundToInt()}, ${held.dy.roundToInt()}) jolt dropped " +
                    "(${held.joltX.roundToInt()}, ${held.joltY.roundToInt()}) shadow air drag " +
                    (held.shadowAfterMs?.let { "at $it ms" } ?: "none"),
            )
        }
        return held
    }

    /**
     * The air mouse takes the panel's top edge as forward, from the hold the panel is drawn for
     * (each render pushes it), never from the orientation sensor: near flat (the remote pose) and
     * with the arm hanging the sensor reads a false upside down, which would invert the vertical
     * axis. Raising the panel's top edge and sliding a finger toward it then both move the cursor up.
     */
    override fun onDeviceOrientation(panelHold: Int) {
        val hold = panelHold.mod(4)
        if (hold != airMouse.physicalQuarterTurns) logAction("air mouse axes follow panel hold=$hold")
        airMouse.physicalQuarterTurns = hold
    }

    /**
     * The air mouse runs only while it is switched on, the panel is expanded (the overlay reports a
     * phone screen that is off as collapsed) and a display is selected. Head compensation starts
     * and stops with it.
     */
    private fun updateAirMouse() {
        val wanted = zonePicker == null && !anchorMenuOpen && prefs.airMouse && panelExpanded && selectionProvider() != null
        if (!wanted) {
            airMouse.stop()
            stopHeadMotion()
            return
        }
        // Refreshed every time, so a sensitivity change applies without toggling the air mouse.
        airMouse.gainPxPerRad = AirMouseMath.BASE_GAIN_PX_PER_RAD * prefs.airSensitivity
        if (airMouse.isRunning) return
        if (!airMouse.start()) {
            android.util.Log.w(logTag, "air mouse unavailable; switching it off")
            // The toggle re-renders unhighlighted, so the panel does not claim a mode that is off.
            prefs.airMouse = false
            return
        }
        if (prefs.headCompensation) startHeadMotion()
    }

    /**
     * Starts the glasses IMU for the running air mouse and hands it the head rates. Tried once per
     * air mouse run (or switch-on): a source that cannot start is not retried on every re-render.
     */
    private fun startHeadMotion() {
        if (headAttempted) return
        headAttempted = true
        val source = head ?: HeadMotionSource(service).also { head = it }
        headStarted = runCatching { source.start() }
            .onFailure { android.util.Log.w(logTag, "glasses IMU failed to start", it) }
            .getOrDefault(false)
        if (headStarted) {
            airMouse.headRates = { source.latestRates() }
            mainHandler.removeCallbacks(headLiveCheck)
            mainHandler.postDelayed(headLiveCheck, HEAD_LIVE_CHECK_MS)
        } else {
            airMouse.headRates = { null }
            android.util.Log.w(logTag, "glasses IMU unavailable; compensated gyro motion inhibited")
        }
        android.util.Log.d(logTag, "head motion started=$headStarted live=${source.isLive}")
        notifyHeadLiveIfChanged()
    }

    /** Detaches and stops the glasses IMU. Idempotent. */
    private fun stopHeadMotion() {
        mainHandler.removeCallbacks(headLiveCheck)
        airMouse.headRates = null
        if (headAttempted) {
            runCatching { head?.stop() }.onFailure { android.util.Log.w(logTag, "glasses IMU stop failed", it) }
            android.util.Log.d(logTag, "head motion stopped")
        }
        headAttempted = false
        headStarted = false
        headLiveSeenAt = 0L
        notifyHeadLiveIfChanged()
    }

    /**
     * Updates the head switch's status line when [headMotionLive] changed: in place and only while
     * the settings sheet shows it, so the panel window is not replaced under the user's finger.
     */
    private fun notifyHeadLiveIfChanged() {
        val live = headMotionLive
        if (live == reportedHeadLive) return
        reportedHeadLive = live
        android.util.Log.i(logTag, if (live) "glasses IMU live: head compensation on" else "glasses IMU not live")
        panel.refreshHeadStatus()
    }

    override fun tap() {
        if (zonePicker != null || anchorMenuOpen) return
        // The click lands where the press began: the air motion the press held is dropped, and the
        // air mouse stays still through the lift.
        if (finishPadPress("tap") != null) airMouse.freezeUntil(SystemClock.uptimeMillis() + AIR_RELEASE_FREEZE_MS)
        val s = selectionProvider()
        if (s == null) {
            logAction("tap: no display")
            return
        }
        onPointerInput(dragging)
        if (useSystemCursor()) {
            val sent = sendMouse(encoder.click(SystemMouseEncoder.BTN_LEFT), MouseSource.PAD)
            logAction("tap system sent=$sent display=${s.displayId}")
            return
        }
        val (x, y) = cursor.cursorPosition ?: (s.width / 2f to s.height / 2f).also {
            cursor.moveTo(it.first, it.second)
        }
        gestures.tap(x, y, s.displayId)
        cursor.pulseClickAt(x, y)
        logAction("tap overlay at ($x, $y) display=${s.displayId}" + overlayNote())
    }

    override fun beginDrag(): Boolean {
        if (anchorMenuOpen || windowOperationInProgress) {
            finishPadPress("window operation in progress")
            return false
        }
        val s = selectionProvider()
        if (s == null) {
            logAction("beginDrag: no display")
            return false
        }
        onPointerInput(true)
        if (useSystemCursor()) {
            // A real mouse drag: the button stays down while the pointer moves.
            val sent = sendMouse(encoder.button(SystemMouseEncoder.BTN_LEFT, true), MouseSource.PAD)
            if (!sent) {
                finishPadPress("mouse unavailable")
                onPointerInput(false)
                return false
            }
            dragSystem = true
            logAction("beginDrag system sent=$sent display=${s.displayId}")
        } else {
            val (x, y) = cursor.cursorPosition ?: (s.width / 2f to s.height / 2f).also {
                cursor.moveTo(it.first, it.second)
            }
            dragToken = gestures.beginDrag(x, y, s.displayId)
            if (!gestures.isDragActive(dragToken)) {
                finishPadPress("gesture unavailable")
                onPointerInput(false)
                return false
            }
            dragSystem = false
            cursor.setPinched(true)
            logAction("beginDrag overlay at ($x, $y) token=$dragToken display=${s.displayId}" + overlayNote())
        }
        dragging = true
        // The button went down at the press point; the air motion the press held follows it (one
        // report after a pause, so pointer acceleration sees a fresh move), then the air mouse
        // carries the drag live.
        val held = finishPadPress("drag")
        if (held == null) {
            airMouse.unfreeze()
        } else if (held.dx != 0f || held.dy != 0f) {
            moveCursorBy(held.dx, held.dy, fromAir = true)
        }
        return true
    }

    override fun endDrag() {
        if (dragging && dragSystem) {
            val sent = sendMouse(encoder.button(SystemMouseEncoder.BTN_LEFT, false), MouseSource.PAD)
            logAction("endDrag system sent=$sent")
        } else {
            val p = cursor.cursorPosition
            if (dragging) gestures.endDrag(dragToken)
            logAction("endDrag overlay dragging=$dragging at $p")
        }
        val wasDragging = dragging
        dragging = false
        dragSystem = false
        cursor.setPinched(false)
        if (wasDragging) onPointerInput(false)
    }

    override fun back() {
        logAction("back -> ${dispatchKeyOrGlobal("KEYCODE_BACK", android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)}")
    }

    override fun home() {
        logAction("home -> ${dispatchKeyOrGlobal("KEYCODE_HOME", android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)}")
    }

    /**
     * The key on the DeX display through the shell; without Shizuku, the accessibility global action
     * instead (spec section R). That one is not display-targeted: which display it reaches is
     * recorded in the spec from the device.
     */
    private fun dispatchKeyOrGlobal(keyCode: String, globalAction: Int): String {
        val result = dispatchKey(keyCode) ?: return "no display"
        if (result != RemoteShellBridge.DispatchResult.UNAVAILABLE) return result.name
        val ok = service.performGlobalAction(globalAction)
        return "UNAVAILABLE, global action $globalAction -> $ok"
    }

    override fun toggleMaximize() = mutateWindow(close = false, restoreOnly = false)

    override fun openFovZoneSettings(showHelp: Boolean, showTuning: Boolean): Boolean =
        launchFovSettings(showHelp, showTuning, false)

    override fun openAnchorPlacement(): Boolean = launchFovSettings(false, false, true)

    internal fun anchorMenuAvailable():Boolean = bounds()?.let(::isAuraDex)==true
    internal fun openAuraHardwareSettings():Boolean {
        if(!anchorMenuAvailable() || windowOperationInProgress) return false
        return runCatching {
            val intent=Intent(service,com.raphael.handmouse.aura.AuraHardwareActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            service.startActivity(intent,ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
            true
        }.getOrDefault(false)
    }

    private fun launchFovSettings(showHelp: Boolean, showTuning: Boolean, showAnchors: Boolean): Boolean {
        refreshFovContext()
        return runCatching {
            val intent = Intent(service, FovZoneSettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(FovZoneSettingsActivity.EXTRA_SHOW_HELP, showHelp)
                .putExtra(FovZoneSettingsActivity.EXTRA_SHOW_TUNING, showTuning)
                .putExtra(FovZoneSettingsActivity.EXTRA_SHOW_ANCHORS, showAnchors)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            service.startActivity(intent, options)
            true
        }.getOrElse {
            android.util.Log.e(logTag,"FOV settings launch failed",it)
            windowFailure("FOV 설정 열기 실패: "+it.javaClass.simpleName)
            false
        }
    }

    override fun reapplyFovZones(): Boolean {
        if (!FovZonePrefs.configured(service)) return openFovZoneSettings()
        return applyFovZones(false)
    }

    /** Obtain real selected-display metrics; never create or change a display. */
    private fun fovWorkArea(s: DisplayBounds): DexTasks.Bounds? = runCatching {
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(s.displayId)
            ?: return@runCatching null
        val ctx = service.createDisplayContext(display).createWindowContext(
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        val metrics = ctx.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
        val b = metrics.bounds
        if (b.width() != s.width || b.height() != s.height) return@runCatching null
        val inset = metrics.windowInsets.getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
        val area = DexTasks.Bounds(b.left + inset.left, b.top + inset.top, b.right - inset.right, b.bottom - inset.bottom)
        area.takeIf { it.width > 0 && it.height > 0 }
    }.getOrNull()

    private fun isAuraDex(s: DisplayBounds): Boolean = runCatching {
        val usb = service.getSystemService(android.hardware.usb.UsbManager::class.java)
        if (usb.deviceList.values.count { it.vendorId == 0x3318 && it.productId == 0x043a } != 1) return@runCatching false
        val d = service.getSystemService(DisplayManager::class.java).getDisplay(s.displayId)
            ?: return@runCatching false
        s.displayId != Display.DEFAULT_DISPLAY &&
            (d.name.contains("Aura", true) || d.deviceProductInfo?.name?.contains("Aura", true) == true)
    }.getOrDefault(false)

    internal val windowOperationInProgress: Boolean
        get() = windowMutationBusy || anchorCommandLease != null || windowActionPending || dragging || displayTuner.busy || com.raphael.handmouse.aura.AuraHardwareGate.displayBusy.get()

    internal fun readabilityContext(): Pair<DisplaySelection,DexTasks.Bounds>? {
        val selection = selectionProvider() ?: return null
        val s = bounds() ?: return null
        if (!isAuraDex(s)) return null
        val work = fovWorkArea(s) ?: return null
        return selection to work
    }

    private fun fovDensity(s: DisplayBounds): Int? = runCatching {
        val d = service.getSystemService(DisplayManager::class.java).getDisplay(s.displayId)
            ?: return@runCatching null
        service.createDisplayContext(d).resources.displayMetrics.densityDpi.takeIf { it > 0 }
    }.getOrNull()

    private fun refreshFovContext() {
        val s = bounds()
        val work = s?.takeIf(::isAuraDex)?.let(::fovWorkArea)
        val density = s?.takeIf(::isAuraDex)?.let(::fovDensity)
        val geometry = if (work != null && density != null) work to density else null
        val hardware=tuneTarget()
        if ((fovGeometry != null && fovGeometry != geometry) ||
            (fovHardwareTarget != null && fovHardwareTarget != hardware)) {
            resetAnchorAuto()
            clearAnchorHistory()
            cancelZonePicker()
            panel.invalidateAnchorMenu()
            // DPI, dock/cutout insets and work area can change without changing pixel dimensions.
            // Old task bounds/caption measurements cannot be restored into those new coordinates.
            if (dragging) endDrag()
            fovSession.clear()
            restoreBounds.clear()
            windowMutationEpoch++
            windowMutationBusy = false
            windowActionPending = false
            windowActionTimeout?.let(mainHandler::removeCallbacks)
            windowActionTimeout = null
            captionMask.clear()
            cursor.setWindowReadability(emptyList(),0f,false)
            FovZoneUiState.update { it.copy(busy=false,taskCount=null,
                message=service.getString(R.string.dex_geometry_changed)) }
        }
        fovGeometry = geometry
        fovHardwareTarget = hardware
        val minimum = density?.let { FovZonePrefs.minimum(service,it) } ?: FovZones.Minimum()
        if (work != null && work.width >= 20 && work.height >= 20) {
            ManualZonePlan.layout(work, FovZonePrefs.read(service), FovZonePrefs.manualCount(service), minimum)
        }
        FovZoneUiState.update { old -> old.copy(work=work,minimum=minimum) }
    }

    private fun rejectFov(message: String): Boolean {
        if (!FovZoneUiState.value.busy) FovZoneUiState.update { it.copy(message=message,busy=false) }
        windowFailure(message)
        return false
    }

    override fun arrangeZoneWindows(): Boolean = applyFovZones(restore = false)

    private fun hideZoneCaption(
        display: DisplayBounds, density: Int, task: DexTasks.Task, active: () -> Boolean,
        complete: (Boolean) -> Unit,
    ) {
        val support = android.os.Build.MODEL == "SM-S937N" && android.os.Build.VERSION.SDK_INT == 37 &&
            density == 240 && isAuraDex(display)
        if (!support || !active()) { complete(false); return }
        val bridge = shellBridge()
        ZoneCaptionHider(task, DexTasks.Bounds(0, 0, display.width, display.height),
            command = { args, done -> bridge.runCommandIf(args, active, done) },
            later = { ms, action -> mainHandler.postDelayed({ action() }, ms) },
            targetOnTop = { windows.topAppRef(display)?.packageName == task.component.substringBefore('/') },
            complete = { hidden ->
                android.util.Log.i("DexZoneCaption", "task=${task.id} bounds=${task.bounds} hidden=$hidden")
                complete(hidden)
            }).run()
    }

    internal fun applyFovZones(restore: Boolean): Boolean {
        refreshFovContext()
        val s = bounds() ?: return rejectFov("FOV: 외부 화면 없음")
        if (!isAuraDex(s)) return rejectFov("FOV: Aura 물리 DeX 화면 확인 불가")
        if (windowOperationInProgress)
            return rejectFov("FOV: 이전 창 제어 또는 드래그 진행 중")
        val bridge = shellBridge()
        if (!bridge.permissionGranted) return rejectFov("FOV: "+bridge.permissionHint())
        val work = fovWorkArea(s) ?: return rejectFov("FOV: DeX 작업 영역 확인 불가")
        val density = fovDensity(s) ?: return rejectFov("FOV: DeX density 확인 불가")
        val minimum = FovZonePrefs.minimum(service,density)
        val selection = selectionProvider() ?: return rejectFov("FOV: 외부 화면 변경")
        val geometry = work to density
        if (fovDisplay != selection || fovGeometry != geometry) {
            fovSession.clear()
            restoreBounds.clear()
            fovDisplay = selection
            fovGeometry = geometry
        }
        FovZoneUiState.update { it.copy(work=work,minimum=minimum,busy=true,taskCount=null,
            message=if (restore) "원래 창 위치 확인 중…" else "실제 창 수와 최소 크기 검사 중…") }
        cursor.setWindowReadability(emptyList(),0f,false)
        captionMask.clear()
        windowMutationBusy = true
        val epoch = ++windowMutationEpoch
        fun live() = windowMutationBusy && windowMutationEpoch == epoch &&
            selectionProvider() == selection && fovGeometry == geometry && isAuraDex(s) && bridge.permissionGranted &&
            fovDensity(s) == density && fovWorkArea(s) == work
        val config = FovZonePrefs.read(service)
        var captionTarget: DexTasks.Task? = null
        val runner = FovZoneRunner(
            displayId = s.displayId, work = work, config = config.copy(clipTopCaption = false), minimum = minimum,
            session = fovSession, ownPackage = service.packageName,
            configuredCount = FovZonePrefs.manualCount(service),
            command = { argv, callback -> bridge.runCommandIf(argv, ::live, callback) },
            layers = { windows.fovLayers(s.displayId, it) },
            live = ::live, later = { delay, action -> mainHandler.postDelayed({ action() }, delay) },
            log = { android.util.Log.i("DexFovZones", it) },
            onArranged = { captionTarget = it },
            onTaskCount = { count -> if (windowMutationEpoch == epoch) FovZoneUiState.update { it.copy(taskCount=count) } },
            onLearn = { learned -> if (windowMutationEpoch == epoch) {
                val updated = FovZonePrefs.learn(service,density,learned)
                FovZoneUiState.update { it.copy(minimum=updated) }
            } },
            complete = { message, changed ->
                fun finish(result: String) {
                    if (windowMutationEpoch != epoch) return
                    // Do not keep a temporary maximize target after a new verified layout/restore.
                    changed.forEach { restoreBounds.remove(s.displayId to it) }
                    windowMutationBusy = false
                    if (selectionProvider() != selection || fovDensity(s) != density || fovWorkArea(s) != work || !isAuraDex(s)) {
                        fovSession.clear()
                        restoreBounds.clear()
                        fovGeometry = null
                    }
                    FovZoneUiState.update { it.copy(busy=false,message=result) }
                    Toast.makeText(service, result, Toast.LENGTH_LONG).show()
                }
                val target = captionTarget
                if (!restore && config.clipTopCaption && target != null && live()) {
                    hideZoneCaption(s, density, target, ::live) { hidden ->
                        finish(message + " · " + service.getString(if (hidden) R.string.zone_caption_hidden
                            else R.string.zone_caption_unavailable))
                    }
                } else {
                    finish(message)
                }
            },
        )
        runner.run(restore)
        return true
    }

    /** Read-only task snapshot for the handset click picker. Never substitutes handset bounds. */
    internal fun readAnchorWorkspace(complete: (AnchorWorkspace?) -> Unit): Boolean =
        readAnchorSnapshot(interactive=true,complete=complete)

    private fun anchorCensus(snapshot:DexTasks.Snapshot,displayId:Int):List<DexTasks.Task> =
        snapshot.tasks.filter {
            it.displayId==displayId && '/' in it.component &&
                it.component.substringBefore('/')!=service.packageName &&
                it.component.substringBefore('/')!="com.android.systemui" && !DexTasks.isLauncher(it.component)
        }.sortedBy { it.id }

    private fun readAnchorSnapshot(interactive:Boolean,complete:(AnchorWorkspace?)->Unit):Boolean {
        refreshFovContext()
        val s = bounds() ?: return false
        val selection = selectionProvider() ?: return false
        val target = tuneTarget() ?: return false
        val work = fovWorkArea(s) ?: return false
        val density = fovDensity(s) ?: return false
        if (windowOperationInProgress || !isAuraDex(s)) return false
        val bridge = shellBridge()
        if (!bridge.permissionGranted) {
            if(interactive) bridge.requestPermission() // never prompt from automatic scans
            return false
        }
        val epoch = windowMutationEpoch
        val top = windows.topAppRef(s)
        var finished = false
        fun live() = !finished && !windowOperationInProgress && windowMutationEpoch == epoch &&
            selectionProvider() == selection && tuneTarget() == target &&
            bridge.permissionGranted && fovWorkArea(s) == work && fovDensity(s) == density
        fun finish(result: AnchorWorkspace?) {
            if (finished) return
            finished = true
            complete(result)
        }
        mainHandler.postDelayed({ finish(null) }, 8_000L)
        bridge.runCommandIf(DexTasks.LIST_COMMAND, ::live) { code, out ->
            if (!live()) { finish(null); return@runCommandIf }
            val snapshot = DexTasks.snapshot(out)
            val tasks = ManualZonePlan.apps(snapshot, s.displayId, service.packageName)
            val known=anchorCensus(snapshot,s.displayId)
            if (code != 0 || !snapshot.completeFor(s.displayId) ||
                known.distinctBy { it.id }.size != known.size || tasks.any { it !in known }) {
                finish(null); return@runCommandIf
            }
            val preferred = top?.let { ref ->
                val b = ref.bounds.let { DexTasks.Bounds(it.left,it.top,it.right,it.bottom) }
                tasks.singleOrNull {
                    it.component.substringBefore('/') == ref.packageName && DexTasks.near(it.bounds,b)
                }?.id
            }
            finish(AnchorWorkspace(target,work,density,tasks,preferred,known))
        }
        return true
    }

    /** Explicit task identity from the picker, never a newly focused/hovered app.
     * Actual bounds are returned only after the existing transaction verifies every move. */
    internal fun applyAnchorPlacement(workspace: AnchorWorkspace, action: AnchorWorkspace.Action,
                                      quiet:Boolean=false,historyGroup:Any?=null,
                                      autoStart:(()->Boolean)?=null,
                                      rememberProfile:AnchorQuickPolicy.Profile?=autoConfig.effective(null),
                                      complete: (String, AnchorWorkspace?) -> Unit): Boolean {
        refreshFovContext()
        val s = bounds() ?: return false
        val selection = selectionProvider() ?: return false
        val connection = tuneTarget() ?: return false
        val work = fovWorkArea(s) ?: return false
        val density = fovDensity(s) ?: return false
        if (windowOperationInProgress || !isAuraDex(s) ||
            connection != workspace.target || work != workspace.work || density != workspace.density) return false
        if(action is AnchorWorkspace.Action.Restore &&
            anchorHistory.undo(workspace,action.taskId)!=action) return false
        if(autoStart?.invoke()==false)return false
        val plan = workspace.plan(action) ?: return false
        val memoryProfile=rememberProfile
        val bridge = shellBridge()
        if (!bridge.permissionGranted) return false
        if (fovDisplay != selection || fovGeometry != (work to density)) {
            fovSession.clear(); restoreBounds.clear()
            fovDisplay = selection; fovGeometry = work to density
        }
        captionMask.clear()
        cursor.setWindowReadability(emptyList(),0f,false)
        windowMutationBusy = true
        val epoch = ++windowMutationEpoch
        var finished = false
        var verified: List<DexTasks.Task>? = null
        var lastCensus:List<DexTasks.Task>?=null
        var autoWriteCompleted=false
        fun live() = !finished && windowMutationBusy && windowMutationEpoch == epoch &&
            selectionProvider() == selection && tuneTarget() == connection &&
            bridge.permissionGranted && fovWorkArea(s) == work && fovDensity(s) == density
        fun finish(message: String, changed: Set<Int> = emptySet()) {
            if (finished) return
            finished = true
            if (windowMutationEpoch != epoch) { complete("ANCHOR_CANCELLED",null); return }
            changed.forEach { restoreBounds.remove(s.displayId to it) }
            windowMutationBusy = false
            val actual = verified?.takeIf { message.endsWith("BOUNDS_VERIFIED") }
                ?.let { verifiedTasks -> workspace.copy(tasks=verifiedTasks,
                    observed=lastCensus ?: verifiedTasks) }
            if(actual!=null) {
                anchorHistory.record(workspace,actual,plan,action,historyGroup)
                // Carry the aspect/anchor lock from generic presets, including auto A/B, to
                // subsequent manual resizing. Exact last/undo geometry is not re-anchored.
                for(m in plan.moves) {
                    val intent=when(action) {
                        is AnchorWorkspace.Action.PlacePixels -> action.spec
                        is AnchorWorkspace.Action.Place -> runCatching { AnchorPlacement.pixels(work,action.spec) }.getOrNull()
                        is AnchorWorkspace.Action.Arrange -> action.slots.filterNotNull().firstOrNull {
                            runCatching { AnchorPlacement.bounds(work,it)==m.destination }.getOrDefault(false)
                        }?.let { runCatching { AnchorPlacement.pixels(work,it) }.getOrNull() }
                        else -> null
                    }
                    if(intent!=null) anchorEdits.remember(actual,m.task.id,intent)
                    else anchorEdits.resolve(actual,m.task.id) // invalidate changed old geometry
                    if(memoryProfile!=null) actual.tasks.singleOrNull { it.id==m.task.id }?.let {
                        AnchorAutoStore.remember(service,memoryProfile,actual,it)
                    }
                }
            }
            val result = if (anchorCommandLease != null) "$message · shell still pending" else message
            FovZoneUiState.update { it.copy(busy=false,message=result) }
            if(!quiet || actual==null) Toast.makeText(service,result,Toast.LENGTH_SHORT).show()
            captionMask.refresh()
            complete(result,actual)
        }
        FovZoneUiState.update { it.copy(busy=true,message="ANCHOR_READING") }
        mainHandler.postDelayed({ finish("ANCHOR_TIMEOUT: verify window position") },55_000L)
        ManualZoneTransaction(s.displayId,service.packageName,workspace.tasks,plan,fovSession,
            command={ args,cb ->
                val lease = Any()
                check(anchorCommandLease == null)
                anchorCommandLease = lease
                try {
                    val firstAutoWrite=autoStart!=null && !autoWriteCompleted && plan.moves.any {
                        args.contentEquals(DexTasks.resizeCommand(it.task.id,it.destination))
                    }
                    // The shell worker evaluates this guard again immediately before dispatch.
                    // After any real/uncertain write, finish verification/rollback even if the
                    // user has since touched the pad or disabled auto mode.
                    bridge.runCommandIf(args,{ live() && (!firstAutoWrite || autoStart?.invoke()==true) }) { code,out ->
                        if (anchorCommandLease === lease) anchorCommandLease = null
                        if(firstAutoWrite && code!=RemoteShellBridge.COMMAND_NOT_RUN) autoWriteCompleted=true
                        cb(code,out)
                    }
                } catch (e: Exception) {
                    if (anchorCommandLease === lease) anchorCommandLease = null
                    throw e
                }
            },
            live=::live,later={ ms,action -> mainHandler.postDelayed({ action() },ms) },
            log={ android.util.Log.i("DexAnchor",it) },
            onVerified={ verified=it },
            preflight={ snapshot ->
                autoStart==null || (autoStart() &&
                    anchorCensus(snapshot,s.displayId)==workspace.observed.sortedBy { it.id })
            },
            onRead={ lastCensus=anchorCensus(it,s.displayId) },complete=::finish).run()
        return true
    }

    private fun zoneLive(z: ZonePicker): Boolean {
        val s=bounds() ?: return false
        return zonePicker===z && windowMutationBusy && windowMutationEpoch==z.epoch &&
            selectionProvider()==z.display && isAuraDex(s) && shellBridge().permissionGranted &&
            fovWorkArea(s)==z.work && fovDensity(s)==z.density &&
            FovZonePrefs.read(service)==z.config && FovZonePrefs.manualCount(service)==z.count
    }

    private fun zoneLabel(task: DexTasks.Task): String {
        val pkg=task.component.substringBefore('/')
        return runCatching {
            val pm=service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
        }.getOrDefault(pkg.substringAfterLast('.'))
    }

    private fun closeZone(z: ZonePicker, message: String?, changed: Set<Int> = emptySet()) {
        if(zonePicker!==z) return
        zonePicker=null
        if(windowMutationEpoch==z.epoch) {
            windowMutationBusy=false
            changed.forEach { restoreBounds.remove(z.display.displayId to it) }
            FovZoneUiState.update { it.copy(busy=false,message=message ?: service.getString(R.string.zone_cancelled)) }
        }
        updateAirMouse()
        updateRawTouches()
        z.closed()
        if(message!=null) Toast.makeText(service,message,Toast.LENGTH_LONG).show()
    }

    override fun cancelZonePicker() {
        val z=zonePicker ?: return
        closeZone(z,if(z.moving) service.getString(R.string.zone_interrupted) else null)
    }

    override fun beginZonePicker(preview: (RemoteZonePreview)->Unit, closed: ()->Unit): Boolean {
        refreshFovContext()
        if(zonePicker!=null) return false
        val s=bounds() ?: return rejectFov(service.getString(R.string.zone_unavailable))
        val selection=selectionProvider() ?: return rejectFov(service.getString(R.string.zone_unavailable))
        if(!isAuraDex(s)) return rejectFov(service.getString(R.string.zone_unavailable))
        if(dragging) endDrag()
        if(windowOperationInProgress) return rejectFov(service.getString(R.string.zone_busy))
        val bridge=shellBridge()
        if (!bridge.permissionGranted) {
            if (!bridge.requestPermission()) return rejectFov(bridge.permissionHint())
            return false
        }
        val work=fovWorkArea(s) ?: return rejectFov(service.getString(R.string.zone_unavailable))
        val density=fovDensity(s) ?: return rejectFov(service.getString(R.string.zone_unavailable))
        val config=FovZonePrefs.read(service)
        val count=FovZonePrefs.manualCount(service)
        val minimum=FovZonePrefs.minimum(service,density)
        val layout=runCatching { ManualZonePlan.layout(work,config,count,minimum) }.getOrNull()
        if(layout==null || !layout.feasible) return rejectFov(service.getString(R.string.zone_no_slots))
        val target=windows.topAppRef(s) ?: return rejectFov(service.getString(R.string.zone_no_target))
        if(fovDisplay!=selection || fovGeometry!=(work to density)) {
            fovSession.clear()
            restoreBounds.clear()
            fovDisplay=selection
            fovGeometry=work to density
        }
        cursor.setWindowReadability(emptyList(),0f,false)
        captionMask.clear()
        recenterGeneration++
        finishPadPress("zone picker")
        windowMutationBusy=true
        val destinations = layout.slots + ManualZonePlan.sideMidpoints(work, layout.slots)
        val z=ZonePicker(++windowMutationEpoch,selection,work,density,config,count,minimum,destinations,closed)
        zonePicker=z
        FovZoneUiState.update { it.copy(work=work,minimum=minimum,busy=true,message=service.getString(R.string.zone_loading)) }
        updateAirMouse()
        updateRawTouches()
        mainHandler.postDelayed({
            if(zonePicker===z && !z.ready) closeZone(z,service.getString(R.string.zone_unavailable))
        },8_000L)
        bridge.runCommandIf(DexTasks.LIST_COMMAND,{ zoneLive(z) }) result@{ code,out ->
            if(zonePicker!==z) return@result
            if(!zoneLive(z)) { closeZone(z,service.getString(R.string.zone_unavailable)); return@result }
            val snap=DexTasks.snapshot(out)
            val tasks=ManualZonePlan.apps(snap,s.displayId,service.packageName)
            val currentRef=windows.currentRef(s,target)
            val wb=target.bounds.let { DexTasks.Bounds(it.left,it.top,it.right,it.bottom) }
            val source=if(code==0 && snap.completeFor(s.displayId) && currentRef?.packageName==target.packageName &&
                currentRef?.bounds==target.bounds && tasks.distinctBy { it.id }.size==tasks.size)
                DexTasks.selectWindowTask(tasks,s.displayId,null,null,wb,target.packageName)
            else null
            if(source==null) { closeZone(z,service.getString(R.string.zone_no_target)); return@result }
            z.tasks=tasks
            z.source=source
            val states=ManualZonePlan.states(z.slots,tasks)
            z.plans = states.mapNotNull { state ->
                val key = state.slot.cell
                ManualZonePlan.plan(work,config,minimum,z.slots,tasks,source,key,states)?.let { key to it }
            }.toMap()
            z.ready = true
            val cells=states.mapIndexed { index,st ->
                val b=st.slot.content
                val occupant=st.occupants.singleOrNull()
                RemoteZonePreview.Cell(st.slot.cell,if (index < layout.slots.size) index+1 else 0,
                    (b.left-work.left).toFloat()/work.width,(b.top-work.top).toFloat()/work.height,
                    (b.right-work.left).toFloat()/work.width,(b.bottom-work.top).toFloat()/work.height,
                    if(st.occupants.size>1) service.getString(R.string.zone_ambiguous)
                        else occupant?.let(::zoneLabel),
                    occupant==source,st.slot.cell in z.plans)
            }
            preview(RemoteZonePreview(zoneLabel(source), z.work.width.toFloat() / z.work.height, cells))
            mainHandler.postDelayed({
                if(zonePicker===z && !z.moving) closeZone(z,service.getString(R.string.zone_cancelled))
            },45_000L)
        }
        return true
    }

    override fun chooseZone(key: String): Boolean {
        val z=zonePicker ?: return false
        if(z.moving) return false
        if(!zoneLive(z)) { closeZone(z,service.getString(R.string.zone_unavailable)); return false }
        val plan=z.plans[key] ?: return false
        z.moving=true
        val bridge=shellBridge()
        val runner=ManualZoneTransaction(z.display.displayId,service.packageName,z.tasks,plan,fovSession,
            command={ args,cb -> bridge.runCommandIf(args,{ zoneLive(z) },cb) },
            live={ zoneLive(z) },later={ ms,action -> mainHandler.postDelayed({ action() },ms) },
            log={ android.util.Log.i("DexManualZone",it) },
            complete={ status,changed ->
                val message=if(status.endsWith("BOUNDS_VERIFIED")) service.getString(R.string.zone_done,status.substringBefore(" ·"))
                    else service.getString(R.string.zone_result,status)
                val source = z.source
                val display = bounds()
                if (status.endsWith("BOUNDS_VERIFIED") && z.config.clipTopCaption && source != null && display != null) {
                    val destination = plan.moves.lastOrNull { it.task.id == source.id }?.destination ?: source.bounds
                    hideZoneCaption(display, z.density, source.copy(bounds=destination), { zoneLive(z) }) { hidden ->
                        closeZone(z, message + " · " + service.getString(if (hidden) R.string.zone_caption_hidden
                            else R.string.zone_caption_unavailable), changed)
                    }
                } else closeZone(z,message,changed)
            })
        mainHandler.postDelayed({
            if(zonePicker===z) closeZone(z,service.getString(R.string.zone_interrupted),plan.moves.map { it.task.id }.toSet())
        },55_000L)
        runner.run()
        return true
    }

    override fun restoreIfMaximized() = mutateWindow(close = false, restoreOnly = true)

    /** Pre-maximize bounds, stored only after a verified resize, keyed by display and task. */
    private data class SavedWindowBounds(val component: String,val bounds: DexTasks.Bounds,
        val maximizedBounds: DexTasks.Bounds? = null)
    private val restoreBounds = HashMap<Pair<Int, Int>, SavedWindowBounds>()

    private fun mutateWindow(close: Boolean, restoreOnly: Boolean) {
        val s = bounds() ?: return windowFailure("외부 화면 없음")
        val name = if (close) "closeActive" else if (restoreOnly) "restoreIfMaximized" else "toggleMaximize"
        val selection = selectionProvider()
        val work = fovWorkArea(s)
        val full = DexTasks.Bounds(0,0,s.width,s.height)
        if (!close && isAuraDex(s) && work == null) return windowFailure("DeX 작업 영역 확인 불가")
        if (windowOperationInProgress) {
            windowFailure("이전 창 제어 확인 중")
            return
        }
        cursor.setWindowReadability(emptyList(),0f,false)
        captionMask.clear()
        windowMutationBusy = true
        val epoch = ++windowMutationEpoch
        fun live() = windowMutationBusy && windowMutationEpoch == epoch && selectionProvider() == selection
        fun finish(message: String? = null) {
            if (windowMutationEpoch != epoch) return
            windowMutationBusy = false
            if (message != null && selectionProvider()?.displayId == s.displayId) windowFailure(message)
        }
        mainHandler.postDelayed({
            if (live()) finish(service.getString(R.string.dex_window_command_timeout))
        }, 20_000L)
        withActionCursor(s, name) { point, source, decor ->
            if (!live()) { finish(); return@withActionCursor }
            if (point == null || (work != null && !work.contains(point.first,point.second))) {
                finish("창 제어: 커서를 실제 앱 창 안에 놓으세요 (독/바탕화면 제외)")
                return@withActionCursor
            }
            val ref = windows.refAt(s,point.first,point.second)
            if (ref == null) {
                finish("창 제어: 커서 아래 대상 앱을 확인할 수 없음")
                return@withActionCursor
            }
            val bridge = shellBridge()
            fun captionFallback(reason: String, task: DexTasks.Task? = null, expected: DexTasks.Bounds? = null) {
                if (!live()) { finish(); return }
                val target = ref
                if (target == null) {
                    finish("창 제어 실패: 대상 창을 확인할 수 없음")
                    return
                }
                // Verify the same target still exists; never act on another app under a moved cursor.
                val still = windows.currentRef(s, target)
                if (still == null || still.bounds != target.bounds) {
                    finish("창 제어 결과 확인 불가: 대상 창이 변경됨")
                    return
                }
                logAction("$name caption fallback: $reason window=${target.id}")
                if (!windows.performAtRef(s, target, close, restoreOnly, decor, work)) {
                    finish("창 제어 실패: 제목 표시줄 확인 불가. 추측 탭 하지 않음. " +
                        if (!bridge.permissionGranted) bridge.permissionHint() else "")
                    return
                }
                mainHandler.postDelayed({
                    if (!live()) { finish(); return@postDelayed }
                    if (task != null && bridge.permissionGranted) {
                        bridge.runCommand(DexTasks.LIST_COMMAND) { code, output ->
                            if (!live()) { finish(); return@runCommand }
                            val result = if (code == 0) DexTasks.readback(task, expected, DexTasks.snapshot(output))
                                else DexTasks.Readback.UNKNOWN
                            logAction("$name caption readback=$result task=${task.id}")
                            if (result == DexTasks.Readback.APPLIED && !close && expected != null &&
                                DexTasks.isMaximized(expected,full,work)) {
                                restoreBounds[s.displayId to task.id] = SavedWindowBounds(task.component,task.bounds)
                            }
                            finish(if (result == DexTasks.Readback.APPLIED) null else "창 제어 결과 확인 불가: $result")
                        }
                    } else {
                        val changed = windows.changedAtRef(s, target, close)
                        logAction("$name accessibility readback changed=$changed window=${target.id}")
                        finish(if (changed == true) null else "창 제어 결과 확인 불가 (Shizuku로 재시도 권장)")
                    }
                }, 600L)
            }
            if (!bridge.permissionGranted) {
                captionFallback("Shizuku unavailable")
                return@withActionCursor
            }
            bridge.runCommand(DexTasks.LIST_COMMAND) listResult@{ code, output ->
                if (!live()) { finish(); return@listResult }
                val snapshot = DexTasks.snapshot(output)
                val wb = ref.bounds.let { DexTasks.Bounds(it.left,it.top,it.right,it.bottom) }
                val task = if (code == 0 && snapshot.completeFor(s.displayId))
                    DexTasks.selectWindowTask(snapshot.tasks,s.displayId,point.first,point.second,wb,ref.packageName)
                        ?.takeIf { it.bounds.contains(point.first,point.second) && it.component.substringBefore('/') == ref.packageName }
                    else null
                if (task == null) {
                    logAction("$name no unambiguous task display=${s.displayId} exit=$code window=$wb")
                    finish("창 제어: 작업 ID 매칭 실패 · 다른 창에 명령하지 않음")
                    return@listResult
                }
                val saved = restoreBounds[s.displayId to task.id]?.takeIf { it.component==task.component }
                val maximized = DexTasks.isMaximized(task.bounds,full,work) ||
                    (saved?.maximizedBounds == task.bounds)
                if (restoreOnly && !maximized) {
                    captionFallback("task not display-sized; restore caption only")
                    return@listResult
                }
                val key = s.displayId to task.id
                // Restore the predecessor's hardware-tested full-display resize for this
                // explicit button. FOV tiling still reserves the work area.
                val expected = if (close) null else if (maximized)
                    DexTasks.toggleWorkBounds(full,full,work,saved?.bounds)
                else full
                val still = windows.currentRef(s,ref)
                if (!live() || still == null || still.packageName!=ref.packageName || still.bounds!=ref.bounds) {
                    finish("창 제어: 대상이 변경되어 중단")
                    return@listResult
                }
                val command = if (expected == null) DexTasks.removeCommand(task.id) else DexTasks.resizeCommand(task.id, expected)
                logAction("$name point=$point ($source) task=${task.id} ${task.component} ${task.bounds} -> $expected")
                bridge.runCommandIf(command, { live() && bridge.permissionGranted }) commandResult@{ exit, out ->
                    if (!live()) { finish(); return@commandResult }
                    logAction("$name command exit=$exit ${out.trim().take(240)}; verifying")
                    if (exit != 0) {
                        finish("창 제어 명령 실패 (exit=$exit) · 자동 캡션 탭 하지 않음")
                        return@commandResult
                    }
                    fun verify(retry: Boolean) {
                        if (!live()) { finish(); return }
                        bridge.runCommand(DexTasks.LIST_COMMAND) readResult@{ readExit, readOut ->
                            if (!live()) { finish(); return@readResult }
                            val report = DexTasks.snapshot(readOut)
                            var result = if (readExit == 0) DexTasks.readback(task,expected,report)
                                else DexTasks.Readback.UNKNOWN
                            if (!close && !maximized && readExit == 0 &&
                                (DexTasks.readback(task,full,report)==DexTasks.Readback.APPLIED ||
                                 (work != null && DexTasks.readback(task,work,report)==DexTasks.Readback.APPLIED))) {
                                result = DexTasks.Readback.APPLIED
                                logAction("$name system accepted full resize")
                            }
                            logAction("$name task=${task.id} readback=$result exit=$readExit")
                            when (result) {
                                DexTasks.Readback.APPLIED -> {
                                    if (expected == null) restoreBounds.remove(key)
                                    else if (!maximized) restoreBounds[key] = SavedWindowBounds(task.component,task.bounds,
                                        report.tasks.singleOrNull { it.id==task.id && it.displayId==s.displayId &&
                                            it.component==task.component }?.bounds)
                                    else restoreBounds.remove(key)
                                    finish()
                                }
                                DexTasks.Readback.UNCHANGED -> if (retry) mainHandler.postDelayed({ verify(false) }, 400L)
                                    else finish("창 제어 결과 미확인 · 다른 동작으로 대체하지 않음")
                                DexTasks.Readback.UNKNOWN -> if (retry) mainHandler.postDelayed({ verify(false) }, 400L)
                                    else finish("창 제어 결과 확인 불가: 작업 목록을 읽지 못함")
                                DexTasks.Readback.OTHER_CHANGE ->
                                    finish("창 제어 결과 확인 불가: 창 상태가 예상과 다름")
                            }
                        }
                    }
                    mainHandler.postDelayed({ verify(true) }, 300L)
                }
            }
        }
    }

    private fun windowFailure(message: String) {
        android.util.Log.w(logTag, message)
        Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
    }

    override fun minimizeActive() {
        if (windowOperationInProgress) { windowFailure("이전 창 제어 확인 중"); return }
        val s = bounds()
        if (s == null) {
            logAction("minimizeActive: no display")
            return
        }
        withActionCursor(s, "minimizeActive") { p, source, decor ->
            val ok = windows.minimize(s, p?.first, p?.second, decor)
            logAction("minimizeActive point=$p ($source) display=${s.displayId} -> $ok")
        }
    }

    override fun closeActive() = mutateWindow(close = true, restoreOnly = false)

    override fun swipeActive(up: Boolean) {
        if (anchorMenuOpen || zonePicker!=null) return
        if (useSystemCursor()) {
            if (selectionProvider() == null) return
            // Like a desktop scroll button: ↑ shows content nearer the top (wheel away from the user).
            val sent = sendMouse(encoder.wheel(if (up) BUTTON_WHEEL_NOTCHES else -BUTTON_WHEEL_NOTCHES), MouseSource.OTHER)
            logEvery("swipe") { "action swipeActive up=$up system wheel sent=$sent" }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSwipeAt < 320L) return
        lastSwipeAt = now
        val s = bounds() ?: return
        val p = cursor.cursorPosition
        val b = windows.boundsAt(s, p?.first, p?.second)
            ?: android.graphics.Rect(0, 0, s.width, s.height)
        val swipe = RemoteControlMath.activeSwipe(b.left, b.top, b.right, b.bottom, up)
        gestures.swipe(swipe.x1, swipe.y1, swipe.x2, swipe.y2, 260L, s.displayId)
        logEvery("swipe") { "action swipeActive up=$up overlay in $b display=${s.displayId}" }
    }

    override fun scroll(notches: Int) {
        if (anchorMenuOpen || zonePicker!=null || notches == 0 || selectionProvider() == null) return
        if (useSystemCursor()) {
            val sent = sendMouse(encoder.wheel(notches), MouseSource.PAD)
            logEvery("scroll") { "action scroll notches=$notches system sent=$sent" }
            return
        }
        // Overlay cursor: one swipe per call, fingers up (negative) = swipe up, the mapping the
        // overlay touchpad's one-swipe-per-gesture uses.
        swipeActive(up = notches < 0)
    }

    override fun secondaryClick() {
        if (anchorMenuOpen || zonePicker!=null || selectionProvider() == null || !useSystemCursor()) {
            logAction("secondaryClick ignored (no display or overlay cursor)")
            return
        }
        onPointerInput(dragging)
        val sent = sendMouse(encoder.click(SystemMouseEncoder.BTN_RIGHT), MouseSource.PAD)
        logAction("secondaryClick sent=$sent")
    }

    override fun setSystemCursor(enabled: Boolean) {
        prefs.systemCursor = enabled
        // Asked for explicitly: try again even after an open failed this session.
        if (enabled) openFailure = null
        updateSystemMouse()
        updateRawTouches()
        logAction("setSystemCursor enabled=$enabled systemMode=${systemMode()}")
    }

    /**
     * Clicks the input field focused on the DeX display (the active window's first) so its app shows
     * the IME, after letting the soft keyboard show next to a hardware keyboard
     * ([AccessibilityService.SHOW_MODE_IGNORE_HARD_KEYBOARD]). A field that takes no click is
     * reached through its nearest clickable ancestor. Without a focused editable field, an editable
     * field of the DeX window under the cursor is focused and clicked instead ([inputUnderCursor];
     * user 2026-11-19: the toast alone left the user to aim at the field first). Only when there is
     * none either, a toast asks to click one, on the phone and on the DeX display, where the user
     * is looking.
     */
    override fun showKeyboard() {
        val s = selectionProvider()
        if (s == null) {
            logAction("keyboard: no display")
            return
        }
        val modeNote = allowSoftKeyboard()
        val input = focusedInput(s.displayId)
        if (input != null) {
            val clicked = clickForIme(input)
            logAction("keyboard: focused ${input.className} window=${input.windowId} clicked=$clicked display=${s.displayId} ($modeNote)")
            return
        }
        val point = if (useSystemCursor()) systemCursor.position(s.displayId, SYSTEM_CURSOR_MAX_AGE_MS) else cursor.cursorPosition
        val found = inputUnderCursor(s.displayId, point)
        if (found != null) {
            val (field, how) = found
            val focused = field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val clicked = clickForIme(field)
            logAction(
                "keyboard: no focused field; $how ${field.className} window=${field.windowId} at $point " +
                    "focused=$focused clicked=$clicked display=${s.displayId} ($modeNote)",
            )
            return
        }
        logAction("keyboard: no focused field and no editable field in the window under $point on display ${s.displayId} ($modeNote); toast")
        val hint = "먼저 입력창을 클릭하세요"
        Toast.makeText(service, hint, Toast.LENGTH_SHORT).show()
        // A toast made from a context of the DeX display shows there (text toasts carry their display).
        service.getSystemService(DisplayManager::class.java)?.getDisplay(s.displayId)?.let { display ->
            runCatching { Toast.makeText(service.createDisplayContext(display), hint, Toast.LENGTH_SHORT).show() }
                .onFailure { android.util.Log.w(logTag, "keyboard: DeX toast failed", it) }
        }
    }

    /**
     * An editable, visible field in the DeX application window under [point] (the topmost window
     * containing it; the active window without a point or a window there): the one whose bounds
     * contain [point], else the first in the window's tree order. Paired with how it was picked, for
     * the log. Null when that window has none.
     */
    private fun inputUnderCursor(displayId: Int, point: Pair<Float, Float>?): Pair<AccessibilityNodeInfo, String>? {
        val windows = try {
            service.windowsOnAllDisplays.get(displayId).orEmpty()
        } catch (e: Exception) {
            android.util.Log.w(logTag, "windowsOnAllDisplays failed: ${e.message}")
            emptyList()
        }
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val bounds = android.graphics.Rect()
        val window = point?.let { (x, y) ->
            apps.filter { w ->
                w.getBoundsInScreen(bounds)
                bounds.contains(x.toInt(), y.toInt())
            }.maxByOrNull { it.layer }
        } ?: apps.firstOrNull { it.isActive } ?: return null
        val root = window.root ?: return null
        val editable = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited < IME_SEARCH_MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isEditable && node.isVisibleToUser && node.isEnabled) editable += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        if (point != null) {
            editable.firstOrNull { node ->
                node.getBoundsInScreen(bounds)
                bounds.contains(point.first.toInt(), point.second.toInt())
            }?.let { return it to "field under the cursor" }
        }
        return editable.firstOrNull()?.let { it to "first field of the window" }
    }

    /**
     * Sets the soft keyboard show mode to [AccessibilityService.SHOW_MODE_IGNORE_HARD_KEYBOARD]
     * (the IME shows even with a hardware keyboard attached), remembering the mode before for
     * [restoreKeyboardShowMode]. Returns a note for the log.
     */
    private fun allowSoftKeyboard(): String {
        val controller = service.softKeyboardController
        val mode = controller.showMode
        if (mode == AccessibilityService.SHOW_MODE_IGNORE_HARD_KEYBOARD) return "showMode already $mode"
        val ok = controller.setShowMode(AccessibilityService.SHOW_MODE_IGNORE_HARD_KEYBOARD)
        if (ok && savedKeyboardShowMode == null) savedKeyboardShowMode = mode
        return "showMode $mode -> ${AccessibilityService.SHOW_MODE_IGNORE_HARD_KEYBOARD} ok=$ok"
    }

    /** Puts back the soft keyboard show mode [allowSoftKeyboard] replaced, if any. */
    private fun restoreKeyboardShowMode() {
        val mode = savedKeyboardShowMode ?: return
        savedKeyboardShowMode = null
        runCatching { service.softKeyboardController.setShowMode(mode) }
            .onSuccess { android.util.Log.d(logTag, "soft keyboard showMode restored to $mode ok=$it") }
            .onFailure { android.util.Log.w(logTag, "soft keyboard showMode restore failed", it) }
    }

    /**
     * The editable node holding input focus on [displayId]: the windows' roots are searched with
     * the active window first, then the focused one, then the rest from the top. Null when none.
     */
    private fun focusedInput(displayId: Int): AccessibilityNodeInfo? {
        val windows = try {
            service.windowsOnAllDisplays.get(displayId).orEmpty()
        } catch (e: Exception) {
            android.util.Log.w(logTag, "windowsOnAllDisplays failed: ${e.message}")
            emptyList()
        }
        val ordered = windows.sortedWith(
            compareByDescending<AccessibilityWindowInfo> { it.isActive }
                .thenByDescending { it.isFocused }
                .thenByDescending { it.layer },
        )
        for (window in ordered) {
            val focus = window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: continue
            if (focus.isEditable) return focus
        }
        return null
    }

    /** Clicks [input], or the nearest clickable ancestor (up to [IME_CLICK_MAX_ANCESTORS] up) when it takes no click. */
    private fun clickForIme(input: AccessibilityNodeInfo): Boolean {
        if (input.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var node = input.parent
        var depth = 0
        while (node != null && depth < IME_CLICK_MAX_ANCESTORS) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            node = node.parent
            depth++
        }
        return false
    }

    override fun launchSlot(slot: Int) {
        val s = selectionProvider() ?: return
        val pkg = prefs.packageFor(slot) ?: return
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            logAction("launchSlot slot=$slot pkg=$pkg: no launch intent")
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val options = ActivityOptions.makeBasic().apply { launchDisplayId = s.displayId }
        runCatching { service.startActivity(intent, options.toBundle()) }
            .onSuccess { android.util.Log.d(logTag, "launchSlot slot=$slot pkg=$pkg display=${s.displayId}") }
            .onFailure { android.util.Log.w(logTag, "launchSlot failed slot=$slot pkg=$pkg display=${s.displayId}", it) }
    }

    override fun pickSlot(slot: Int) {
        val intent = Intent(service, RemoteAppPickerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(RemoteDockPrefs.EXTRA_SLOT, slot)
        }
        val options = ActivityOptions.makeBasic().apply {
            launchDisplayId = Display.DEFAULT_DISPLAY
        }
        runCatching { service.startActivity(intent, options.toBundle()) }
            .onSuccess { logAction("pickSlot slot=$slot") }
            .onFailure { android.util.Log.w(logTag, "pickSlot failed slot=$slot", it) }
    }

    /** Sends [keyCode] to the selected display through the shell; null without a display. */
    private fun dispatchKey(keyCode: String): RemoteShellBridge.DispatchResult? {
        val s = selectionProvider() ?: return null
        val result = shellBridge().keyEvent(s.displayId, keyCode)
        if (result == RemoteShellBridge.DispatchResult.UNAVAILABLE) {
            android.util.Log.w(logTag, "display-targeted key unavailable: $keyCode display=${s.displayId}")
        }
        return result
    }

    private fun shellBridge(): RemoteShellBridge =
        shell ?: RemoteShellBridge(service, ::onShizukuEvent).also { shell = it }

    /**
     * New input may go to the system cursor: switched on, the virtual mouse open and its input
     * device present, no fallback. (The mouse is only opened on a DeX desktop display.)
     */
    private fun systemMode(): Boolean =
        prefs.systemCursor && !displayFallback && shell?.mouseReady == true && mouseDevice.present

    /** Where pointer input goes now: a held drag stays on the cursor it began with. */
    private fun useSystemCursor(): Boolean = if (dragging) dragSystem else systemMode()

    /**
     * A point that targets the window under the system cursor, from the last hover event on [s]:
     * a spot of that window no other window covers. When the hovered window is an application
     * window that cannot be targeted (the desktop, covered, gone) the active window is used
     * (null); when it is not an application window (a SystemUI caption bar), the hovered view's
     * centre, so the window below that caption is picked.
     */
    private fun hoverPoint(s: DisplayBounds): Pair<Float, Float>? {
        val hover = hoverTarget.last(s.displayId) ?: return null
        windows.pointForWindow(s, hover.windowId)?.let { return it }
        if (windows.isApplicationWindow(s, hover.windowId)) return null
        return hover.x to hover.y
    }

    /**
     * Sends one event batch from [source] (a [MouseSource]) to the virtual mouse; a batch that
     * finds the shell gone hands over to the overlay. True when the batch went out (false: nothing
     * to send, or dropped).
     */
    private fun sendMouse(events: IntArray?, source: Int): Boolean {
        if (events == null) return false
        val bridge = shell ?: return false
        val sent = bridge.mouseEvents(events, source)
        if (!sent && !bridge.mouseReady) notifyModeIfChanged()
        return sent
    }

    /** Logs a panel action and its outcome (diagnostics, spec J item 2). */
    private fun logAction(message: String) {
        android.util.Log.d(logTag, "action $message")
    }

    /** Logs [message] unless a line of this [kind] was logged within [DIAG_LOG_INTERVAL_MS]. */
    private inline fun logEvery(kind: String, message: () -> String) {
        val now = SystemClock.uptimeMillis()
        val last = diagLoggedAt[kind]
        if (last != null && now - last < DIAG_LOG_INTERVAL_MS) return
        diagLoggedAt[kind] = now
        android.util.Log.d(logTag, message())
    }

    /**
     * Counts one system-cursor move ([sent] null: below a whole pixel, nothing sent); the counts go
     * to the log one second after the first move of a window ([flushMoveStats]).
     */
    private fun countSystemMove(fromAir: Boolean, sent: Boolean?) {
        when (sent) {
            null -> moveSubPixel++
            true -> moveSent++
            false -> moveDropped++
        }
        if (fromAir) movesFromAir++ else movesFromPad++
        if (moveStatsPending) return
        moveStatsPending = true
        mainHandler.postDelayed(moveStatsFlush, DIAG_LOG_INTERVAL_MS)
    }

    private fun flushMoveStats() {
        moveStatsPending = false
        android.util.Log.d(
            logTag,
            "system cursor moves in 1 s: batches sent=$moveSent dropped=$moveDropped subPixel=$moveSubPixel " +
                "(pad=$movesFromPad air=$movesFromAir) systemMode=${systemMode()} systemDrag=${dragging && dragSystem} " +
                "mouseReady=${shell?.mouseReady} devicePresent=${mouseDevice.present} " +
                "display=${selectionProvider()?.displayId}",
        )
        moveSent = 0
        moveDropped = 0
        moveSubPixel = 0
        movesFromPad = 0
        movesFromAir = 0
    }

    /** Which [systemMode] conditions are false (and the open state), for the diagnostics. */
    private fun systemModeBlockers(): String {
        val bridge = shell
        val reasons = ArrayList<String>()
        if (!prefs.systemCursor) reasons += "switched off"
        if (displayFallback) reasons += "display fallback"
        when {
            bridge == null -> reasons += "no shell bridge"
            !bridge.mouseReady -> reasons += "mouse not ready (Shizuku permission=${bridge.permissionGranted})"
        }
        if (!mouseDevice.present) reasons += "input device absent"
        if (dragging && !dragSystem) reasons += "overlay drag held"
        if (reasons.isEmpty()) reasons += "none"
        return reasons.joinToString() +
            " [openPending=$openPending awaitingDevice=$awaitingDevice openFailure=$openFailure session=$sessionDisplayId]"
    }

    /** For an action log: why the overlay cursor served although the system cursor is on. */
    private fun overlayNote(): String =
        if (prefs.systemCursor) " (system cursor on, but: ${systemModeBlockers()})" else ""

    /**
     * Opens or closes the virtual mouse for the current state: open while a DeX display is selected
     * (the shell refuses the open when the system pointer is elsewhere, [PointerDisplayCheck]), [RemoteDockPrefs.systemCursor] is on and no fallback was taken. A failed
     * open is only retried by [recheck] (a panel touch) when [SystemMouseRetry] allows it;
     * [onShizukuEvent] retries the others it allows. [recheck] also re-opens a mouse that is open
     * but whose input device went away: the shell side's open restarts a uinput that died.
     */
    private fun updateSystemMouse(recheck: Boolean = false) {
        val s = selectionProvider()
        if (s?.displayId != sessionDisplayId) {
            // A new display session: what the last one learned no longer applies.
            sessionDisplayId = s?.displayId
            displayFallback = false
            openFailure = null
            mismatchCount = 0
            recenterGeneration++
        }
        if (s == null || !prefs.systemCursor || displayFallback) {
            stopSystemMouse()
            return
        }
        if (!trackerTried) {
            trackerTried = true
            systemCursor.enable(service)
            hoverTarget.enable(service)
        }
        if (openPending) return
        val bridge = shellBridge()
        val failure = openFailure
        when {
            bridge.mouseReady -> if (recheck) openSystemMouse(bridge, s.displayId)
            failure == null -> openSystemMouse(bridge, s.displayId)
            recheck && SystemMouseRetry.shouldRetry(failure, MouseRetryTrigger.TOUCH, bridge.permissionGranted) ->
                openSystemMouse(bridge, s.displayId)
        }
    }

    /**
     * A touch on the panel: when the system cursor is wanted but not working (the shell service was
     * lost, an open failed in a way worth retrying, or uinput died and took its input device with
     * it), try again, at most every [MOUSE_RECHECK_MS]. A working mouse is left alone; a uinput
     * that dies shows up as [mouseDevice] losing the device.
     */
    private fun recheckSystemMouse() {
        if (!prefs.systemCursor || openPending || (shell?.mouseReady == true && mouseDevice.present)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastMouseCheckAt < MOUSE_RECHECK_MS) return
        lastMouseCheckAt = now
        updateSystemMouse(recheck = true)
    }

    /**
     * Sends an open. It completes when the shell answered "ok" and the input device exists: uinput
     * answers before it has created the device and may fail to, so a device that does not appear
     * within [MOUSE_DEVICE_WAIT_MS] fails the open as a shell error.
     */
    private fun openSystemMouse(bridge: RemoteShellBridge, displayId: Int) {
        val request = ++openRequest
        openPending = true
        awaitingDevice = false
        mouseRequested = true
        // Followed from before the open, so the device's arrival is not missed.
        mouseDevice.start()
        bridge.openMouse(displayId) { result ->
            if (request != openRequest || bridge !== shell) return@openMouse
            if (result != MouseOpenResult.OPENED) {
                failOpen(bridge, result)
                return@openMouse
            }
            openFailure = null
            if (mouseDevice.present) {
                openPending = false
                notifyModeIfChanged()
                return@openMouse
            }
            awaitingDevice = true
            mainHandler.postDelayed({
                if (request != openRequest || bridge !== shell || !awaitingDevice) return@postDelayed
                android.util.Log.w(logTag, "virtual mouse device did not appear within $MOUSE_DEVICE_WAIT_MS ms")
                // A shell service lost meanwhile explains it (and may come back); otherwise uinput failed.
                failOpen(bridge, if (bridge.mouseReady) MouseOpenResult.SHELL_ERROR else MouseOpenResult.DISCONNECTED)
            }, MOUSE_DEVICE_WAIT_MS)
        }
    }

    /** Ends an open that failed with [result]: the overlay cursor serves, and the shell's mouse is closed. */
    private fun failOpen(bridge: RemoteShellBridge, result: MouseOpenResult) {
        android.util.Log.w(logTag, "virtual mouse unavailable ($result); the Remote keeps the overlay cursor")
        openPending = false
        awaitingDevice = false
        openFailure = result
        if (dragging && dragSystem) endDrag()
        // A failed re-open leaves the bridge's open state as it was: clear it.
        bridge.closeMouse()
        mouseRequested = false
        mouseDevice.stop()
        notifyModeIfChanged()
    }

    /** [mouseDevice] saw the virtual mouse's input device appear or go away. */
    private fun onMouseDeviceChanged(present: Boolean) {
        if (present) {
            if (awaitingDevice) {
                awaitingDevice = false
                openPending = false
            }
        } else if (mouseRequested && !openPending) {
            // uinput died on its own (its events are oneway, so nothing else says so).
            android.util.Log.w(logTag, "virtual mouse device went away; overlay cursor until a touch re-opens it")
            if (dragging && dragSystem) endDrag()
        }
        notifyModeIfChanged()
    }

    /**
     * Shizuku started or its permission was granted (also after the bridge stopped waiting for the
     * prompt): retry an open that failed for want of it, as [SystemMouseRetry] allows.
     */
    private fun onShizukuEvent(trigger: MouseRetryTrigger) {
        val bridge = shell ?: return
        val failure = openFailure ?: return
        if (!SystemMouseRetry.shouldRetry(failure, trigger, bridge.permissionGranted)) return
        android.util.Log.i(logTag, "Shizuku $trigger; retrying the virtual mouse after $failure")
        openFailure = null
        updateSystemMouse()
    }

    /** Closes the virtual mouse (a held system drag is released first) and stops tracking the cursor. Idempotent. */
    private fun stopSystemMouse() {
        if (dragging && dragSystem) endDrag()
        recenterGeneration++
        openRequest++
        openPending = false
        awaitingDevice = false
        if (mouseRequested) {
            shell?.closeMouse()
            mouseRequested = false
        }
        mouseDevice.stop()
        if (systemCursor.isEnabled) systemCursor.disable(service)
        hoverTarget.disable(service)
        trackerTried = false
        encoder.reset()
        notifyModeIfChanged()
    }

    /** Re-renders the panel (touchpad hints, toggle) when the cursor mode changed. */
    private fun notifyModeIfChanged() {
        val now = systemMode()
        if (now == reportedSystemMode) return
        reportedSystemMode = now
        // A fresh start for the system cursor: no fractional pixels from before.
        if (now) encoder.reset()
        android.util.Log.i(logTag, if (now) "Remote drives the DeX system cursor" else "Remote uses the overlay cursor")
        panel.refresh()
    }

    private fun bounds(): DisplayBounds? = selectionProvider()?.let {
        DisplayBounds(it.width, it.height, it.displayId)
    }

    private companion object {
        /** Air-mouse motion undone when a finger lands on the touchpad. */
        const val AIR_REWIND_MS = 80L

        /** The air mouse stays still this long after the finger leaves the touchpad. */
        const val AIR_RELEASE_FREEZE_MS = 120L

        /**
         * Air motion of the first moments of a pad press is dropped, not captured: pressing tilts
         * the phone (the onset jolt), and that is not aiming.
         */
        const val AIR_PRESS_JOLT_MS = 80L

        /**
         * Shadow log only: held air motion (as an angle, 2.3 degrees) at which an early "aim to
         * drag" would have fired. Logged per press to calibrate one; the reviews rejected acting
         * on it untested (it misfires on deliberate taps and slow strokes).
         */
        const val AIR_SHADOW_DRAG_RAD = 0.04f

        /** Longest wait of a window button for the shell's cursor reading ([withActionCursor]). */
        const val WINDOW_ACTION_SHELL_WAIT_MS = 400L

        /** Wheel notches of one ↑ / ↓ button press with the system cursor. */
        const val BUTTON_WHEEL_NOTCHES = 5

        /** A tracked system cursor position older than this is not used. */
        const val SYSTEM_CURSOR_MAX_AGE_MS = 60_000L

        /** Wait after a recenter move before the shell reads where it went (dumpsys lags the move). */
        const val RECENTER_QUERY_SETTLE_MS = 120L

        /** Recenter: most moves of the closed loop. */
        const val RECENTER_MAX_MOVES = 8

        /** Recenter without a position: two full reports per axis, beyond any display. */
        const val RECENTER_PUSH_PX = 2f * SystemMouseEncoder.MAX_REL

        /** Events in a row from the virtual mouse on a wrong display before the fallback. */
        const val DISPLAY_MISMATCH_LIMIT = 3

        /** Least time between two re-opens of a virtual mouse that is wanted but not working, on touch. */
        const val MOUSE_RECHECK_MS = 5_000L

        /**
         * How long an open that the shell answered "ok" waits for the input device. uinput is an
         * app_process JVM: it boots, parses the register line and creates the device in a few
         * hundred ms, more on a cold or busy phone.
         */
        const val MOUSE_DEVICE_WAIT_MS = 3_000L

        /** How often a started glasses IMU is checked for coming alive or going quiet. */
        const val HEAD_LIVE_CHECK_MS = 1_000L

        /** A glasses IMU without rates for longer than this counts as not live. */
        const val HEAD_QUIET_MS = 2_000L

        /** Ancestors of a focused field that [showKeyboard] tries when the field takes no click. */
        const val IME_CLICK_MAX_ANCESTORS = 3

        /** Most nodes [inputUnderCursor] walks in one window (a long list stays cheap). */
        const val IME_SEARCH_MAX_NODES = 2_000

        /** Least time between two diagnostic lines of one kind. */
        const val DIAG_LOG_INTERVAL_MS = 1_000L
    }
}
