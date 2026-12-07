package com.raphael.handmouse.remote

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.raphael.handmouse.SettingsActivity
import com.raphael.handmouse.R
import com.raphael.handmouse.service.DimTileService
import com.raphael.handmouse.util.Prefs
import com.raphael.handmouse.util.KEY_DIM_AUTO
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Remote panel on the phone display: a floating button that expands into the DeX touchpad
 * with three primary thumb controls (Air, Back, Window); settings and close in the existing sheet.
 * The more menu holds keyboard, settings, handedness override and quick apps. The panel uses
 * an application overlay, below the system shade, not an accessibility overlay.
 *
 * The panel is drawn upright for a hold the user chose ([RemoteDockPrefs.panelHold], spec
 * 2026-11-17 sections B and N); the orientation sensor never turns it. The rendered view sits in a
 * [RotatedFrame] turned by the content quarter turns (the hold against the display rotation), the
 * layout (portrait or landscape) follows the hold alone, and the floating corner is an upright one.
 * The touchpad and the air mouse take their axes from the same hold. The sensor only drives a
 * rotate chip under the touchpad's top row ([RotationSuggestion], shown and hidden in place); the ⚙
 * sheet's "↻ 지금 방향" turns the panel to the hold the phone is in now. A display rotation turns
 * the panel in place, so it stays where it physically was. A re-render that is asked for while a
 * finger is anywhere on the panel runs after the finger lifts, because it would cut the touch.
 *
 * Every press on the panel (touchpad or button) also holds the air mouse still through
 * [RemoteActions.padTouch], so the jolt of the press does not move the cursor a button acts at.
 * A phone screen that is off counts as a collapsed panel for [RemoteActions.setPanelExpanded].
 * The floating one-shot controls act when the finger lands ([actOnPress]), because the
 * accessibility input filter may cancel a touch while another input device sends events.
 * Rail and scrollable settings controls commit on a real lift ([releaseAction]); a haptic
 * signals when a hold is ready, and sliding away cancels it. Only ordinary Air/Back taps retain
 * explicit input-filter cancellation recovery. Window actions never dispatch on cancellation.
 *
 * The touchpad's gestures live in a [PadGestureMachine] (see its doc: tap, long-press drag,
 * tap-drag, two-finger wheel or swipe and right click, three-finger back). It outlives re-renders,
 * so a tap-drag stays armed across one. A drag that starts or ends is felt as a short vibration of
 * the panel. A [PanelTouchRouter] feeds it: from the touchscreen's raw frames while the shell
 * delivers them ([rawTouchFrame], [rawTouchStatus]; the input filter that cancels the window's own
 * touch once the virtual mouse sends never sees those), otherwise from the window's touch events.
 * The router also says when a finger is on the panel at all, so a filter-made cancel of a touchpad
 * finger neither releases the air mouse nor runs a deferred re-render while that finger still drags.
 *
 * The settings sheet's sliders (touchpad speed, air mouse sensitivity) apply their value from their
 * own listener while the finger drags; the re-render their saved value asks for waits for the lift
 * like any other. Every click handler logs its entry (diagnostics, spec section J item 2).
 */
class RemoteControllerOverlay(
    private val service: AccessibilityService,
    private val prefs: RemoteDockPrefs,
    private val actions: RemoteActions,
) {
    private val logTag = "RemoteControllerOverlay"
    private val displayManager = service.getSystemService(DisplayManager::class.java)
    private val phoneDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
    private val context = service.createDisplayContext(phoneDisplay)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var expanded = false

    /** A re-render was asked for during a touch ([PanelTouchRouter.touched]); it runs once the finger lifts. */
    private var renderPending = false

    /**
     * The settings sheet (speed and sensitivity sliders, head compensation, DeX cursor, corner,
     * scroll buttons) is shown in the panel.
     */
    private var settingsOpen = false
    private var settingsWindow: FrameLayout? = null

    // A vertical scroll must not activate the setting under the finger on ACTION_DOWN.
    private var buildingSettingsControls = false

    /**
     * The head compensation switch's status line in the settings sheet on screen, or null while the
     * sheet is closed; [refreshHeadStatus] updates it in place.
     */
    private var headStatusLine: TextView? = null

    /**
     * Pointer pixels per touchpad pixel: [RemoteDockPrefs.pointerSpeed], set straight from the
     * speed slider while it is dragged (no re-render needed).
     */
    private var touchpadSpeed = prefs.pointerSpeed

    /** The touchpad fills the phone screen (its corner switch); kept across collapse and reopen. */
    private var padMaximized = false

    /** A DeX display is selected: [show] ran and [hide] has not. */
    private var displayActive = false
    private var overlayPermissionNotified = false

    // The raw reader sees touches even when the notification shade is above our application
    // overlay. A new raw gesture MUST have a matching Android DOWN delivered to this window.
    private var rawWindowDownAt = -1L
    private var rawWindowDownPoint: Pair<Float, Float>? = null
    private var rawWindowAuthorized = false
    private var latestRawFrame: TouchFrame? = null

    // Application overlays are deliberately below the notification shade/IME. Never fall back
    // to the higher accessibility overlay. Permission is opt-in from the app settings.
    private val overlayPermissionWatch = object : Runnable {
        override fun run() {
            if (!displayActive) return
            if (Settings.canDrawOverlays(service)) {
                overlayPermissionNotified = false
                if (root == null) {
                    orientationTracker.start()
                    render(expanded && !appInFront)
                }
            } else {
                if (root != null || anchorMode || zoneMode || settingsOpen) {
                    reopenAfterApp = false
                    removePanel()
                }
                if (!overlayPermissionNotified) {
                    overlayPermissionNotified = true
                    Toast.makeText(service, R.string.remote_overlay_permission_needed, Toast.LENGTH_LONG).show()
                    android.util.Log.w(logTag, "Remote suspended: SYSTEM_ALERT_WINDOW not granted")
                }
            }
            mainHandler.postDelayed(this, 1500L)
        }
    }

    /** The DeX display of the current [show]; the session [Carried] state belongs to. */
    private var currentDisplayId: Int? = null

    /**
     * One of this app's own screens (main, settings, app picker) is in front on the phone display:
     * the panel steps aside to a small faded button so it does not cover them.
     */
    private var appInFront = false

    /** The panel was open when [appInFront] collapsed it; it reopens when the app screen leaves. */
    private var reopenAfterApp = false

    private val appScreensListener: () -> Unit = { updateAppInFront() }

    /** The app's settings screen: the touchpad's tap-drag switch lives there. */
    private val appPrefs = Prefs(service)

    /** The touchpad view on screen; events of a replaced one are ignored ([feedPad]). */
    private var padView: View? = null

    /**
     * The controls floating over the touchpad (the enlarge switch and the round buttons), children
     * of the touchpad's frame: a raw contact on one of them is not a touchpad one ([rawPlacement]),
     * as the window's own touch on them never reaches the touchpad view.
     */
    private var padOverlays: List<View> = emptyList()

    /**
     * Display 0's size in its natural orientation (rotation 0), for [naturalToDisplay]; read at each
     * render, oriented by [naturalLandscape] so a rotation on its way cannot swap it.
     */
    private var naturalWidth = 0
    private var naturalHeight = 0

    /** The display rotation the panel window is turned for (render, [turnInPlace]); raw contacts are placed only under it. */
    private var layoutRotation = 0

    private val padMachine = PadGestureMachine(
        out = object : PadGestureOutput {
            override val systemCursorActive: Boolean
                get() = actions.systemCursorActive

            override fun pressStarted(atMs: Long) = actions.padPress(atMs)

            override fun pressAbandoned(atMs: Long) = actions.padPressAbandoned(atMs)

            // Read per move: the speed slider changes it while the panel stays as it is.
            override fun move(dx: Float, dy: Float) = actions.movePointer(dx * touchpadSpeed, dy * touchpadSpeed)

            override fun tap() = actions.tap()

            override fun beginDrag(): Boolean = actions.beginDrag()

            override fun endDrag() = actions.endDrag()

            override fun scroll(notches: Int) = actions.scroll(notches)

            override fun swipe(up: Boolean) = actions.swipeActive(up)

            override fun secondaryClick() = actions.secondaryClick()

            override fun back() = actions.back()

            override fun haptic(kind: PadHaptic) {
                root?.performHapticFeedback(
                    when (kind) {
                        PadHaptic.DRAG_START -> HapticFeedbackConstants.DRAG_START
                        PadHaptic.DRAG_END -> HapticFeedbackConstants.GESTURE_END
                    },
                )
            }
        },
        config = PadGestureConfig(
            slopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
            scrollStepPx = dp(SCROLL_STEP_DP).toFloat(),
            swipePx = dp(SWIPE_DP).toFloat(),
        ),
        tapDragEnabled = { appPrefs.remoteTapDrag },
    )

    /** Which source feeds [padMachine], and whether a finger is on the panel (see [PanelTouchRouter]). */
    private val touchRouter = PanelTouchRouter(
        object : PanelTouchRouter.Output {
            override fun padDown(atMs: Long, id: Int, x: Float, y: Float) = padMachine.down(atMs, id, x, y)

            override fun padPlace(id: Int, x: Float, y: Float) = padMachine.place(id, x, y)

            override fun padMoved(atMs: Long) = padMachine.moved(atMs)

            override fun padUp(atMs: Long, id: Int) = padMachine.up(atMs, id)

            override fun padCancel(atMs: Long, id: Int) = padMachine.cancel(atMs, id)

            override fun padCancelAll(atMs: Long) = padMachine.cancelAll(atMs)

            override fun otherTouch() = padMachine.otherTouch()

            // The rotate chip neither appears, goes nor times out under a finger.
            override fun touchStarted(atMs: Long) = suggestion.onTouch(true, atMs)

            override fun holdAir() = actions.padTouch(true)

            override fun releaseAir() = actions.padTouch(false)

            override fun touchEnded() = panelReleased()
        },
        log = { android.util.Log.d(logTag, it) },
    )

    /** Runs the touchpad's timers (long press, a tap-drag's double-click guard). */
    private val padTick = Runnable {
        padMachine.tick(SystemClock.uptimeMillis())
        schedulePadTick()
    }

    /**
     * Whether the phone display's natural orientation is landscape (a tablet). Read once from the
     * display mode, whose size does not turn with the display, so the layout never depends on
     * window metrics that may lag a rotation.
     */
    private val naturalLandscape: Boolean = phoneDisplay.mode.let { it.physicalWidth > it.physicalHeight }

    /** Whether the window on screen is the enlarged touchpad, sized by the screen ([placeMaximized]). */
    private var renderedMaximized = false

    /**
     * The window context's configuration changed (a rotation, a display size change). Its metrics
     * reach this context on their own path, which may come after or before the display listener's
     * [turnInPlace]: the natural size is read again, and the enlarged touchpad is fitted to the
     * screen once the metrics match the rotation it is turned for.
     */
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (root == null) return
            readNaturalSize()
            if (renderedMaximized) refitMaximized()
        }

        @Deprecated("Superseded by ComponentCallbacks2.onTrimMemory; the panel holds nothing to free.")
        override fun onLowMemory() = Unit
    }

    /** When the panel offers its rotate chip; the sensor feeds it, never the layout. */
    private val suggestion = RotationSuggestion(prefs.panelHold)

    /** The rotate chip under the touchpad's top row on screen, or null (collapsed, removed). */
    private var rotateChip: TextView? = null

    /** The more button's menu over the touchpad on screen ([menuPopup]), or null (collapsed, removed, buttons hidden). */
    private var menuPopup: LinearLayout? = null

    /** The face of the touchpad's more button on screen ([moreButton]); accent-filled while its menu shows. */
    private var moreButtonFace: View? = null

    /**
     * The finger [panelTouch] is about to see landed on the menu or the more button; any other
     * landing on the panel closes the menu (a touch elsewhere).
     */
    private var menuTouch = false

    /**
     * The dedicated air mouse switch, home description and pad hint follow the preference
     * in place. Null while not on screen.
     */
    private var airButtonView: View? = null

    /** The chip's hold last logged as shown (null: hidden), so each show and hide is logged once. */
    private var chipLogged: Int? = null

    private val suggestionTick = Runnable {
        suggestion.onTime(SystemClock.uptimeMillis())
        suggestionChanged()
    }

    private val orientationTracker = PanelOrientationTracker(
        service,
        onSensedHold = { hold ->
            // Only the chip follows the sensor: no render, no air mouse axes.
            suggestion.onSensedHold(hold, SystemClock.uptimeMillis())
            suggestionChanged()
        },
        onDisplayRotation = { rotation -> turnInPlace(rotation) },
        onScreenChange = { on ->
            // Screen off: nobody can hold the cursor through the panel, so the air mouse stops.
            if (!on) {
                closeAnchorMenu()
                settingsOpen = false
                removeSettingsWindow()
                rawWindowAuthorized = false
                rawWindowDownPoint = null
                latestRawFrame = null
            }
            if (root != null) {
                actions.setPanelExpanded(expanded && on && !settingsOpen && !anchorMode)
                if(on) requestRender()
            }
            suggestion.onExpanded(expanded && on && root != null, SystemClock.uptimeMillis())
            suggestionChanged()
        },
    )

    /**
     * A saved setting changed: the panel follows it. The sliders' values are on screen already as
     * they are dragged, and the air mouse switch is followed in place ([airMouseChanged]); anything
     * else re-renders (in the same window, [render]).
     */
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            RemoteDockPrefs.KEY_TOUCHPAD_SPEED, RemoteDockPrefs.KEY_AIR_SENSITIVITY -> Unit
            RemoteDockPrefs.KEY_AIR_MOUSE -> root?.post { airMouseChanged() }
            // One render for a write of several keys (the floating button's spot and corner).
            else -> if (root != null) {
                mainHandler.removeCallbacks(renderForPrefs)
                mainHandler.post(renderForPrefs)
            }
        }
    }

    private val renderForPrefs = Runnable { requestRender() }

    private val appPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_DIM_AUTO && root != null) {
            mainHandler.removeCallbacks(renderForPrefs)
            mainHandler.post(renderForPrefs)
        }
    }

    /**
     * The always-visible air mouse button follows its saved state without a re-render.
     */
    private fun airMouseChanged() {
        val on = prefs.airMouse
        airButtonView?.let {
            setPadButtonActive(it, on)
            it.contentDescription = airDescription(on)
        }
        (padView as? TextView)?.let { it.text=padHint();it.contentDescription=padInstructions() }
        headStatusLine?.let { line ->
            val status = headStatusText()
            line.text = status
            line.visibility = if (status != null) View.VISIBLE else View.GONE
        }
        suggestion.onAirMouse(on, SystemClock.uptimeMillis())
        suggestionChanged()
        android.util.Log.d(logTag, "air mouse on=$on: panel updated in place")
    }

    init {
        prefs.raw.registerOnSharedPreferenceChangeListener(prefListener)
        appPrefs.raw.registerOnSharedPreferenceChangeListener(appPrefListener)
        context.registerComponentCallbacks(configCallbacks)
        AppScreens.attach(service.application, appScreensListener)
        // An app screen already in front when this panel is made (a service restart) counts too.
        appInFront = AppScreens.inFront
    }

    /**
     * This app's screen came to the front of the phone display or left it: collapse to the small
     * faded button (remembering an open panel), and restore it afterwards. Tapping the small
     * button still opens the panel over the app screen.
     */
    private fun updateAppInFront() {
        val front = AppScreens.inFront
        if (front == appInFront) return
        appInFront = front
        if (front) {
            reopenAfterApp = expanded
            expanded = false
        } else {
            if (reopenAfterApp) expanded = true
            reopenAfterApp = false
        }
        requestRender()
    }

    fun show(displayId: Int) {
        // A panel destroyed with its service moments ago (see [destroy]) on this same display comes
        // back as it was.
        val restored = carried?.takeIf {
            it.displayId == displayId && SystemClock.uptimeMillis() - it.atMs < CARRY_MS
        }
        carried = null
        var openRestored = false
        if (restored != null) {
            settingsOpen = restored.settingsOpen
            padMaximized = restored.padMaximized
            suggestion.restoreDismissed(restored.rotationDismissed)
            // Over this app's own screen the panel stays small, and reopens when the screen leaves.
            if (appInFront) reopenAfterApp = restored.expanded else openRestored = restored.expanded
        }
        currentDisplayId = displayId
        android.util.Log.d(
            logTag,
            "show rootPresent=" + (root != null) + " restored=" + (restored != null),
        )
        displayActive = true
        if (root == null && openRestored) expanded = true
        mainHandler.removeCallbacks(overlayPermissionWatch)
        overlayPermissionWatch.run()
    }

    /** Explicit user recovery from the main app, including a removed/failed overlay window.
     * Unlike automatic foreground handling, this opens immediately on the phone. */
    internal fun requestOpen(): Boolean {
        if (!displayActive || currentDisplayId == null || !Settings.canDrawOverlays(service) ||
            touchRouter.touched) return false
        updateAppInFront()
        reopenAfterApp = false
        settingsOpen = false
        removeSettingsWindow()
        closeAnchorMenu()
        actions.cancelZonePicker()
        clearZonePickerUi()
        expanded = true
        if (root == null) orientationTracker.start()
        render(true)
        return root != null && expanded
    }

    /** The DeX display went away: remove the panel. */
    fun hide() {
        displayActive = false
        mainHandler.removeCallbacks(overlayPermissionWatch)
        overlayPermissionNotified = false
        reopenAfterApp = false
        // A display that went away ends the session: nothing is carried from it.
        carried = null
        removePanel()
    }

    private fun removePanel() {
        settingsOpen = false
        removeSettingsWindow()
        actions.cancelZonePicker()
        clearZonePickerUi()
        closeAnchorMenu()
        resetPad()
        orientationTracker.stop()
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        headStatusLine = null
        rotateChip = null
        expanded = false
        renderPending = false
        actions.setPanelExpanded(false)
        val now = SystemClock.uptimeMillis()
        suggestion.onTouch(false, now)
        suggestion.onExpanded(false, now)
        suggestionChanged()
    }

    /**
     * The accessibility service is going away. Android also does this for a moment whenever a
     * UiAutomation connects (`uiautomator dump` and test tools suppress every accessibility
     * service; 2026-11-18 a `uiautomator dump` every minute collapsed the panel mid-use), so the
     * panel's state is carried for [CARRY_MS] to the next panel this process shows.
     */
    fun destroy() {
        val displayId = currentDisplayId
        val state = if (displayActive && displayId != null) {
            Carried(
                displayId,
                expanded || reopenAfterApp,
                settingsOpen,
                padMaximized,
                suggestion.dismissed,
                SystemClock.uptimeMillis(),
            )
        } else {
            null
        }
        hide()
        if (state != null) carried = state
        prefs.raw.unregisterOnSharedPreferenceChangeListener(prefListener)
        appPrefs.raw.unregisterOnSharedPreferenceChangeListener(appPrefListener)
        mainHandler.removeCallbacks(renderForPrefs)
        context.unregisterComponentCallbacks(configCallbacks)
        AppScreens.detach(appScreensListener)
    }

    /** Panel state carried from a destroyed panel to the next one ([destroy], [show]). */
    private class Carried(
        val displayId: Int,
        val expanded: Boolean,
        val settingsOpen: Boolean,
        val padMaximized: Boolean,
        /** The hold whose rotate chip was dismissed ([RotationSuggestion.dismissed]), so a restart does not offer it again. */
        val rotationDismissed: Int?,
        val atMs: Long,
    )

    /**
     * Re-renders for a change the panel does not observe itself (the cursor mode switched). Posted,
     * so a click handler on the panel may call it.
     */
    fun refresh() {
        mainHandler.post { requestRender() }
    }

    /**
     * The glasses IMU came alive or went quiet ([RemoteActions.headMotionLive]): updates the head
     * switch's status line in place while the settings sheet shows it. No re-render, which would
     * replace the window and drop a tap landing meanwhile; a closed sheet reads the state when it
     * opens. Posted, like [refresh].
     */
    fun refreshHeadStatus() {
        mainHandler.post {
            val line = headStatusLine ?: return@post
            val status = headStatusText()
            line.text = status
            line.visibility = if (status != null) View.VISIBLE else View.GONE
        }
    }

    /** Re-renders the current state now, or after the touch in progress ends. */
    private fun requestRender() {
        if (root == null) return
        if (touchRouter.touched || anchorHold!=null) {
            renderPending = true
            return
        }
        render(expanded)
    }

    /**
     * Builds the panel ([open]) or the floating button for the current state. The window on screen
     * is kept and only its content and layout are replaced ([RotatedFrame] children, then
     * `updateViewLayout`): removing and adding the window made the whole panel blink at every
     * re-render (user 2026-11-19). A new window is added only when there is none, or when updating
     * the old one fails. The raw-touch mapping waits for the new layout ([rawPlacement] checks
     * `isLayoutRequested`), as after a turn.
     */
    private fun render(open: Boolean) {
        if (!Settings.canDrawOverlays(service)) return
        endAnchorHold()
        anchorReadout=null
        if (!open) { settingsOpen = false; closeAnchorMenu() }
        if (!open && zoneMode) {
            actions.cancelZonePicker()
            clearZonePickerUi()
        }
        resetPad()
        val reused = root as? RotatedFrame
        headStatusLine = null
        rotateChip = null
        expanded = open
        renderPending = false
        val now = SystemClock.uptimeMillis()
        suggestion.onTouch(false, now)
        touchpadSpeed = prefs.pointerSpeed
        val hold = prefs.panelHold
        // In step already (applyPanelHold tells the model first); this only guards other writers.
        if (suggestion.panelHold != hold) suggestion.onPanelHold(hold, now)
        layoutRotation = orientationTracker.displayRotation
        readNaturalSize()
        val turns = contentTurns()
        val landscape = PanelOrientationMath.isLandscapeHold(hold, naturalLandscape)
        renderedMaximized = open && padMaximized
        val frame = reused ?: RotatedFrame(context).also { f -> f.onTouchDispatched = { event -> panelTouch(f, event) } }
        frame.apply {
            removeAllViews()
            quarterTurns = turns
            if (open) {
                val size = if (padMaximized) FrameLayout.LayoutParams.MATCH_PARENT else FrameLayout.LayoutParams.WRAP_CONTENT
                addView(
                    if (landscape) landscapePanel() else portraitPanel(),
                    FrameLayout.LayoutParams(size, size),
                )
            } else {
                val size = miniSizePx()
                addView(collapsedButton(), FrameLayout.LayoutParams(size, size))
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            when {
                renderedMaximized -> placeMaximized(this, layoutRotation)
                !open && placeMini(this, layoutRotation) -> Unit
                else -> placeAtCorner(this, turns, frame)
            }
        }
        var how = "in place"
        if (reused != null) {
            try {
                wm.updateViewLayout(frame, lp)
            } catch (e: Exception) {
                android.util.Log.w(logTag, "updateViewLayout failed on render; replacing the window", e)
                runCatching { wm.removeView(frame) }
                root = null
            }
        }
        if (root == null) {
            how = "new window"
            try {
                wm.addView(frame, lp)
                root = frame
            } catch (e: Exception) {
                root = null
                android.util.Log.e(logTag, "addView failed open=" + open + " display=" + context.display?.displayId, e)
            }
        }
        if (root != null) {
            android.util.Log.d(
                logTag,
                "render ($how) open=" + open + " display=" + context.display?.displayId + " corner=" + prefs.corner +
                    " hold=" + hold + " displayRotation=" + orientationTracker.displayRotation + " turns=" + turns +
                    " landscape=" + landscape + " padMaximized=" + renderedMaximized + " requestedSize=" + lp.width + "x" + lp.height,
            )
        }
        // The air mouse turns its axes exactly when the panel visibly turns, never mid-touch.
        actions.onDeviceOrientation(hold)
        if (settingsOpen && root != null) renderSettingsWindow() else removeSettingsWindow()
        val usable = open && root != null && orientationTracker.screenOn && !settingsOpen && !anchorMode
        actions.setPanelExpanded(usable)
        suggestion.onAirMouse(prefs.airMouse, now)
        suggestion.onExpanded(usable, now)
        suggestionChanged()
    }

    /** Clockwise quarter turns of the panel content: the panel hold against the display rotation. */
    private fun contentTurns(): Int =
        PanelOrientationMath.contentQuarterTurns(prefs.panelHold, orientationTracker.displayRotation)

    /**
     * Puts the window at the screen corner where the upright corner ([RemoteDockPrefs.corner]) lands
     * for [turns], with upright margins: an odd turn puts them on the other screen axis.
     */
    private fun placeAtCorner(lp: WindowManager.LayoutParams, turns: Int, frame: View) {
        val oddTurn = (turns and 1) == 1
        lp.gravity = cornerGravity(PanelOrientationMath.screenCorner(if (expanded) prefs.expandedCorner else prefs.corner, turns))
        // Keep clear of the system back-gesture strips on both sides (user 2026-11-19: the panel
        // must not fill the width, so edge gestures still work).
        val (gapLeft, gapRight) = sideGestureGaps()
        lp.x = maxOf(gapLeft, gapRight)
        // The bottom may touch the screen edge (user 2026-11-19); a top corner keeps its margin.
        // The floating button stays above the bottom gesture strip, or dragging it up is taken by
        // the launcher's swipe-up (home) gesture (measured 2026-11-19: "[Gesture Monitor] swipe-up
        // is stealing input gesture").
        lp.y = if (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM) {
            if (expanded) 0 else bottomGestureGap()
        } else {
            dp(if (oddTurn) 10 else 18)
        }
        val screenWidth = wm.currentWindowMetrics.bounds.width()
        val allowed = screenWidth - gapLeft - gapRight
        frame.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        lp.width = if (frame.measuredWidth > allowed) allowed else WindowManager.LayoutParams.WRAP_CONTENT
        if (lp.width == allowed) lp.x = if (lp.gravity and Gravity.START == Gravity.START || lp.gravity and Gravity.LEFT == Gravity.LEFT) gapLeft else gapRight
    }

    /**
     * Puts the floating button where the user dragged it ([RemoteDockPrefs.miniPosition], a spot on
     * the glass) for display [rotation], on the screen and out of the side gaps. False when it was
     * never dragged (or the screen size is not known yet): the caller places it at the corner.
     */
    private fun placeMini(lp: WindowManager.LayoutParams, rotation: Int): Boolean {
        val (fx, fy) = prefs.miniPosition ?: return false
        if (naturalWidth == 0 || naturalHeight == 0) return false
        val oddTurn = (rotation and 1) == 1
        val (cx, cy) = naturalToDisplay(fx, fy, rotation, naturalWidth, naturalHeight)
        val (gapLeft, gapRight) = sideGestureGaps()
        val (x, y) = MiniButtonMath.clampedTopLeft(
            cx,
            cy,
            miniSizePx(),
            if (oddTurn) naturalHeight else naturalWidth,
            if (oddTurn) naturalWidth else naturalHeight,
            gapLeft,
            gapRight,
            bottomGestureGap(),
        )
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.x = x
        lp.y = y
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        return true
    }

    /** The floating button's size: smaller while this app's own screen is in front. */
    private fun miniSizePx(): Int = dp(if (appInFront) MINI_BUTTON_DP else 48)

    /**
     * Left and right widths the panel leaves free for the system edge gestures: half the
     * system-gesture inset (the back-gesture strip with gesture navigation, about 38 dp on the
     * SM-S937N), within [EDGE_GAP_MIN_DP]..[EDGE_GAP_MAX_DP]. The whole inset left too little of the
     * screen (user 2026-11-19); a back swipe starts at the very edge, so half of the strip is enough.
     */
    /** Height of the bottom system-gesture strip (swipe-up home) plus a small gap. */
    private fun bottomGestureGap(): Int {
        val g = runCatching {
            wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
        }.getOrNull()
        return (g?.bottom ?: 0) + dp(4)
    }

    private fun sideGestureGaps(): Pair<Int, Int> {
        val g = runCatching {
            wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
        }.getOrNull()
        fun gap(inset: Int) = (inset / 2).coerceIn(dp(EDGE_GAP_MIN_DP), dp(EDGE_GAP_MAX_DP))
        return gap(g?.left ?: 0) to gap(g?.right ?: 0)
    }

    /**
     * Sizes the enlarged touchpad's window to the whole phone screen at display [rotation], inside
     * the status / navigation bars and the camera cutout, so no control sits under them where it
     * cannot be pressed. The screen size is the natural one turned by [rotation]. The insets come from
     * the window context's metrics, but only when those already have that size: they follow a rotation
     * on their own path, and stale ones are wrong for the new rotation. Until they match the window
     * fills the screen with a small margin, and [configCallbacks] fits it again when they land.
     *
     * @return whether the insets were known
     */
    private fun placeMaximized(lp: WindowManager.LayoutParams, rotation: Int): Boolean {
        val oddTurn = (rotation and 1) == 1
        val screenWidth = if (oddTurn) naturalHeight else naturalWidth
        val screenHeight = if (oddTurn) naturalWidth else naturalHeight
        val metrics = wm.currentWindowMetrics
        val known = metrics.bounds.width() == screenWidth && metrics.bounds.height() == screenHeight
        val insets = if (known) {
            metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        } else {
            Insets.NONE
        }
        val margin = dp(4)
        // Leave the back-gesture strips free on both sides, like placeAtCorner.
        val (gapLeft, gapRight) = sideGestureGaps()
        val left = maxOf(insets.left + margin, gapLeft)
        val right = maxOf(insets.right + margin, gapRight)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = left
        lp.y = insets.top + margin
        lp.width = screenWidth - left - right
        // No margin at the bottom: the pad reaches the navigation bar's inset (user 2026-11-19).
        lp.height = screenHeight - insets.top - insets.bottom - margin
        return known
    }

    /**
     * The window context's metrics changed while the enlarged touchpad shows: fits it to them, in
     * place, once they match the rotation the panel is turned for ([placeMaximized]).
     */
    private fun refitMaximized() {
        val frame = root as? RotatedFrame ?: return
        val lp = frame.layoutParams as? WindowManager.LayoutParams ?: return
        val fitted = WindowManager.LayoutParams()
        if (!placeMaximized(fitted, layoutRotation)) return
        if (fitted.x == lp.x && fitted.y == lp.y && fitted.width == lp.width && fitted.height == lp.height) return
        lp.x = fitted.x
        lp.y = fitted.y
        lp.width = fitted.width
        lp.height = fitted.height
        try {
            wm.updateViewLayout(frame, lp)
            // Raw contacts wait for this layout (RotatedFrame.isLayoutRequested), like a turn's.
            frame.requestLayout()
            android.util.Log.d(logTag, "enlarged touchpad fitted to the screen ${lp.width}x${lp.height} at (${lp.x}, ${lp.y})")
        } catch (e: Exception) {
            android.util.Log.w(logTag, "updateViewLayout failed fitting the enlarged touchpad; re-rendering", e)
            requestRender()
        }
    }

    /**
     * The phone display rotated (auto-rotate, an app that asks for an orientation, or while the
     * screen was off). The panel keeps its hold, so its layout stays the same; only the content turns
     * and the window's screen corner change. That is done in place, at once and even under a finger:
     * the panel stays where it physically was and the touchpad's axes with it, whereas a re-created
     * window would cut the touch (and WM already moves the old window by its display-relative
     * gravity). The enlarged touchpad turns in place as well and takes the screen's size for the new
     * rotation ([placeMaximized]); its insets follow when the window context's metrics catch up.
     */
    private fun turnInPlace(rotation: Int) {
        if(anchorHold!=null){endAnchorHold();requestRender()}
        val frame = root as? RotatedFrame ?: return
        val turns = contentTurns()
        if (frame.quarterTurns == turns) {
            layoutRotation = rotation
            return
        }
        val lp = frame.layoutParams as? WindowManager.LayoutParams
        if (lp == null) {
            android.util.Log.d(logTag, "display rotation=$rotation: no window layout; re-rendering")
            requestRender()
            return
        }
        frame.quarterTurns = turns
        when {
            renderedMaximized -> placeMaximized(lp, rotation)
            // The floating button keeps its spot on the glass.
            !expanded && placeMini(lp, rotation) -> Unit
            else -> placeAtCorner(lp, turns, frame)
        }
        // Raw contacts are placed again once this layout has run (RotatedFrame.isLayoutRequested).
        layoutRotation = rotation
        try {
            wm.updateViewLayout(frame, lp)
            android.util.Log.d(
                logTag,
                "display rotation=$rotation: panel turned in place turns=$turns hold=" + prefs.panelHold +
                    (if (renderedMaximized) " enlarged ${lp.width}x${lp.height}" else ""),
            )
        } catch (e: Exception) {
            android.util.Log.w(logTag, "updateViewLayout failed on display rotation=$rotation; re-rendering", e)
            requestRender()
        }
    }

    /**
     * Every touch event on the panel [frame], after the view under the finger handled it (the
     * touchpad's listener included), handed to [touchRouter]: the first finger down marks the touch
     * and holds the air mouse (rewinding the press jolt); every further finger renews that hold
     * from its own landing, so a two-finger tap's right click (up to the tap time after the second
     * finger) and the jolts of that finger stay inside it. A touchpad finger fed by raw frames gets
     * its hold from its raw contact instead. The window's last finger up or a cancel releases both
     * unless a raw touchpad contact is still down, which then does. The click of a button is posted
     * by then and runs before a re-render that waited for the lift. A finger that lands anywhere but
     * on the more button's menu or the more button closes the menu ([menuTouch]); that touch still does what
     * it does there.
     */
    private fun panelTouch(frame: View, event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Diagnostics (spec J item 2): touches reach the panel at all.
                android.util.Log.d(logTag, "touch down at (" + event.x.toInt() + ", " + event.y.toInt() + ")")
                closeMenuUnlessTouched()
                touchRouter.panelDown(event.eventTime, first = true)
                if (frame === root && touchRouter.rawActive) {
                    rawWindowDownAt = event.eventTime
                    rawWindowDownPoint = event.rawX to event.rawY
                    rawWindowAuthorized = false
                    latestRawFrame?.let { deliverAuthorizedRaw(it) }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                closeMenuUnlessTouched()
                touchRouter.panelDown(event.eventTime, first = false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                // A frame a re-render already replaced: its touch state went with it, only the air hold ends.
                if (frame === root) touchRouter.panelEnd() else actions.padTouch(false)
        }
    }

    /** A landing [panelTouch] handles now: closes the menu unless it was on the menu or the more button. */
    private fun closeMenuUnlessTouched() {
        if (!menuTouch) setMenuOpen(false)
        menuTouch = false
    }

    /**
     * The floating button; smaller and faded while this app's own screen is in front ([appInFront]).
     * A tap opens the panel; a drag moves the button anywhere on the screen (out of the side gaps),
     * moving its window in place as the finger goes. At the lift the spot is saved, with the screen
     * corner nearest to it as the corner the panel opens at ([RemoteDockPrefs.setMiniPosition],
     * [MiniButtonMath.uprightCorner]), so dragging also chooses where the panel appears. A touch the
     * input filter cancels while it is still a tap opens the panel, like a dock slot's.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun collapsedButton(): View = textButton("◉").apply {
        contentDescription = "DeX Remote 열기 (끌어서 옮기기)"
        if (appInFront) {
            textSize = 15f
            alpha = MINI_ALPHA
        }
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downAt = 0L
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        fun open() {
            android.util.Log.d(logTag, "click ◉ (open)")
            // Through the deferral: another finger still on the panel keeps its window until it lifts.
            mainHandler.post {
                expanded = true
                requestRender()
            }
        }
        fun moveTo(frame: View, lp: WindowManager.LayoutParams, rawX: Float, rawY: Float) {
            val size = miniSizePx()
            val bounds = wm.currentWindowMetrics.bounds
            val (gapLeft, gapRight) = sideGestureGaps()
            val (x, y) = MiniButtonMath.clampedTopLeft(
                startX + (rawX - downRawX) + size / 2f,
                startY + (rawY - downRawY) + size / 2f,
                size,
                bounds.width(),
                bounds.height(),
                gapLeft,
                gapRight,
                bottomGestureGap(),
            )
            if (x == lp.x && y == lp.y && lp.gravity == (Gravity.TOP or Gravity.LEFT)) return
            lp.gravity = Gravity.TOP or Gravity.LEFT
            lp.x = x
            lp.y = y
            runCatching { wm.updateViewLayout(frame, lp) }
        }
        fun save(lp: WindowManager.LayoutParams) {
            val size = miniSizePx()
            val (fx, fy) = MiniButtonMath.displayToNatural(
                lp.x + size / 2f,
                lp.y + size / 2f,
                layoutRotation,
                naturalWidth,
                naturalHeight,
            )
            val corner = MiniButtonMath.uprightCorner(fx, fy, prefs.panelHold)
            android.util.Log.d(logTag, "◉ dragged to (${lp.x}, ${lp.y}) natural=($fx, $fy) panel corner=$corner")
            prefs.setMiniPosition(fx, fy, corner)
        }
        setOnTouchListener { _, event ->
            val frame = root
            val lp = frame?.layoutParams as? WindowManager.LayoutParams
            if (frame == null || lp == null || naturalWidth == 0) {
                if (event.actionMasked == MotionEvent.ACTION_UP) open()
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = event.eventTime
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(event.rawX - downRawX) + abs(event.rawY - downRawY) > slop) {
                        dragging = true
                        // From here on the window is placed by its top-left on the screen.
                        val at = IntArray(2)
                        frame.getLocationOnScreen(at)
                        startX = at[0]
                        startY = at[1]
                    }
                    if (dragging) moveTo(frame, lp, event.rawX, event.rawY)
                }
                MotionEvent.ACTION_UP -> if (dragging) save(lp) else open()
                MotionEvent.ACTION_CANCEL -> when {
                    dragging -> save(lp)
                    event.flags and MotionEvent.FLAG_CANCELED != 0 && event.eventTime - downAt < RemoteControlMath.TAP_MAX_MS -> open()
                }
            }
            true
        }
        // TalkBack or a keyboard: no touch, the click opens.
        setOnClickListener { open() }
    }

    /**
     * Portrait: a bounded touchpad and its side rail.
     * [PORTRAIT_WIDTH_DP] wide; with the touchpad enlarged it takes the remaining screen height.
     */
    private fun portraitPanel(): View {
        val panel = panelContainer(LinearLayout.VERTICAL)
        val (gapLeft, gapRight) = sideGestureGaps()
        val bounds = wm.currentWindowMetrics.bounds
        val room = minOf(bounds.width(), bounds.height()) - gapLeft - gapRight - panel.paddingLeft - panel.paddingRight
        val width = if (padMaximized) LinearLayout.LayoutParams.MATCH_PARENT
            else minOf(dp(PORTRAIT_WIDTH_DP), room.coerceAtLeast(1))
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val usableHeight = maxOf(bounds.width() - insets.left - insets.right,
            bounds.height() - insets.top - insets.bottom)
        val heights = RemotePanelLayout.portrait(
            (usableHeight / context.resources.displayMetrics.density).toInt(), false,
        )
        val padHeight = if (padMaximized) 0 else dp(
            if(anchorMode) RemotePanelLayout.editorHeightDp((usableHeight/context.resources.displayMetrics.density).toInt())
            else heights.pad)
        val usableDp = (room / context.resources.displayMetrics.density).toInt()
        val railDp = RemotePanelLayout.railWidthDp(minOf(PORTRAIT_WIDTH_DP, usableDp))
        panel.addView(padWithSideActions(railDp), LinearLayout.LayoutParams(width, padHeight, if (padMaximized) 1f else 0f))
        return panel
    }

    private fun landscapePanel(): View {
        val panel = panelContainer(LinearLayout.HORIZONTAL)
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val usableHeight = minOf(metrics.bounds.width() - insets.left - insets.right,
            metrics.bounds.height() - insets.top - insets.bottom)
        val availableDp=(usableHeight/context.resources.displayMetrics.density).toInt()
        val height = if (padMaximized) LinearLayout.LayoutParams.MATCH_PARENT else dp(
            if(anchorMode) RemotePanelLayout.editorHeightDp(availableDp)
            else RemotePanelLayout.landscapeHeightDp(availableDp),
        )
        val widths = landscapeWidthsDp()
        val width = if (padMaximized) 0 else dp(widths.pad + widths.rail + RemotePanelLayout.RAIL_GAP_DP)
        panel.addView(padWithSideActions(widths.rail), LinearLayout.LayoutParams(width, height, if (padMaximized) 1f else 0f))
        return panel
    }

    /** One primary action rail, mirrored in the user's chosen hold orientation. */
    private fun padWithSideActions(railDp: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        // Physical left/right, not locale-dependent START/END.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        val railWidth = dp(railDp)
        val gap = dp(RemotePanelLayout.RAIL_GAP_DP)
        val rail = when {
            anchorMode -> actionRail(anchorRailClose(),anchorRailPage(WindowEditorPage.PLACE),
                anchorRailPage(WindowEditorPage.SIZE),anchorRailPage(WindowEditorPage.PRESETS))
            zoneMode -> actionRail(zoneCancelButton(), zoneHelpButton())
            else -> actionRail(airButton(), backButton(), homeButton(), windowButton())
        }
        if (prefs.oneHandLeft) addView(rail, LinearLayout.LayoutParams(railWidth, LinearLayout.LayoutParams.MATCH_PARENT).apply {
            rightMargin = gap
        })
        addView(when { anchorMode -> anchorPad(); zoneMode -> zonePad(); else -> touchpadWithCorner() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        if (!prefs.oneHandLeft) addView(rail, LinearLayout.LayoutParams(railWidth, LinearLayout.LayoutParams.MATCH_PARENT).apply {
            leftMargin = gap
        })
    }

    private fun actionRail(vararg buttons: View): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        // Four frequent one-tap controls; layout and display settings remain secondary.
        val stack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            buttons.forEachIndexed { i, button ->
                addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    if (i > 0) topMargin = dp(4)
                })
            }
        }
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val shortSide = minOf(metrics.bounds.width() - insets.left - insets.right,
            metrics.bounds.height() - insets.top - insets.bottom) - dp(16)
        addView(stack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            minOf(dp(buttons.size*48 + (buttons.size-1)*4), shortSide.coerceAtLeast(dp(48)))))
    }

    /** Size against the upright long side and reserve the edge-gesture margins. */
    private fun landscapeWidthsDp(): RemotePanelLayout.Widths {
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val usablePx = if (metrics.bounds.height() > metrics.bounds.width()) {
            metrics.bounds.height() - insets.top - insets.bottom
        } else {
            metrics.bounds.width() - insets.left - insets.right
        }
        val usableDp = (usablePx / context.resources.displayMetrics.density).toInt()
        return RemotePanelLayout.landscape(usableDp, false)
    }

    private fun panelContainer(orientation: Int) = LinearLayout(context).apply {
        this.orientation = orientation
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = rounded(Color.argb(236, 24, 27, 31), 18f)
    }

    /**
     * The touchpad with controls floating over it, so they take none of its layout space:
     * - along the top edge: the more button ([moreButton]) at the left; the rotate chip
     *   ([rotateChip], hidden until offered), the collapse button and the enlarge switch at the
     *   right. The round buttons are translucent so the pad reads as one surface.
     * - under the more button: its menu ([menuPopup]; air mouse, keyboard, settings, the dock's
     *   quick-app slots), hidden until the more button shows it, in place.
     * Each takes its own touches, so a press on it never reaches the touchpad (the window's events),
     * and [padOverlays] keeps it out of the raw contacts' touchpad area while it is visible
     * ([rawPlacement]). All are direct children of this frame, whose touchpad sits at its origin, so
     * their frames are in touchpad pixels.
     */
    private fun touchpadWithCorner(): View = FrameLayout(context).apply {
        addView(touchpad(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val overlays = ArrayList<View>()
        val margin = PAD_BUTTON_MARGIN_DP
        val top = Gravity.TOP or Gravity.END
        // Vector icons, independent of the handset font's arrow glyph coverage.
        val enlarge = ImageButton(context).apply {
            setImageResource(if (padMaximized) R.drawable.ic_remote_contract else R.drawable.ic_remote_expand)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(dp(7), dp(7), dp(7), dp(7))
            contentDescription = if (padMaximized) "터치패드 원래 크기로" else "터치패드 화면 가득"
            tooltipText = contentDescription
            setPadButtonActive(this, padMaximized)
            // Use the existing cancel-aware classifier, not a size mutation on ACTION_DOWN.
            tapOrHold(this, "touchpad size", {
                padMaximized = !padMaximized
                android.util.Log.i(logTag, "touchpad size requested maximized=$padMaximized")
                requestRender()
            }) { false }
        }
        addView(enlarge, FrameLayout.LayoutParams(dp(PAD_BUTTON_DP), dp(PAD_BUTTON_DP), top).apply {
            topMargin = dp(margin)
            marginEnd = dp(PAD_BUTTON_DP + 2 * margin)
        })
        overlays += enlarge
        val collapse = collapseButton()
        addView(collapse, FrameLayout.LayoutParams(dp(PAD_BUTTON_DP), dp(PAD_BUTTON_DP), top).apply {
            topMargin = dp(margin)
            marginEnd = dp(margin)
        })
        overlays += collapse
        val more = moreButton()
        addView(more, FrameLayout.LayoutParams(dp(PAD_BUTTON_DP), dp(PAD_BUTTON_DP), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(margin)
            marginStart = dp(margin)
        })
        overlays += more
        val dexSettings = settingsButton(context.getString(R.string.remote_settings_label)).apply {
            textSize = 12f
        }
        val compactSettings = settingsButton("⚙")
        addView(dexSettings, FrameLayout.LayoutParams(dp(PAD_BUTTON_DP), dp(PAD_BUTTON_DP), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(margin)
            marginStart = dp(PAD_BUTTON_DP + 2 * margin)
        })
        overlays += dexSettings
        val toolbarWidth = dp(4 * PAD_BUTTON_DP + 5 * margin)
        addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val hasRoom = right - left >= toolbarWidth
            dexSettings.visibility = if (hasRoom) View.VISIBLE else View.INVISIBLE
            compactSettings.visibility = if (hasRoom) View.GONE else View.VISIBLE
        }
        val menu = menuPopup(compactSettings)
        addView(menu, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(PAD_ROW_DP)
            marginStart = dp(margin)
        })
        overlays += menu
        menuPopup = menu
        val rotate = rotateNowButton()
        addView(rotate, FrameLayout.LayoutParams(dp(PAD_BUTTON_DP), dp(PAD_BUTTON_DP), Gravity.BOTTOM or Gravity.START).apply {
            bottomMargin = dp(margin)
            marginStart = dp(margin)
        })
        overlays += rotate
        // The transient rotation chip
        // uses its own bottom-centre slot rather than overlapping the air mouse.
        val chip = rotateChipView()
        addView(chip, FrameLayout.LayoutParams(dp(ROTATE_CHIP_WIDTH_DP), dp(PAD_BUTTON_DP), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(margin)
        })
        overlays += chip
        rotateChip = chip
        padOverlays = overlays
    }

    /** Less-frequent controls only: keyboard, settings and quick apps. */
    private fun moreButton(): View = FrameLayout(context).apply {
        val face = padButton("⋯", "메뉴 열기/닫기 (키보드, 설정, 빠른 앱)")
        addView(face, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        moreButtonFace = face
        actOnPress(face, "⋯ (menu)", onDown = { menuTouch = true }) { setMenuOpen(menuPopup?.visibility != View.VISIBLE) }
    }

    /** Always-visible air mouse switch in the thumb rail. Tap toggles; long press recenters. */
    private fun airButton(): View {
        val on = prefs.airMouse
        return railButton(R.drawable.ic_remote_air, context.getString(R.string.remote_action_air), airDescription(on),
            { actions.setAirMouse(!prefs.airMouse) }, recoverFilterTap = true) {
            actions.recenter()
            true
        }.also { b ->
            airButtonView = b
            setPadButtonActive(b,on)
        }
    }

    private fun airDescription(on: Boolean) = context.getString(
        if (on) R.string.remote_air_on_description else R.string.remote_air_off_description,
    )

    /** Brings up the soft keyboard for the input field focused on DeX (one shot; Back hides it). */
    private fun keyboardButton(): View =
        padButton("⌨", "DeX 입력창에 키보드 띄우기 (먼저 입력창을 클릭)").also { b ->
            actOnPress(b, "⌨ (keyboard)") {
                setMenuOpen(false)
                actions.showKeyboard()
            }
        }

    /** One-tap override without leaving the Remote. This choice is persisted. */
    private fun handednessButton(): View = padButton(
        if (prefs.oneHandLeft) "L" else "R",
        if (prefs.oneHandLeft) "왼손 모드 · 탭하여 오른손 모드" else "오른손 모드 · 탭하여 왼손 모드",
        active = true,
    ).also { button ->
        actOnPress(button, "one hand override") { prefs.oneHandLeft = !prefs.oneHandLeft }
    }

    /** Opens or closes the settings sheet; filled with the accent while it is open. */
    private fun settingsButton(label: String): TextView =
        padButton(
            label,
            context.getString(if (settingsOpen) R.string.remote_settings_close else R.string.remote_settings_open),
            active = settingsOpen,
        ).also { b ->
            // The re-render waits for the lift (requestRender), and closes the menu.
            actOnPress(b, "DeX settings open=" + !settingsOpen) {
                settingsOpen = !settingsOpen
                requestRender()
            }
        }

    private fun removeSettingsWindow() {
        val window = settingsWindow ?: return
        settingsWindow = null
        runCatching { wm.removeView(window) }
    }

    private fun renderSettingsWindow() {
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val width = (metrics.bounds.width() - insets.left - insets.right - dp(28)).coerceAtLeast(1)
        val height = (metrics.bounds.height() - insets.top - insets.bottom - dp(28)).coerceAtLeast(1)
        val window = settingsWindow ?: FrameLayout(context).apply {
            setBackgroundColor(Color.argb(80, 0, 0, 0))
            setOnClickListener {
                settingsOpen = false
                requestRender()
            }
        }
        val previousScroll = (window.getChildAt(0) as? android.widget.ScrollView)?.scrollY ?: 0
        val sheet = settingsSheet().apply {
            background = rounded(Color.rgb(26, 30, 36), 18f)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
        }
        window.setPadding(insets.left, insets.top, insets.right, insets.bottom)
        window.removeAllViews()
        val sheetWidth = minOf(dp(360), width)
        sheet.measure(
            MeasureSpec.makeMeasureSpec(sheetWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST),
        )
        window.addView(sheet, FrameLayout.LayoutParams(sheetWidth, sheet.measuredHeight, Gravity.CENTER))
        sheet.post { sheet.scrollTo(0, previousScroll) }
        if (settingsWindow == null) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply { setTitle("Eye Tools Remote Settings") }
            runCatching { wm.addView(window, params) }
                .onSuccess { settingsWindow = window }
                .onFailure {
                    settingsOpen = false
                    android.util.Log.w(logTag, "Could not open floating remote settings", it)
                }
        }
    }

    /** Collapses the panel to the floating button. */
    private fun collapseButton(): View =
        padButton("✕", "DeX Remote 닫기 (플로팅 버튼으로 접기)").also { b ->
            b.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(CLOSE_RED)
            }
            // Through the deferral: this finger, or a second one holding a drag, keeps the window until it lifts.
            releaseAction(b, "✕ (collapse)", tap = {
                // A manual collapse overrides a previously remembered auto-reopen.
                reopenAfterApp = false
                expanded = false
                requestRender()
            })
        }

    /** A small round button floating over the touchpad: translucent, accent-filled when [active]. */
    private fun padButton(label: String, description: String, active: Boolean = false): TextView = TextView(context).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        contentDescription = description
        isClickable = true
        setPadButtonActive(this, active)
    }

    private fun setPadButtonActive(button: View, active: Boolean) {
        button.isSelected = active
        button.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) PAD_BUTTON_ACTIVE_COLOR else PAD_BUTTON_COLOR)
            setStroke(dp(1), PAD_BUTTON_STROKE_COLOR)
        }
    }

    /**
     * The more button's menu under the touchpad's top row, hidden until it shows it ([setMenuOpen]):
     * a row of keyboard and settings, and under it the dock's four quick-app slots, which
     * behave as the dock always did ([dockButton]). Every landing on it marks the touch as the menu's
     * ([menuTouch]); its gaps take the touch too, so nothing on it reaches the touchpad.
     */
    private fun menuPopup(settings: View): LinearLayout = object : LinearLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) menuTouch = true
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = outlined(OFF_STROKE_COLOR, 14f, fill = Color.argb(235, 30, 33, 38))
        isClickable = true
        visibility = View.GONE
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(keyboardButton(), settings, handednessButton()).forEachIndexed { i, button ->
                addView(button, LinearLayout.LayoutParams(dp(MENU_ITEM_DP), dp(MENU_ITEM_DP)).apply {
                    if (i > 0) marginStart = dp(4)
                })
            }
        }
        addView(controls, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        (0 until RemoteDockPrefs.SLOT_COUNT).chunked(2).forEach { slots ->
            val dock = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                slots.forEachIndexed { index, slot ->
                    addView(dockButton(slot), LinearLayout.LayoutParams(0, dp(MENU_ITEM_DP), 1f).apply {
                        if (index > 0) marginStart = dp(4)
                    })
                }
            }
            addView(dock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }
    }

    /** Shows or hides the more button's menu in place (no re-render, which would cut a touch). */
    private fun setMenuOpen(open: Boolean) {
        val popup = menuPopup ?: return
        if ((popup.visibility == View.VISIBLE) == open) return
        android.util.Log.d(logTag, "menu " + if (open) "open" else "closed")
        popup.visibility = if (open) View.VISIBLE else View.GONE
        moreButtonFace?.let { setPadButtonActive(it, open) }
    }

    /**
     * The rotate chip: accent fill, ↻ or ↺ for the way the panel will turn. It floats over the
     * touchpad in its top row, left of the collapse button ([touchpadWithCorner]), where it covers no
     * other control and leaves the menu under ⋯ its room. It appears only while no finger is on the panel, and a press on it
     * counts only once it is armed, so a pad tap that meets it fresh does nothing. It acts on its own
     * finger's ACTION_DOWN, like the one-shot buttons (a touch the input filter cancels never
     * clicks), and only when that press landed [RotationSuggestion.ARM_MS] after the chip appeared;
     * the event time of that ACTION_DOWN is used, not the gesture's downTime, which a second finger's
     * split event may take from the first finger. An earlier press is logged and does nothing.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun rotateChipView(): TextView = TextView(context).apply {
        textSize = 15f
        gravity = Gravity.CENTER
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = rounded(ACTIVE_COLOR, 14f)
        contentDescription = "패널을 지금 쥔 방향으로 돌리기"
        visibility = View.GONE
        isClickable = true
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) rotateChipPressed(event.eventTime)
            true
        }
        // TalkBack or a keyboard: no touch, the click is the press.
        setOnClickListener { rotateChipPressed(SystemClock.uptimeMillis()) }
    }

    /** A press on the rotate chip landed at [downAtMs]: turn the panel to the offered hold, or log why not. */
    private fun rotateChipPressed(downAtMs: Long) {
        val offered = suggestion.shown
        val target = suggestion.accept(downAtMs)
        if (target == null) {
            val reason = if (offered == null) "hidden" else "unarmed (" + (downAtMs - suggestion.shownAtMs) + " ms after it appeared)"
            android.util.Log.d(logTag, "rotate chip press rejected reason=$reason")
            return
        }
        // Posted like a one-shot button's action: the panel's own handling of the press runs first.
        mainHandler.post { applyPanelHold(target, "accept") }
    }

    /**
     * The ⚙ sheet's "↻ 지금 방향": turns the panel to the hold the sensor reads now, any of the four
     * (reverse portrait too: the tap is explicit), or a quarter clockwise when there is no fresh
     * reading (flat phone) or the panel already matches it ([PanelOrientationMath.manualHold]). One
     * tap reaches the hold in hand, instead of a chain of taps through re-anchoring layouts.
     */
    private fun rotateNowButton(): View =
        padButton("↻", context.getString(R.string.remote_rotate_description)).also { button ->
            tapOrHold(button, "rotate", {
                val sensed = orientationTracker.sensedHold
                applyPanelHold(PanelOrientationMath.manualHold(prefs.panelHold, sensed), "manual (sensed=$sensed)")
            }) { false }
        }

    /**
     * Turns the panel to [hold], the user's explicit choice ([how] says which control, for the log).
     * The model hears it before the pref is written, so the re-rendered panel's chip starts hidden;
     * the pref listener re-renders once no finger is on the panel, and that render hands the hold to
     * the air mouse.
     */
    private fun applyPanelHold(hold: Int, how: String) {
        val was = prefs.panelHold
        val next = hold.mod(4)
        suggestion.onPanelHold(next, SystemClock.uptimeMillis())
        suggestionChanged()
        android.util.Log.d(logTag, "rotate $how hold=$next (was $was)")
        if (next != was) prefs.panelHold = next
    }

    /**
     * Brings the chip on screen in line with [suggestion] (in place: visibility and glyph only), logs
     * a show or a hide, and schedules the model's next deadline.
     */
    private fun suggestionChanged() {
        val target = suggestion.shown
        if (target != chipLogged) {
            if (target != null) {
                android.util.Log.d(logTag, "rotate suggestion show target=$target panelHold=" + suggestion.panelHold)
            } else {
                android.util.Log.d(logTag, "rotate suggestion hide reason=" + suggestion.lastHide?.name?.lowercase(Locale.ROOT))
            }
            chipLogged = target
        }
        rotateChip?.let { chip ->
            if (target == null) {
                chip.visibility = View.GONE
            } else {
                val counterClockwise = PanelOrientationMath.suggestionTurn(suggestion.panelHold, target) == 3
                chip.text = if (counterClockwise) "↺ 회전" else "↻ 회전"
                chip.visibility = View.VISIBLE
            }
        }
        mainHandler.removeCallbacks(suggestionTick)
        suggestion.nextDeadline()?.let { mainHandler.postAtTime(suggestionTick, it) }
    }

    private fun backButton(): View =
        railButton(R.drawable.ic_remote_back, context.getString(R.string.remote_action_back),
            context.getString(R.string.remote_back_description),
            { actions.back() }, recoverFilterTap = true)

    private fun homeButton():View =
        railButton(R.drawable.ic_remote_home,anchorText("홈","Home"),
            anchorText("DeX 홈","DeX Home"),{ actions.home() },recoverFilterTap=true)

    private fun windowButton(): View {
        val direct=anchorController?.anchorMenuAvailable()==true
        return railButton(R.drawable.ic_remote_window_size,
            if(direct) anchorText("창","Window") else context.getString(R.string.remote_action_window),
            if(direct) anchorText("창 위치 · 크기 · 비율 · 프리셋","Window position, size, ratio and presets")
                else context.getString(R.string.remote_window_description),
            { if(direct) openAnchorMenu() else actions.toggleMaximize() })
    }

    private val anchorController get()=actions as? RemoteDexController
    private var anchorMode=false
    private var anchorPage=WindowEditorPage.PLACE
    private var anchorApplying=false
    private var anchorStep=5
    private var anchorProfile:AnchorQuickPolicy.Profile?=null
    private class HeldResize(val view:View,val taskId:Int,val axis:AnchorQuickEditor.Axis,
                             val direction:Int,val initial:AnchorPlacement.Pixels,val at:Long,
                             val x:Float,val y:Float,val pointer:Int) {
        var started=false
    }
    private var anchorHold:HeldResize?=null
    private var anchorReadout:TextView?=null
    private val anchorHoldTick=object:Runnable {
        override fun run() {
            val h=anchorHold ?: return
            if(!anchorMode || !expanded || !orientationTracker.screenOn || !h.view.isAttachedToWindow ||
                anchorSelected!=h.taskId || anchorPage!=WindowEditorPage.SIZE) {
                endAnchorHold();requestRender();return
            }
            val elapsed=SystemClock.uptimeMillis()-h.at
            if(elapsed>=AnchorHoldResize.DELAY_MS) {
                h.started=true
                val w=anchorWorkspace
                if(!anchorBusy && w!=null) {
                    val task=w.tasks.singleOrNull { it.id==h.taskId }
                    val next=runCatching { AnchorHoldResize.target(w.work,h.initial,h.axis,h.direction,elapsed) }.getOrNull()
                    if(task==null || next==null) {endAnchorHold();requestRender();return}
                    val target=AnchorPlacement.bounds(w.work,next)
                    if(!DexTasks.near(task.bounds,target)) submitAnchor(AnchorWorkspace.Action.PlacePixels(h.taskId,next),h)
                }
            }
            if(anchorHold===h) mainHandler.postDelayed(this,AnchorHoldResize.TICK_MS)
        }
    }
    private fun endAnchorHold() {
        anchorHold?.view?.alpha=1f
        anchorHold=null
        mainHandler.removeCallbacks(anchorHoldTick)
    }
    internal fun autoPlacementAllowed()=displayActive && orientationTracker.screenOn &&
        !appInFront && !settingsOpen && !anchorMode && !zoneMode && !touchRouter.touched &&
        Settings.canDrawOverlays(service)

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun resizeKey(title:String,w:AnchorWorkspace,id:Int,edit:AnchorPlacement.Pixels,
                          axis:AnchorQuickEditor.Axis,direction:Int):View=textButton(title).apply {
        textSize=15f; isFocusable=true
        contentDescription=title+anchorText(" · 길게 누르면 가속"," · hold to accelerate")
        background=rounded(Color.rgb(48,52,59),8f)
        isEnabled=!anchorBusy
        alpha=if(isEnabled) 1f else .45f
        val slop=ViewConfiguration.get(context).scaledTouchSlop
        fun click() {
            if(anchorMode && !anchorBusy && anchorWorkspace===w && anchorSelected==id)
                submitAnchor(AnchorWorkspace.Action.PlacePixels(id,AnchorQuickEditor.resize(w.work,edit,axis,direction,anchorStep)))
        }
        setOnClickListener { click() }
        setOnTouchListener { v,event ->
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if(!anchorMode || anchorBusy || anchorWorkspace!==w || anchorHold!=null) return@setOnTouchListener true
                    anchorHold=HeldResize(v,id,axis,direction,edit,event.eventTime,event.x,event.y,event.getPointerId(0))
                    v.alpha=PRESSED_ALPHA
                    mainHandler.postDelayed(anchorHoldTick,AnchorHoldResize.DELAY_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val h=anchorHold
                    if(h!=null && h.view===v && (event.pointerCount!=1 || kotlin.math.abs(event.x-h.x)>slop ||
                        kotlin.math.abs(event.y-h.y)>slop)) {
                        endAnchorHold();requestRender()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val h=anchorHold
                    if(h!=null && h.view===v) {
                        val tap=!h.started && event.getPointerId(event.actionIndex)==h.pointer &&
                            event.eventTime-h.at<AnchorHoldResize.DELAY_MS
                        endAnchorHold()
                        if(tap)click()
                        requestRender()
                    }
                }
                MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN -> {
                    if(anchorHold?.view===v){endAnchorHold();requestRender()}
                }
            }
            true
        }
        addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View)=Unit
            override fun onViewDetachedFromWindow(v:View) { if(anchorHold?.view===v)endAnchorHold() }
        })
    }
    private var anchorBusy=false
    private var anchorToken=0
    private var anchorWorkspace:AnchorWorkspace?=null
    private var anchorSelected:Int?=null
    private var anchorMessage=""
    private fun anchorText(ko:String,en:String)=if(context.resources.configuration.locales[0].language=="ko") ko else en

    private fun closeAnchorMenu() {
        endAnchorHold()
        anchorReadout=null
        if(!anchorMode) return
        anchorToken++
        anchorMode=false
        anchorBusy=false
        anchorApplying=false
        anchorWorkspace=null
        anchorSelected=null
        anchorController?.setAnchorMenuOpen(false)
    }

    internal fun invalidateAnchorMenu() {
        if(!anchorMode) return
        closeAnchorMenu()
        mainHandler.post { requestRender() }
    }

    private fun openAnchorMenu():Boolean {
        val controller=anchorController ?: return actions.openAnchorPlacement()
        if(anchorMode || zoneMode) return false
        resetPad()
        actions.endDrag()
        settingsOpen=false
        anchorMode=true
        anchorPage=WindowEditorPage.PLACE
        anchorApplying=false
        if(anchorProfile==null) anchorProfile=controller.anchorAutoConfig().profile
        controller.setAnchorMenuOpen(true)
        return refreshAnchorMenu()
    }

    private fun refreshAnchorMenu():Boolean {
        val controller=anchorController ?: return false
        if(!anchorMode || anchorApplying) return false
        anchorBusy=true
        anchorWorkspace=null
        anchorSelected=null
        anchorMessage=anchorText("실제 창 확인 중","Reading real windows")
        val token=++anchorToken
        val accepted=controller.readAnchorWorkspace { w ->
            if(!anchorMode || token!=anchorToken) return@readAnchorWorkspace
            anchorBusy=false; anchorWorkspace=w
            // Prefer the verified foreground task, or the only task. Never silently choose
            // the first of several windows when the foreground identity is ambiguous.
            anchorSelected=w?.preferredTaskId ?: w?.tasks?.singleOrNull()?.id
            anchorMessage=if(w==null) anchorText("조회 실패 · 다시 읽기","Read failed · retry") else ""
            requestRender()
        }
        if(!accepted && anchorMode && token==anchorToken) {
            anchorBusy=false
            anchorMessage=anchorText("Shizuku / DeX 상태 확인","Check Shizuku / DeX")
        }
        requestRender()
        return accepted
    }

    private fun anchorRailClose():View=railButton(R.drawable.ic_remote_back,anchorText("패드","Pad"),
        anchorText("창 메뉴 닫고 터치패드로 돌아가기","Close window menu and return to touchpad"),
        { closeAnchorMenu(); requestRender() }).apply { isEnabled=!anchorApplying }

    private fun anchorRailPage(page:WindowEditorPage):View {
        val (icon,label,desc)=when(page) {
            WindowEditorPage.PLACE -> Triple(R.drawable.ic_remote_zone,anchorText("위치","Place"),anchorText("앵커 · 전체 · 교환","Anchor, full, swap"))
            WindowEditorPage.SIZE -> Triple(R.drawable.ic_remote_window_size,anchorText("크기","Size"),anchorText("창 폭 · 높이 · 비율","Window width, height, ratio"))
            WindowEditorPage.PRESETS -> Triple(R.drawable.ic_remote_expand,anchorText("저장","Presets"),anchorText("A/B 프리셋 · 자동 배치","A/B presets and auto placement"))
        }
        return railButton(icon,label,desc,{ if(!anchorBusy) {
            anchorPage=page
            if(anchorWorkspace!=null) anchorMessage=""
            requestRender()
        } }).apply {
            if(anchorPage==page) background=rounded(Color.rgb(47,95,137),12f)
            isEnabled=!anchorBusy
        }
    }

    private fun submitAnchor(action:AnchorWorkspace.Action,group:HeldResize?=null) {
        val w=anchorWorkspace ?: return
        val controller=anchorController ?: return
        if(!anchorMode || anchorBusy || w.plan(action)==null || (anchorHold!=null && anchorHold!==group)) return
        anchorBusy=true
        anchorApplying=true
        anchorMessage=anchorText("적용 확인 중","Verifying window")
        val token=anchorToken
        val accepted=controller.applyAnchorPlacement(w,action,quiet=group!=null,historyGroup=group) { message,actual ->
            if(!anchorMode || token!=anchorToken) return@applyAnchorPlacement
            anchorBusy=false
            anchorApplying=false
            anchorWorkspace=actual
            if(actual==null) endAnchorHold()
            else if(group!=null && anchorHold===group) {
                val t=actual.tasks.singleOrNull { it.id==group.taskId }
                anchorReadout?.text=t?.let { "${it.bounds.width}×${it.bounds.height} · "+
                    anchorText("폭 ","W ")+((100L*it.bounds.width+actual.work.width/2)/actual.work.width)+"%" }
                    ?: anchorText("다시 읽기","Retry")
            }
            anchorMessage=if(actual==null) anchorText("실패 · 다시 읽기","Failed · retry")
                else if(action is AnchorWorkspace.Action.PlacePixels && action.spec.anchor!=AnchorPlacement.Anchor.FULL &&
                    action.spec.aspect!=AnchorPlacement.Aspect.FREE &&
                    action.spec.width.toLong()*action.spec.aspect.h>actual.work.height.toLong()*action.spec.aspect.w)
                    anchorText("높이 한계 · 가능한 최대 폭 적용","Height limit · width fitted")
                else ""
            requestRender()
        }
        if(!accepted) {
            endAnchorHold()
            anchorBusy=false; anchorApplying=false; anchorWorkspace=null
            anchorMessage=anchorText("대상 변경 · 다시 읽기","Target changed · retry")
        }
        requestRender()
    }

    private fun anchorPad():View=LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        background=rounded(Color.rgb(12,14,17),16f)
        setPadding(dp(4),dp(4),dp(4),dp(4))
        val w=anchorWorkspace
        val id=anchorSelected
        val edit=if(w!=null && id!=null) anchorController?.anchorEdit(w,id) else null
        val task=w?.tasks?.singleOrNull { it.id==id }
        fun label(t:DexTasks.Task):String {
            val pkg=t.component.substringBefore('/')
            return runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg,0)).toString() }
                .getOrDefault(pkg.substringAfterLast('.'))
        }
        addView(TextView(context).apply {
            anchorReadout=this
            text=if(task!=null && w!=null)
                "${label(task)} · ${task.bounds.width}×${task.bounds.height} · ${edit?.aspect?.label ?: "?"} · "+
                    anchorText("폭 ","W ")+((100L*task.bounds.width+w.work.width/2)/w.work.width)+"%"
                else if(w?.tasks?.isEmpty()==true) anchorText("열린 창 없음 · 저장/자동 설정 가능","No windows · presets/auto available")
                else anchorText("조절할 창 선택","Select a window")
            textSize=12f; gravity=Gravity.CENTER; setTextColor(Color.WHITE)
            maxLines=2; ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(-1,-2))
        if(anchorMessage.isNotBlank()) addView(TextView(context).apply {
            text=anchorMessage; textSize=11f; gravity=Gravity.CENTER
            setTextColor(Color.LTGRAY); maxLines=2; ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(-1,-2))
        // Large, click-only rows. Scroll only if the actual rotated handset is too short.
        val rows=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL }
        addView(android.widget.ScrollView(context).apply {
            isFillViewport=true
            addView(rows,android.widget.FrameLayout.LayoutParams(-1,-2))
        },LinearLayout.LayoutParams(-1,0,1f))
        fun key(title:String,description:String=title,active:Boolean=false,enabled:Boolean=true,run:()->Unit):View =
            textButton(title).apply {
                textSize=15f; maxLines=2; ellipsize=TextUtils.TruncateAt.END
                contentDescription=description
                background=rounded(if(active) Color.rgb(43,116,87) else Color.rgb(48,52,59),8f)
                isEnabled=enabled && !anchorBusy
                alpha=if(isEnabled) 1f else .45f
                releaseAction(this,title,{ if(anchorMode && !anchorBusy && anchorHold==null && anchorWorkspace===w) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    run()
                } })
            }
        fun line(vararg keys:View) {
            val row=LinearLayout(context).apply {
                orientation=LinearLayout.HORIZONTAL
                keys.forEachIndexed { index,v ->
                    addView(v,LinearLayout.LayoutParams(0,-1,1f).apply { if(index>0) leftMargin=dp(3) })
                }
            }
            rows.addView(row,LinearLayout.LayoutParams(-1,dp(RemotePanelLayout.EDITOR_ROW_DP)).apply { topMargin=dp(3) })
        }
        if(w==null) {
            if(!anchorBusy) line(key(anchorText("다시 읽기","Retry read")) { refreshAnchorMenu() })
            if(anchorPage!=WindowEditorPage.PRESETS)return@apply
        }
        if(w!=null && w.tasks.size in 1..2) {
            line(*w.tasks.map { t ->
                key(label(t),label(t)+" #"+t.id,active=t.id==id) { anchorSelected=t.id; anchorMessage=""; requestRender() }
            }.toTypedArray())
        } else if(w!=null && w.tasks.size>2) {
            line(key(task?.let { label(it)+" #"+it.id } ?: anchorText("미선택","None"),active=task!=null) {},
                key(anchorText("다음 창","Next")) {
                    val index=task?.let { w.tasks.indexOf(it) } ?: -1
                    anchorSelected=w.tasks[(index+1)%w.tasks.size].id; anchorMessage=""; requestRender()
                })
        }
        if(anchorPage==WindowEditorPage.PRESETS) {
            val profiles=AnchorQuickPolicy.Profile.entries
            val names=listOf("2D","UW","SBS")
            line(*profiles.mapIndexed { i,profile ->
                key(names[i],anchorText("저장 프로필 선택 · 모드 변경 없음","Select saved profile; no mode switch"),
                    active=anchorProfile==profile) {
                    anchorProfile=profile; anchorMessage=""; requestRender()
                }
            }.toTypedArray())
            val profile=anchorProfile
            line(key(anchorText("현재 하드웨어 모드 읽기","Read current hardware mode")) {
                val controller=anchorController
                val token=anchorToken
                anchorBusy=true
                anchorMessage=anchorText("하드웨어 모드 확인 중","Reading hardware mode")
                val started=controller?.detectAuraProfile { detected ->
                    if(anchorMode && anchorToken==token) {
                        anchorBusy=false
                        if(detected!=null) anchorProfile=detected
                        anchorMessage=if(detected==null) anchorText("모드 미확인 · 수동 선택","Mode unknown · select manually")
                            else anchorText("확인된 모드: ","Verified mode: ")+detected.name
                        requestRender()
                    }
                }==true
                if(!started) {
                    anchorBusy=false
                    anchorMessage=anchorText("하드웨어 제어 중 또는 연결 미확인","Hardware busy or unavailable")
                }
                requestRender()
            })
            line(*(0..1).map { slot ->
                val spec=profile?.let { AnchorPresetStore.read(context,it,slot) }
                val name=if(slot==0) "A" else "B"
                key(anchorText("적용 ","Apply ")+name,enabled=spec!=null && w!=null && id!=null) {
                    if(spec!=null && w!=null && id!=null) submitAnchor(AnchorWorkspace.Action.Place(id,spec))
                }
            }.toTypedArray())
            line(*(0..1).map { slot ->
                val name=if(slot==0) "A" else "B"
                key(anchorText("저장 ","Save ")+name,enabled=profile!=null && edit!=null && w!=null) {
                    if(profile!=null && edit!=null && w!=null) {
                        AnchorPresetStore.write(context,profile,slot,AnchorQuickEditor.toPreset(w.work,edit))
                        anchorMessage=anchorText("저장됨 · 창 변경 없음","Saved · windows unchanged")
                        requestRender()
                    }
                }
            }.toTypedArray())
            val controller=anchorController
            val config=controller?.anchorAutoConfig() ?: AnchorAutoPolicy.Config()
            rows.addView(TextView(context).apply {
                val currentMode=when(config.mode) {
                    AnchorAutoPolicy.Mode.OFF -> anchorText("끔","Off")
                    AnchorAutoPolicy.Mode.LAST -> anchorText("마지막 위치","Last")
                    AnchorAutoPolicy.Mode.SLOTS -> anchorText("A/B 자동","Auto A/B")
                }
                text=anchorText("자동 배치 · ","Auto placement · ")+currentMode+" · "+
                    if(config.followHardware) anchorText("하드웨어 모드","Hardware mode") else config.profile.name
                textSize=12f; gravity=Gravity.CENTER;setTextColor(Color.LTGRAY)
            },LinearLayout.LayoutParams(-1,dp(28)))
            line(*AnchorAutoPolicy.Mode.entries.map { mode ->
                val name=when(mode) {
                    AnchorAutoPolicy.Mode.OFF -> anchorText("끔","Off")
                    AnchorAutoPolicy.Mode.LAST -> anchorText("마지막 위치","Last")
                    AnchorAutoPolicy.Mode.SLOTS -> anchorText("A/B 자동","Auto A/B")
                }
                key(name,active=config.mode==mode && (config.followHardware || config.profile==profile),enabled=profile!=null) {
                    if(profile!=null) {
                        controller?.configureAnchorAuto(AnchorAutoPolicy.Config(mode,profile,config.followHardware))
                        anchorMessage=anchorText("새 창부터 적용","Applies to new windows")
                        requestRender()
                    }
                }
            }.toTypedArray())
            line(key(anchorText("하드웨어 모드 따라가기","Follow hardware mode"),active=config.followHardware) {
                controller?.configureAnchorAuto(config.copy(followHardware=!config.followHardware,
                    profile=profile ?: config.profile))
                anchorMessage=if(!config.followHardware) anchorText("실제 모드 확인 후에만 자동 배치","Auto only after hardware readback")
                    else anchorText("수동 프로필 사용","Use manual profile")
                requestRender()
            })
            val slots=(0..1).map { slot -> profile?.let { AnchorPresetStore.read(context,it,slot) } }
            val arrange=AnchorWorkspace.Action.Arrange(slots)
            line(key(anchorText("현재 창 A/B 배치","Arrange current A/B"),enabled=w?.plan(arrange)!=null) {
                submitAnchor(arrange)
            })
            line(key(anchorText("상세 설정","Details")) {
                closeAnchorMenu(); requestRender(); actions.openAnchorPlacement()
            })
            return@apply
        }
        if(w==null || id==null || task==null)return@apply
        if(edit==null) {
            line(key(anchorText("전체","Full")) {
                submitAnchor(AnchorWorkspace.Action.PlacePixels(id,AnchorPlacement.Pixels(AnchorPlacement.Anchor.FULL,w.work.width,w.work.height)))
            })
            return@apply
        }
        fun place(next:AnchorPlacement.Pixels)=submitAnchor(AnchorWorkspace.Action.PlacePixels(id,next))
        if(anchorPage==WindowEditorPage.PLACE) {
            val names=listOf("↖","↑","↗","←","●","→","↙","↓","↘")
            val descriptions=intArrayOf(R.string.anchor_tl,R.string.anchor_t,R.string.anchor_tr,
                R.string.anchor_l,R.string.anchor_c,R.string.anchor_r,R.string.anchor_bl,R.string.anchor_b,R.string.anchor_br)
            AnchorPlacement.Anchor.entries.take(9).chunked(3).forEachIndexed { row,anchors ->
                line(*anchors.mapIndexed { col,a ->
                    val i=row*3+col
                    key(names[i],context.getString(descriptions[i]),active=a==edit.anchor) {
                        place(AnchorQuickEditor.move(w.work,edit,a))
                    }
                }.toTypedArray())
            }
            line(key(anchorText("전체","Full"),active=edit.anchor==AnchorPlacement.Anchor.FULL) {
                place(AnchorQuickEditor.move(w.work,edit,AnchorPlacement.Anchor.FULL))
            },key(anchorText("교환","Swap"),enabled=w.plan(AnchorWorkspace.Action.Swap)!=null) {
                submitAnchor(AnchorWorkspace.Action.Swap)
            })
            val undo=anchorController?.anchorUndo(w,id)
            line(key(anchorText("이전 위치 복원","Restore previous"),enabled=undo!=null) {
                if(undo!=null)submitAnchor(undo)
            })
        } else {
            line(*AnchorPlacement.Aspect.entries.map { ratio ->
                key(if(ratio==AnchorPlacement.Aspect.FREE) anchorText("자유","Free") else ratio.label,
                    active=edit.aspect==ratio) { place(AnchorQuickEditor.aspect(edit,ratio)) }
            }.toTypedArray())
            fun sizeLine(axis:AnchorQuickEditor.Axis,minus:String,plus:String,enabled:Boolean=true) {
                val less=resizeKey(minus,w,id,edit,axis,-1).apply { isEnabled=isEnabled && enabled }
                val more=resizeKey(plus,w,id,edit,axis,1).apply { isEnabled=isEnabled && enabled }
                if(axis==AnchorQuickEditor.Axis.BOTH)
                    line(less,key("$anchorStep%",anchorText("작업영역 폭 기준 1% / 5%","Step 1% / 5% of work-area width")) {
                        anchorStep=if(anchorStep==5) 1 else 5; requestRender()
                    },more)
                else line(less,more)
            }
            sizeLine(AnchorQuickEditor.Axis.BOTH,anchorText("축소 −","Smaller −"),anchorText("확대 +","Larger +"))
            // Hold guidance lives in the settings info control and button descriptions.
            if(edit.aspect==AnchorPlacement.Aspect.FREE) {
                sizeLine(AnchorQuickEditor.Axis.WIDTH,anchorText("너비 −","Width −"),anchorText("너비 +","Width +"))
                sizeLine(AnchorQuickEditor.Axis.HEIGHT,anchorText("높이 −","Height −"),anchorText("높이 +","Height +"))
            }
        }
    }

    private var zoneMode=false
    private var zoneMoving=false
    private var zonePreview: RemoteZonePreview?=null
    private var zoneGeneration=0

    private fun clearZonePickerUi() {
        zoneGeneration++
        zoneMode=false
        zoneMoving=false
        zonePreview=null
    }

    private fun toggleZonePicker(): Boolean {
        if(zoneMoving || anchorMode) return false
        if(zoneMode) {
            actions.cancelZonePicker()
            clearZonePickerUi()
            requestRender()
            return true
        }
        // No old gesture, raw frame or held mouse button may reach the map.
        resetPad()
        actions.endDrag()
        settingsOpen=false
        zoneMode=true
        zoneMoving=false
        zonePreview=null
        val token=++zoneGeneration
        val ok=actions.beginZonePicker(
            preview={ data ->
                if(zoneMode && zoneGeneration==token) { zonePreview=data; requestRender() }
            },
            closed={
                if(zoneGeneration==token) {
                    clearZonePickerUi()
                    mainHandler.post { requestRender() }
                }
            })
        if(!ok) clearZonePickerUi()
        requestRender()
        return ok
    }

    private fun zoneCancelButton():View =
        railButton(R.drawable.ic_remote_back,context.getString(R.string.zone_cancel_short),
            context.getString(R.string.zone_cancel_description),{ toggleZonePicker() })
            .apply { isEnabled=!zoneMoving }

    private fun zoneHelpButton(): View = textButton(context.getString(R.string.zone_help_short)).apply {
        textSize = 10f
        contentDescription = context.getString(R.string.zone_help_title)
        isEnabled = !zoneMoving
        releaseAction(this, contentDescription.toString(), tap = {
            if (actions.openFovZoneSettings(showHelp = true)) toggleZonePicker()
        })
    }

    private fun zonePad(): View = LinearLayout(context).apply {
        orientation=LinearLayout.VERTICAL
        background=rounded(Color.rgb(12,14,17),16f)
        setPadding(dp(5),dp(5),dp(5),dp(5))
        val preview=zonePreview
        val currentZone = preview?.cells?.singleOrNull { it.selected && it.index > 0 }?.index
        addView(TextView(context).apply {
            text=when {
                zoneMoving -> context.getString(R.string.zone_moving)
                preview==null -> context.getString(R.string.zone_loading)
                currentZone != null -> context.getString(R.string.zone_target_current, preview.target, currentZone)
                else -> context.getString(R.string.zone_target,preview.target)
            }
            textSize=12f
            gravity=Gravity.CENTER
            setTextColor(Color.WHITE)
            maxLines=2
            ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(-1,-2))
        if(preview!=null && !zoneMoving) {
            val gridCells = preview.cells.filter { it.index > 0 }
            val alternateCells = preview.cells.filter { it.index == 0 }
            fun cellButton(cell: RemoteZonePreview.Cell, title: String): TextView {
                val label = cell.occupant ?: context.getString(R.string.zone_empty)
                val button = TextView(context).apply {
                    text = if (cell.index > 0 || cell.occupant != null) "$title\n$label" else title
                    gravity = Gravity.CENTER
                    textSize = 12f
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(Color.WHITE)
                    background = rounded(when {
                        cell.selected -> Color.rgb(43,116,87)
                        !cell.enabled -> Color.rgb(70,51,54)
                        cell.occupant != null -> Color.rgb(48,72,96)
                        else -> Color.rgb(39,45,51)
                    },8f)
                    contentDescription = if (cell.index > 0)
                        context.getString(R.string.zone_cell_description, cell.index, label)
                    else "$title, $label"
                    isEnabled = cell.enabled
                }
                releaseAction(button, cell.key, {
                    if (zoneMode && !zoneMoving && zonePreview === preview) {
                        zoneMoving = true
                        if (actions.chooseZone(cell.key)) {
                            button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            requestRender()
                        } else if (zoneMode) {
                            zoneMoving = false
                            requestRender()
                        }
                    }
                })
                return button
            }
            val map=object: android.view.ViewGroup(context) {
                private fun cellBounds(index: Int, frame: DexTasks.Bounds): DexTasks.Bounds {
                    val cell = gridCells[index]
                    return DexTasks.Bounds(
                        frame.left + (cell.left * frame.width).roundToInt(),
                        frame.top + (cell.top * frame.height).roundToInt(),
                        frame.left + (cell.right * frame.width).roundToInt(),
                        frame.top + (cell.bottom * frame.height).roundToInt(),
                    )
                }
                override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
                    val w=View.MeasureSpec.getSize(widthMeasureSpec)
                    val h=View.MeasureSpec.getSize(heightMeasureSpec)
                    setMeasuredDimension(w,h)
                    val frame = preview.mapFrame(w, h)
                    for(i in 0 until childCount) {
                        val bounds = cellBounds(i, frame)
                        getChildAt(i).measure(
                            View.MeasureSpec.makeMeasureSpec((bounds.width - dp(2)).coerceAtLeast(0), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec((bounds.height - dp(2)).coerceAtLeast(0), View.MeasureSpec.EXACTLY),
                        )
                    }
                }
                override fun onLayout(changed: Boolean,l: Int,t: Int,r: Int,b: Int) {
                    val frame = preview.mapFrame(r - l, b - t)
                    for(i in 0 until childCount) {
                        val bounds = cellBounds(i, frame)
                        val child = getChildAt(i)
                        child.layout(bounds.left, bounds.top, bounds.left + child.measuredWidth, bounds.top + child.measuredHeight)
                    }
                }
            }.apply {
                layoutDirection=View.LAYOUT_DIRECTION_LTR
                gridCells.forEach { addView(cellButton(it, it.index.toString())) }
            }
            addView(map, LinearLayout.LayoutParams(-1, 0, 1f))
            if (alternateCells.isNotEmpty()) {
                val buttons = alternateCells.map { cell ->
                    val label = if (cell.key == "LM") R.string.zone_left_middle else R.string.zone_right_middle
                    cellButton(cell, context.getString(label))
                }
                addView(buttonRow(*buttons.toTypedArray()), LinearLayout.LayoutParams(-1, dp(42)))
            }
        } else {
            addView(View(context),LinearLayout.LayoutParams(-1,0,1f))
        }
        addView(TextView(context).apply {
            text=context.getString(R.string.zone_hint)
            textSize=10f
            gravity=Gravity.CENTER
            setTextColor(Color.LTGRAY)
        },LinearLayout.LayoutParams(-1,-2))
    }

    /** Consistent vector + short label. */
    private fun railButton(icon: Int, label: String, description: String,
                           tap: () -> Unit, recoverFilterTap: Boolean = false,
                           hold: (() -> Boolean)? = null): TextView = textButton(label).apply {
        textSize = 9f
        setSingleLine(true)
        includeFontPadding = false
        setPadding(dp(2),dp(2),dp(2),dp(2))
        compoundDrawablePadding = dp(1)
        val drawable = androidx.core.content.ContextCompat.getDrawable(context,icon)?.mutate()
        drawable?.setBounds(0,0,dp(19),dp(19))
        setCompoundDrawables(null,drawable,null,null)
        contentDescription = description
        tooltipText = description
        releaseAction(this, label, tap, hold, recoverFilterTap)
    }

    /** Commit at the real lift; a scroll/second finger cancels even an already armed hold. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun releaseAction(view: View, label: String, tap: () -> Unit,
                              hold: (() -> Boolean)? = null, recoverFilterTap: Boolean = false) {
        view.isFocusable = true
        val press = RemoteRailPress(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
        var signalled = false
        fun dispatch(outcome: PressClassifier.Outcome) {
            if (outcome == PressClassifier.Outcome.NONE) return
            val alreadySignalled = signalled
            mainHandler.post {
                if (!view.isAttachedToWindow || !view.isEnabled || !displayActive || !expanded) return@post
                try {
                    android.util.Log.i(logTag,"release action=$label outcome=$outcome")
                    if (outcome == PressClassifier.Outcome.TAP || hold == null) tap()
                    else if (hold() && !alreadySignalled) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                } catch (e: Exception) {
                    android.util.Log.e(logTag,"Release action failed: $label $outcome",e)
                    Toast.makeText(context,context.getString(R.string.remote_action_failed,label),Toast.LENGTH_LONG).show()
                }
            }
        }
        val tick = Runnable {
            if (view.isAttachedToWindow && press.tick(SystemClock.uptimeMillis()) && hold != null) {
                signalled = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
        view.setOnTouchListener { v,event ->
            when(event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    signalled = false
                    v.alpha = PRESSED_ALPHA
                    press.down(event.eventTime,event.x,event.y)
                }
                MotionEvent.ACTION_MOVE -> press.move(event.x,event.y)
                MotionEvent.ACTION_UP -> { v.alpha = 1f; dispatch(press.up(event.eventTime,event.x,event.y)) }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    v.alpha = 1f
                    val recoverTap = recoverFilterTap && event.actionMasked==MotionEvent.ACTION_CANCEL &&
                        event.flags and MotionEvent.FLAG_CANCELED != 0
                    dispatch(press.cancel(event.eventTime,event.x,event.y,recoverTap))
                }
            }
            mainHandler.removeCallbacks(tick)
            if (hold != null) press.nextDeadlineMs?.let { mainHandler.postAtTime(tick,it) }
            true
        }
        view.setOnClickListener { signalled=false; dispatch(PressClassifier.Outcome.TAP) }
        if (hold != null) view.setOnLongClickListener {
            signalled=false; dispatch(PressClassifier.Outcome.LONG); true
        }
    }

    private var padGuideOpen=false

    /** All settings remain reachable by scrolling; rows keep 48 dp touch targets. */
    private fun settingsSheet(): android.widget.ScrollView {
        val rows = try {
            buildingSettingsControls = true
            settingsRows(48)
        } finally { buildingSettingsControls = false }
        val content=LinearLayout(context).apply {
            orientation=LinearLayout.VERTICAL
            rows.forEachIndexed { i,(row,heightDp) ->
                addView(row,LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    if(heightDp<0) LinearLayout.LayoutParams.WRAP_CONTENT else dp(heightDp)).apply {
                    if(i>0) topMargin=dp(6)
                })
            }
        }
        return android.widget.ScrollView(context).apply {
            isFillViewport=false
            addView(content,FrameLayout.LayoutParams(-1,-2))
        }
    }

    private fun settingsRows(rowDp: Int): List<Pair<View, Int>> = buildList {
        // Common input controls, then explicitly named advanced layout operations.
        add(settingsAction(anchorText("ⓘ 조작 안내","ⓘ Controls guide")) {
            padGuideOpen=!padGuideOpen
            requestRender()
        } to rowDp)
        if(padGuideOpen) add(TextView(context).apply {
            text=padInstructions()+"\n"+anchorText("크기: 짧게 누르기 1%/5%, 길게 누르기 가속. 비율 잠금은 가로 폭 기준.",
                "Size: tap 1%/5%, hold to accelerate. Locked ratios use width.")
            textSize=13f;setTextColor(Color.LTGRAY);setPadding(dp(6),dp(8),dp(6),dp(8))
        } to -2)
        add(cursorToggle() to rowDp)
        add(buttonRow(
            settingsAction(anchorText("커서 중앙","Center cursor")) {
                settingsOpen=false; requestRender(); actions.recenter()
            },
            settingsAction(anchorText("디밍 설정","Dimming settings")) {
                runCatching { service.startActivity(SettingsActivity.dimmingIntent(service).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Toast.makeText(context,R.string.native_dex_open_failed,Toast.LENGTH_SHORT).show() }
            },
        ) to rowDp)
        add(speedStepper(context.getString(R.string.remote_quick_touchpad_speed),
            { prefs.pointerSpeed },RemoteDockPrefs.TOUCHPAD_SPEED_MIN,RemoteDockPrefs.TOUCHPAD_SPEED_MAX) {
                touchpadSpeed=it; prefs.pointerSpeed=it
            } to rowDp)
        add(speedStepper(context.getString(R.string.remote_quick_air_sensitivity),
            { prefs.airSensitivity },RemoteDockPrefs.AIR_SENSITIVITY_MIN,RemoteDockPrefs.AIR_SENSITIVITY_MAX) {
                actions.setAirSensitivity(it)
            } to rowDp)
        add(buttonRow(dimToggle(), headToggle()) to rowDp)
        if(anchorController?.anchorMenuAvailable()==true) {
            add(TextView(context).apply {
                text=anchorText("고급 · 고정 Zone (여러 창 배치용)","Advanced · fixed Zones (multiple windows)")
                textSize=12f; gravity=Gravity.CENTER_VERTICAL; setTextColor(OFF_TEXT_COLOR)
            } to 28)
            add(buttonRow(
                settingsAction(anchorText("Zone 개별 이동","Move to Zone")) {
                    settingsOpen=false
                    toggleZonePicker()
                },
                settingsAction(anchorText("Zone 일괄 배치","Arrange Zones")) {
                    settingsOpen=false
                    requestRender()
                    actions.arrangeZoneWindows()
                }
            ) to rowDp)
            add(settingsLink(R.string.remote_action_zones) { actions.openFovZoneSettings() } to rowDp)
            add(settingsLink(R.string.remote_action_display_settings) { actions.openFovZoneSettings(showTuning = true) } to rowDp)
            add(settingsLink(R.string.aura_direct_hardware_quick) {
                if(anchorController?.openAuraHardwareSettings()!=true)
                    Toast.makeText(context,anchorText("Aura 연결 또는 제어 상태 확인","Check Aura connection or busy state"),Toast.LENGTH_SHORT).show()
            } to rowDp)
        }
    }

    private fun settingsAction(label:String,run:()->Unit):View=momentary(label,label,textSize=13f,run=run).apply {
        maxLines=2
        ellipsize=TextUtils.TruncateAt.END
    }

    private fun speedStepper(caption:String,get:()->Float,min:Float,max:Float,set:(Float)->Unit):View {
        fun label()=caption+" · "+multiplierLabel(get())
        val value=TextView(context).apply {
            text=label(); textSize=12f; gravity=Gravity.CENTER; setTextColor(Color.WHITE)
            maxLines=2; ellipsize=TextUtils.TruncateAt.END
        }
        fun stepButton(delta:Int):View=momentary(if(delta<0) "−" else "+",
            caption+if(delta<0) " −0.05" else " +0.05") {
                set(RemotePanelLayout.speedStep(get(),delta,min,max))
                value.text=label()
            }
        return LinearLayout(context).apply {
            orientation=LinearLayout.HORIZONTAL
            addView(stepButton(-1),LinearLayout.LayoutParams(dp(52),-1))
            addView(value,LinearLayout.LayoutParams(0,-1,1f))
            addView(stepButton(1),LinearLayout.LayoutParams(dp(52),-1))
        }
    }

    private fun settingsLink(labelRes: Int, open: () -> Unit): View {
        val label = context.getString(labelRes)
        return settingsAction(label) { open() }
    }

    private fun multiplierLabel(value: Float): String = String.format(Locale.US, "%.2f×", value)

    /**
     * The head compensation switch (the glasses IMU steadies the air mouse while the body moves).
     * While it is on and the air mouse runs without live head rates an amber line says so; that
     * line is kept in [headStatusLine] so [refreshHeadStatus] can follow the IMU without a re-render.
     */
    private fun headToggle(): View = toggleView(
        context.getString(R.string.remote_quick_head_compensation),
        "머리 움직임 보정 (안경 IMU)",
        prefs.headCompensation,
        status = headStatusText(),
        labelSize = 12f,
        keepStatusLine = { headStatusLine = it },
    ) { actions.setHeadCompensation(!prefs.headCompensation) }

    /** The head switch's amber line, or null when there is nothing to say. */
    private fun headStatusText(): String? =
        if (prefs.headCompensation && prefs.airMouse && !actions.headMotionLive) "안경 IMU 없음" else null

    /**
     * Auto-dimming of the glasses ([Prefs.dimAuto]), the same setting as the app's settings screen
     * and the Quick Settings tile ([DimTileService]); the accessibility service applies it as it is
     * saved. These settings live in the app's preferences, which this panel does not observe, so the
     * switch re-renders the panel itself (after the lift) and asks the tile to show the new state.
     */
    private fun dimToggle(): View = toggleView(
        "자동 디밍",
        "안경 화면 자동 디밍 (탭 = 켜기/끄기, 길게 = 세부 설정)",
        appPrefs.dimAuto,
        labelSize = 12f,
        holdAction = {
            runCatching {
                service.startActivity(SettingsActivity.dimmingIntent(service).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { android.util.Log.w(logTag, "Could not open dimming settings", it) }.isSuccess
        },
    ) {
        appPrefs.dimAuto = !appPrefs.dimAuto
        DimTileService.refresh(service)
    }

    /** Explicit system cursor option; overlay cursor remains the default and fallback. */
    private fun cursorToggle(): View {
        val wanted = prefs.systemCursor
        val active = actions.systemCursorActive
        return toggleView(
            "DeX 시스템 커서 (Shizuku 필요)",
            "DeX 시스템 커서, Shizuku 필요 (끄면 앱 커서)",
            wanted,
            status = if (wanted && !active) "준비 안 됨 · 앱 커서 사용 중" else null,
            labelSize = 12f,
        ) { actions.setSystemCursor(!prefs.systemCursor) }
    }

    /**
     * An on/off switch, styled apart from the one-shot buttons: off is outlined with grey text and
     * the knob on the left; on is filled with the accent, white text and the knob on the right.
     * [status] adds a small amber line under the label; [labelSize] lets a long label fit.
     * [keepStatusLine] receives that line, made (hidden) even without a [status], so the caller can
     * change it in place later.
     */
    private fun toggleView(
        label: String,
        description: String,
        on: Boolean,
        status: String? = null,
        labelSize: Float = 14f,
        keepStatusLine: ((TextView) -> Unit)? = null,
        holdAction: (() -> Boolean)? = null,
        run: () -> Unit,
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(10), 0)
            background = if (on) rounded(ACTIVE_COLOR, 22f) else outlined(OFF_STROKE_COLOR, 22f)
            contentDescription = "$description, ${if (on) "켜짐" else "꺼짐"}"
            isSelected = on
            isClickable = true
            // A switch's own re-render (its pref changed) waits for the lift.
            val switchLabel = "$label (switch, was " + (if (on) "on" else "off") + ")"
            if (holdAction == null) actOnPress(this, switchLabel, run = run)
            else tapOrHold(this, switchLabel, run, holdAction)
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        texts.addView(TextView(context).apply {
            text = label
            textSize = labelSize
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(if (on) Color.WHITE else OFF_TEXT_COLOR)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (status != null || keepStatusLine != null) {
            val line = TextView(context).apply {
                text = status
                textSize = 10f
                setTextColor(if (on) Color.argb(255, 255, 214, 130) else WARN_COLOR)
                maxLines = 1
                visibility = if (status != null) View.VISIBLE else View.GONE
            }
            texts.addView(line)
            keepStatusLine?.invoke(line)
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(switchTrack(on), LinearLayout.LayoutParams(dp(34), dp(20)).apply { marginStart = dp(6) })
        return row
    }

    private fun switchTrack(on: Boolean): View = FrameLayout(context).apply {
        background = rounded(if (on) Color.argb(120, 255, 255, 255) else Color.argb(255, 70, 75, 84), 10f)
        val knob = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (on) Color.WHITE else Color.argb(255, 150, 156, 166))
            }
        }
        addView(knob, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER_VERTICAL or if (on) Gravity.END else Gravity.START).apply {
            marginStart = dp(3)
            marginEnd = dp(3)
        })
    }

    /** A one-shot button ([actOnPress]). */
    private fun momentary(
        label: String,
        description: String,
        textSize: Float = 20f,
        run: () -> Unit,
    ): TextView = textButton(label).apply {
        this.textSize = textSize
        contentDescription = description
        actOnPress(this, label, run = run)
    }

    /**
     * Makes [view] act when the finger lands, not on the click at the lift: Android's accessibility
     * input filter cancels a touch when another input device's event (the air mouse, the touchpad's
     * virtual mouse) arrives during it (spec section O), and a cancelled touch never clicks; the
     * shell's air hold-back cannot recall a batch already on its way. Dimmed while pressed. A click
     * without a touch (TalkBack, a keyboard) still acts. An action that re-renders the panel waits
     * for the lift through [requestRender], so acting early never cuts the touch.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun actOnPress(view: View, label: String, onDown: (() -> Unit)? = null, run: () -> Unit) {
        if (buildingSettingsControls) {
            releaseAction(view, label, run)
            return
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // At once, not posted: [panelTouch] reads what it marks right after this.
                    onDown?.invoke()
                    v.alpha = PRESSED_ALPHA
                    android.util.Log.d(logTag, "press $label")
                    // Posted: the panel's own handling of this press (the air mouse's rewind and
                    // hold, panelTouch) runs first, so the action aims where the press began.
                    mainHandler.post { run() }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.alpha = 1f
            }
            true
        }
        view.setOnClickListener {
            android.util.Log.d(logTag, "click $label")
            run()
        }
    }

    /**
     * Gives [view] a tap and a long action, told apart by a [PressClassifier]: nothing happens when
     * the finger lands; [tap] runs at the lift (or at a filter-made cancel while the press is still
     * a tap, spec section O), posted so the panel's own handling of the touch runs first, as for
     * [actOnPress]; [hold] runs once the finger has held [PressClassifier.LONG_PRESS_MS] inside the
     * touch slop, with a haptic tick when it returns true (it acted), and the lift then does nothing.
     * A long press fires while the finger is still down, so the air mouse is held still for it like
     * for any panel press. Dimmed while pressed. TalkBack's click and long click reach the same two.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun tapOrHold(view: View, label: String, tap: () -> Unit, hold: () -> Boolean) {
        if (buildingSettingsControls) {
            releaseAction(view, label, tap, hold)
            return
        }
        val press = PressClassifier(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
        fun act(outcome: PressClassifier.Outcome) {
            when (outcome) {
                PressClassifier.Outcome.TAP -> {
                    android.util.Log.d(logTag, "tap $label")
                    mainHandler.post { tap() }
                }
                PressClassifier.Outcome.LONG -> {
                    android.util.Log.d(logTag, "long press $label")
                    if (hold()) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                PressClassifier.Outcome.NONE -> Unit
            }
        }
        val longTick = object : Runnable {
            override fun run() {
                // A view a re-render or the panel's removal took away holds no press any more.
                if (!view.isAttachedToWindow) return
                act(press.tick(SystemClock.uptimeMillis()))
            }
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.alpha = PRESSED_ALPHA
                    android.util.Log.d(logTag, "press $label")
                    // This view's own landing: a split event's downTime may be another finger's.
                    press.down(event.eventTime, event.x, event.y)
                }
                MotionEvent.ACTION_MOVE -> press.move(event.x, event.y)
                MotionEvent.ACTION_UP -> {
                    v.alpha = 1f
                    act(press.up(event.eventTime))
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    val byFilter = event.flags and MotionEvent.FLAG_CANCELED != 0
                    act(press.cancel(event.eventTime, event.x, event.y, byFilter))
                }
            }
            mainHandler.removeCallbacks(longTick)
            press.nextDeadlineMs?.let { mainHandler.postAtTime(longTick, it) }
            true
        }
        view.setOnClickListener {
            android.util.Log.d(logTag, "click $label")
            tap()
        }
        view.setOnLongClickListener {
            android.util.Log.d(logTag, "long click $label")
            hold()
            true
        }
    }

    /**
     * A dock slot clicks at the lift and opens its picker on a long press, so unlike the one-shot
     * controls it cannot act on the landing. A touch the accessibility input filter cancels (spec
     * section O) gets no lift: a cancel that comes while the press is still a tap (before
     * [RemoteControlMath.TAP_MAX_MS] and the long press, inside the touch slop) is its click. The
     * view's own touch handling runs as before.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun clickOnCancelledTap(view: View) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        val tapMs = minOf(RemoteControlMath.TAP_MAX_MS, ViewConfiguration.getLongPressTimeout().toLong())
        var downAt = 0L
        var downX = 0f
        var downY = 0f
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // This view's own landing: a split event's downTime may be another finger's.
                    downAt = event.eventTime
                    downX = event.x
                    downY = event.y
                }
                MotionEvent.ACTION_CANCEL -> {
                    val tap = event.flags and MotionEvent.FLAG_CANCELED != 0 &&
                        event.eventTime - downAt < tapMs &&
                        abs(event.x - downX) + abs(event.y - downY) <= slop
                    if (tap) {
                        android.util.Log.d(logTag, "cancelled tap after " + (event.eventTime - downAt) + " ms counts as a click")
                        mainHandler.post { v.performClick() }
                    }
                }
            }
            false
        }
    }

    /** Views of equal width in one row, 4 dp apart. */
    private fun buttonRow(vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (i < views.lastIndex) marginEnd = dp(4)
            })
        }
    }

    private fun outlined(stroke: Int, radiusDp: Float, fill: Int = Color.argb(160, 30, 33, 38)) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(2), stroke)
        cornerRadius = dp(radiusDp.toInt()).toFloat()
    }

    /**
     * A dock slot: the app's icon, or for an empty slot a plain "+" in the neutral style of the
     * other panel buttons (the platform's add icon was a green disc that read as a status light).
     */
    private fun dockButton(slot: Int): View {
        val packageName = prefs.packageFor(slot)
        val b: View = if (packageName != null) {
            ImageButton(context).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = rounded(Color.argb(215, 48, 52, 59), 12f)
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                runCatching {
                    setImageDrawable(context.packageManager.getApplicationIcon(packageName))
                    contentDescription = context.packageManager.getApplicationLabel(
                        context.packageManager.getApplicationInfo(packageName, 0)
                    )
                }.onFailure { contentDescription = packageName }
            }
        } else {
            textButton("+").apply {
                setTextColor(OFF_TEXT_COLOR)
                background = rounded(Color.argb(215, 48, 52, 59), 12f)
                isClickable = true
                contentDescription = "앱 지정 ${slot + 1}"
            }
        }
        b.setOnClickListener {
            android.util.Log.d(logTag, "click dock slot $slot (" + prefs.packageFor(slot) + ")")
            // The popup has done its job.
            setMenuOpen(false)
            if (prefs.packageFor(slot) == null) actions.pickSlot(slot) else actions.launchSlot(slot)
        }
        b.setOnLongClickListener {
            android.util.Log.d(logTag, "long click dock slot $slot")
            setMenuOpen(false)
            actions.pickSlot(slot)
            true
        }
        clickOnCancelledTap(b)
        return b
    }

    /**
     * The touchpad: a hint and the listener that hands its touch events to [touchRouter] (which
     * feeds [padMachine] with them unless raw frames do). The RotatedFrame turns the touch points
     * too, so x/y here are upright for the hand.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun touchpad(): View {
        val pad = TextView(context).apply {
            text = padHint()
            setCompoundDrawablesWithIntrinsicBounds(0,R.drawable.ic_remote_air,0,0)
            compoundDrawablePadding=dp(8)
            contentDescription=padInstructions()
            setTextColor(Color.argb(180, 255, 255, 255))
            textSize = 12f
            gravity = Gravity.CENTER
            background = rounded(Color.argb(210, 12, 14, 17), 16f)
            setPadding(dp(2), dp(PAD_ROW_DP), dp(2), dp(PAD_ROW_DP))
        }
        padView = pad
        pad.setOnTouchListener { v, event ->
            // A touchpad a re-render replaced: its late events (the cancel of its removal) belong
            // to no gesture any more.
            if (v === padView) feedPad(event)
            true
        }
        return pad
    }

    private fun padHint():String {
        val mode=if(prefs.airMouse) anchorText("공중 마우스","AIR MOUSE") else "TOUCHPAD"
        val auto=anchorController?.anchorAutoConfig()?.mode
        return mode+when(auto) {
            AnchorAutoPolicy.Mode.LAST -> "\n"+anchorText("자동: 마지막 위치","Auto: last")
            AnchorAutoPolicy.Mode.SLOTS -> "\n"+anchorText("자동: A/B","Auto: A/B")
            else -> ""
        }
    }

    /** Full guide is explicitly opened from settings rather than printed over the pad. */
    private fun padInstructions(): String {
        val system = actions.systemCursorActive
        val drag = if (appPrefs.remoteTapDrag) TAP_DRAG_HINT else HOLD_DRAG_HINT
        val railHint = context.getString(R.string.remote_rail_hold_hint)
        val autoHint=anchorController?.anchorAutoConfig()?.let { config ->
            when(config.mode) {
                AnchorAutoPolicy.Mode.OFF -> ""
                AnchorAutoPolicy.Mode.LAST -> "\n"+anchorText("자동: 마지막 위치","Auto: last placement")
                AnchorAutoPolicy.Mode.SLOTS -> "\n"+anchorText("자동: A/B 슬롯","Auto: A/B slots")
            }
        }.orEmpty()
        val airHint = context.getString(R.string.remote_air_hold_hint)
        return when {
            prefs.airMouse -> "공중 마우스 · 폰을 겨누세요\n탭 = 클릭 · 길게 = 드래그" +
                (if (system) "\n$SYSTEM_TWO_FINGER_HINT" else "") + "\n$THREE_FINGER_HINT\n$airHint"
            system -> "DeX 커서 TOUCHPAD\n$drag\n$SYSTEM_TWO_FINGER_HINT\n$THREE_FINGER_HINT\n$railHint"
            else -> "DeX TOUCHPAD\n$drag\n두 손가락 ↑↓ = 커서 아래 창 스와이프\n$THREE_FINGER_HINT\n$railHint"
        } + if(anchorController?.anchorMenuAvailable()==true) "\n${context.getString(R.string.remote_pad_menu_hint)}"+autoHint else ""
    }

    /** Hands one window touch event of the touchpad to [touchRouter], per contact, at its event time. */
    private fun feedPad(event: MotionEvent) {
        val t = event.eventTime
        when (val action = event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                touchRouter.windowPadDown(t, event.getPointerId(i), event.getX(i), event.getY(i), first = action == MotionEvent.ACTION_DOWN)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) touchRouter.windowPadMove(event.getPointerId(i), event.getX(i), event.getY(i))
                touchRouter.windowPadMoved(t)
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP ->
                touchRouter.windowPadUp(t, event.getPointerId(event.actionIndex), last = action == MotionEvent.ACTION_UP)
            MotionEvent.ACTION_CANCEL -> touchRouter.windowPadCancel(t)
        }
        schedulePadTick()
    }

    /**
     * A raw touchscreen frame from the shell service, while the controller has it subscribed (the
     * panel open with the system cursor switched on). Placed on the panel as it is on screen now,
     * at most once per frame and only when a contact lands or moves on the touchpad.
     */
    fun rawTouchFrame(frame: TouchFrame) {
        if (!touchRouter.rawActive) return
        latestRawFrame = frame
        deliverAuthorizedRaw(frame)
    }

    private fun deliverAuthorizedRaw(frame: TouchFrame) {
        if (!orientationTracker.screenOn || root?.isShown != true) return
        if (!rawWindowAuthorized) {
            val point = rawWindowDownPoint ?: return
            if (abs(frame.uptimeMs - rawWindowDownAt) > 250L || naturalWidth <= 0 || naturalHeight <= 0) return
            val hit = frame.contacts.any { contact ->
                if (!contact.hasPosition) false else {
                    val (x, y) = naturalToDisplay(contact.x, contact.y, phoneDisplay.rotation, naturalWidth, naturalHeight)
                    abs(x - point.first) <= dp(32) && abs(y - point.second) <= dp(32)
                }
            }
            if (!hit) return
            rawWindowAuthorized = true
        }
        val placement by lazy(LazyThreadSafetyMode.NONE) { rawPlacement() }
        touchRouter.rawFrame(frame) { contact -> placement?.invoke(contact) }
        schedulePadTick()
        if (!frame.anyDown) {
            rawWindowAuthorized = false
            rawWindowDownPoint = null
        }
    }

    /**
     * Whether raw touchscreen frames flow ([RemoteShellBridge.subscribeTouches]; the controller also
     * says false when it ends the subscription). While they do they feed the touchpad; when they
     * stop, a touchpad touch they fed is cancelled and the window's events serve from the next touch.
     */
    fun rawTouchStatus(available: Boolean) {
        if (available == touchRouter.rawActive) return
        rawWindowAuthorized = false
        rawWindowDownPoint = null
        latestRawFrame = null
        android.util.Log.i(logTag, "touchpad input: " + if (available) "raw touchscreen frames" else "window touch events")
        touchRouter.rawStatus(available, SystemClock.uptimeMillis())
        schedulePadTick()
    }

    /**
     * How raw contacts are placed on the panel as it is on screen now: display 0's pixels from the
     * natural-orientation coordinates ([naturalToDisplay] with the live display rotation), then the
     * touchpad's upright pixels and the panel window's through the views' own transforms (the
     * window position and the [RotatedFrame] turn, as [View.transformMatrixToLocal] has them). Taken
     * per frame, never kept from a render: a display rotation turns the panel in place without one
     * ([turnInPlace]). Null while that would be wrong: no touchpad, a layout pending (a turn not laid
     * out yet), or a display rotation the window is not turned for.
     */
    private fun rawPlacement(): ((TouchContact) -> PanelTouchRouter.Spot)? {
        val frame = root as? RotatedFrame ?: return null
        val pad = padView ?: return null
        if (!pad.isAttachedToWindow || pad.width == 0 || frame.isLayoutRequested) return null
        val rotation = phoneDisplay.rotation
        if (rotation != layoutRotation || naturalWidth == 0) return null
        val toPad = Matrix().also(pad::transformMatrixToLocal)
        val toPanel = Matrix().also(frame::transformMatrixToLocal)
        // Children of one FrameLayout, the touchpad at its origin: their frames are in touchpad pixels.
        val overlays = padOverlays.filter { it.visibility == View.VISIBLE }
        val padWidth = pad.width
        val padHeight = pad.height
        val panelWidth = frame.width
        val panelHeight = frame.height
        val point = FloatArray(2)
        return { contact ->
            val (sx, sy) = naturalToDisplay(contact.x, contact.y, rotation, naturalWidth, naturalHeight)
            point[0] = sx
            point[1] = sy
            toPanel.mapPoints(point)
            val onPanel = point[0] >= 0f && point[0] < panelWidth && point[1] >= 0f && point[1] < panelHeight
            point[0] = sx
            point[1] = sy
            toPad.mapPoints(point)
            val x = point[0]
            val y = point[1]
            val onOverlay = overlays.any { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
            val area = when {
                x >= 0f && x < padWidth && y >= 0f && y < padHeight && !onOverlay -> PanelTouchRouter.Area.PAD
                onPanel -> PanelTouchRouter.Area.PANEL
                else -> PanelTouchRouter.Area.OUTSIDE
            }
            PanelTouchRouter.Spot(x, y, area)
        }
    }

    /** Reads [naturalWidth] and [naturalHeight] from the display's bounds, long side by [naturalLandscape]. */
    private fun readNaturalSize() {
        val bounds = wm.maximumWindowMetrics.bounds
        val long = maxOf(bounds.width(), bounds.height())
        val short = minOf(bounds.width(), bounds.height())
        naturalWidth = if (naturalLandscape) long else short
        naturalHeight = if (naturalLandscape) short else long
    }

    /**
     * Posts [padTick] for the machine's next deadline, a little late: a lift whose event time is
     * just before the deadline may still be queued, and it should count as a tap, not a drag.
     */
    private fun schedulePadTick() {
        mainHandler.removeCallbacks(padTick)
        val at = padMachine.nextDeadlineMs ?: return
        mainHandler.postAtTime(padTick, at + PAD_TICK_GRACE_MS)
    }

    /**
     * The touchpad view goes away (re-render, removal): a touch on it ends here (a held drag is
     * released), the panel counts as untouched, and raw contacts still down are left alone until
     * they lift.
     */
    private fun resetPad() {
        rawWindowAuthorized = false
        rawWindowDownPoint = null
        latestRawFrame = null
        padView = null
        padOverlays = emptyList()
        menuPopup = null
        moreButtonFace = null
        menuTouch = false
        airButtonView = null
        mainHandler.removeCallbacks(padTick)
        padMachine.reset(SystemClock.uptimeMillis())
        touchRouter.reset()
    }

    /**
     * The last finger left the panel ([PanelTouchRouter.Output.touchEnded]): the rotate chip settles
     * (a pending one waits a quiet second more), and a re-render that waited for the lift runs.
     */
    private fun panelReleased() {
        suggestion.onTouch(false, SystemClock.uptimeMillis())
        suggestionChanged()
        if (!renderPending) return
        renderPending = false
        // Posted: the view dispatching this touch must not be removed from inside its listener.
        mainHandler.post { requestRender() }
    }

    private fun textButton(textValue: String) = TextView(context).apply {
        text = textValue
        setTextColor(Color.WHITE)
        textSize = 20f
        gravity = Gravity.CENTER
        background = rounded(Color.argb(220, 48, 52, 59), 14f)
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp.toInt()).toFloat()
    }

    private fun cornerGravity(corner: RemoteDockPrefs.Corner): Int = when (corner) {
        RemoteDockPrefs.Corner.TOP_LEFT -> Gravity.TOP or Gravity.START
        RemoteDockPrefs.Corner.TOP_RIGHT -> Gravity.TOP or Gravity.END
        RemoteDockPrefs.Corner.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.START
        RemoteDockPrefs.Corner.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.END
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        /** How long a destroyed panel's state is carried to the next one (a UiAutomation suppression lasts about 1 s). */
        const val CARRY_MS = 15_000L

        /** State of the last panel destroyed with its service; read once by the next [show]. */
        @Volatile
        var carried: Carried? = null

        /** Width of the touchpad and the button rows in the portrait layout. */
        const val PORTRAIT_WIDTH_DP = 360

        /** Diameter of a round button floating over the touchpad, and its gap to the edge and the next one. */
        const val PAD_BUTTON_DP = 48
        const val PAD_BUTTON_MARGIN_DP = 6

        /**
         * Bounds of the gap kept free at each side edge for system gestures ([sideGestureGaps]):
         * half the system-gesture inset, but at least this little and at most this much.
         */
        const val EDGE_GAP_MIN_DP = 12
        const val EDGE_GAP_MAX_DP = 20

        /** The pad's close (collapse) button, red so it stands out (user 2026-11-19). */
        val CLOSE_RED = Color.rgb(198, 40, 40)

        /** Where the touchpad's top row of controls ends: what lies under it (the menu, the hint) starts here. */
        const val PAD_ROW_DP = PAD_BUTTON_MARGIN_DP + PAD_BUTTON_DP + PAD_BUTTON_MARGIN_DP

        /** A square item of the more button's menu (a control or a quick-app slot). */
        const val MENU_ITEM_DP = 48

        /** The rotate chip in the touchpad's top row, left of the collapse button. */
        const val ROTATE_CHIP_WIDTH_DP = 88

        // Screen budgets for the pad, settings and single rail are calculated by RemotePanelLayout.


        /** Two-finger travel per wheel notch with the system cursor (spec E). */
        const val SCROLL_STEP_DP = 28

        /** Two-finger travel that fires the overlay cursor's one swipe per gesture. */
        const val SWIPE_DP = 42

        /**
         * The touchpad's timers run this late ([schedulePadTick]): about the latency of a lift
         * between the touchscreen and this app.
         */
        const val PAD_TICK_GRACE_MS = 20L

        /** A one-shot button while the finger is on it. */
        const val PRESSED_ALPHA = 0.55f

        const val TAP_DRAG_HINT = "길게 · 탭 후 다시 대고 밀기 = 드래그"

        const val HOLD_DRAG_HINT = "길게 누른 뒤 밀기 = 드래그"

        const val SYSTEM_TWO_FINGER_HINT = "두 손가락 탭 = 우클릭 · 두 손가락 ↑↓ = 스크롤"

        const val THREE_FINGER_HINT = "세 손가락 탭 = 뒤로"

        /** Fill of a switch that is on, and of the settings button while the sheet is open. */
        val ACTIVE_COLOR = Color.argb(245, 30, 136, 229)

        /** Outline and text of a switch that is off. */
        val OFF_STROKE_COLOR = Color.argb(255, 104, 110, 120)
        val OFF_TEXT_COLOR = Color.argb(255, 170, 176, 186)

        /** "On but not ready" line of the DeX cursor switch. */
        val WARN_COLOR = Color.argb(255, 240, 170, 60)

        /** A round button over the touchpad: translucent, so the pad still reads as one surface. */
        val PAD_BUTTON_COLOR = Color.argb(120, 48, 52, 59)
        val PAD_BUTTON_ACTIVE_COLOR = Color.argb(180, 30, 136, 229)
        val PAD_BUTTON_STROKE_COLOR = Color.argb(90, 255, 255, 255)

        /** Floating button while this app's own screen is in front. */
        const val MINI_BUTTON_DP = 34
        const val MINI_ALPHA = 0.55f
    }
}

/**
 * This app's resumed activities on the phone display, followed for the whole process: a panel
 * made after a service restart must know an app screen that was already in front (callbacks only
 * report later changes). Registered once, never removed. Main thread.
 */
private object AppScreens {
    private val resumed = HashSet<Int>()
    private val listeners = LinkedHashSet<() -> Unit>()
    private var registered = false

    /** One of this app's screens is in front on the phone display. */
    val inFront: Boolean
        get() = resumed.isNotEmpty()

    fun attach(app: Application, listener: () -> Unit) {
        if (!registered) {
            registered = true
            app.registerActivityLifecycleCallbacks(callbacks)
        }
        listeners += listener
    }

    fun detach(listener: () -> Unit) {
        listeners -= listener
    }

    private fun changed() {
        listeners.toList().forEach { it() }
    }

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (activity.display?.displayId != Display.DEFAULT_DISPLAY) return
            if (resumed.add(System.identityHashCode(activity))) changed()
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed.remove(System.identityHashCode(activity))) changed()
        }

        override fun onActivityDestroyed(activity: Activity) {
            if (resumed.remove(System.identityHashCode(activity))) changed()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }
}
