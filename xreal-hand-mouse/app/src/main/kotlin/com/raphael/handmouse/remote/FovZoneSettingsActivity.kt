package com.raphael.handmouse.remote

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.view.WindowInsets
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.raphael.handmouse.R
import com.raphael.handmouse.service.HandMouseAccessibilityService

/** Handset-only settings. The preview is a drawing of rectangles, never a second XR scene. */
class FovZoneSettingsActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_SHOW_HELP = "show_zone_help"
        const val EXTRA_SHOW_TUNING = "show_display_tuning"
        const val EXTRA_SHOW_ANCHORS = "show_anchor_picker"
    }

    private var helpDialog: AlertDialog? = null
    private var anchorDialog: AlertDialog? = null
    private var anchorReadToken = 0
    private lateinit var draft: FovZones.Config
    private var requestedCount = 4
    private lateinit var preview: ZoneLayoutPreview
    private lateinit var status: TextView
    private lateinit var estimate: TextView
    private lateinit var countText: TextView
    private lateinit var countLess: Button
    private lateinit var countMore: Button
    private lateinit var overlapText: TextView
    private lateinit var restoreButton: Button
    private lateinit var scroll: ScrollView
    private lateinit var zoneSection: LinearLayout
    private lateinit var tuningSection: LinearLayout
    private val configControls = mutableListOf<View>()
    private lateinit var tuneChoice: Spinner
    private lateinit var tuneStatus: TextView
    private lateinit var tuneRead: Button
    private lateinit var tuneTry: Button
    private lateinit var tuneTry1200: Button
    private lateinit var tuneKeep: Button
    private lateinit var tuneUndo: Button
    private lateinit var trialActions: LinearLayout
    private lateinit var trialStatus: TextView
    private val tuneListener: (DexTuneUiState.State) -> Unit = { state ->
        if (::tuneStatus.isInitialized) {
            tuneStatus.text = state.message.ifBlank { getString(R.string.dex_tune_idle) }
            // Confirm/undo stays on the phone screen while the long settings page scrolls.
            trialActions.visibility = if (state.busy || state.confirming || state.canUndo) View.VISIBLE else View.GONE
            trialStatus.text = if (state.confirming && state.secondsRemaining != null)
                getString(R.string.fov_trial_countdown, state.secondsRemaining)
            else tuneStatus.text.lineSequence().firstOrNull().orEmpty()
            tuneKeep.visibility = if (state.confirming) View.VISIBLE else View.GONE
            tuneUndo.visibility = if (state.canUndo || state.confirming) View.VISIBLE else View.GONE
            tuneKeep.isEnabled = state.confirming && !state.busy
            tuneUndo.isEnabled = state.canUndo && !state.busy && !FovZoneUiState.value.busy
            refreshPreview()
        }
    }
    private val stateListener: (FovZoneUiState.State) -> Unit = { state ->
        if (::status.isInitialized) {
            status.text = if ("TOP_CLIP_CLAMPED" in state.message)
                getString(R.string.zone_clip_top_limited)
            else state.message
            tuneListener(DexTuneUiState.value)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = FovZonePrefs.read(this)
        draft = saved.copy(
            centerWidth = savedInstanceState?.getInt("centerWidth") ?: saved.centerWidth,
            centerTop = savedInstanceState?.getInt("centerTop", -1) ?: saved.centerTop,
            centerBottom = savedInstanceState?.getInt("centerBottom", -1) ?: saved.centerBottom,
            overlapPx = savedInstanceState?.getInt("overlapPx") ?: saved.overlapPx,
        )
        requestedCount = FovZonePrefs.manualCount(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        zoneSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tuningSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(zoneSection)
        body.addView(tuningSection)
        fun text(id: Int, size: Float = 14f) = TextView(this).apply { setText(id); textSize = size }
        zoneSection.addView(Button(this).apply {
            setText(R.string.anchor_title)
            setOnClickListener { openAnchorDialog() }
        })
        zoneSection.addView(text(R.string.anchor_legacy, 23f))
        preview = ZoneLayoutPreview(this) { next, commit ->
            draft = next
            if (commit) applyDraft() else refreshPreview()
        }
        zoneSection.addView(preview, LinearLayout.LayoutParams(-1, dp(204)))
        configControls += preview
        countLess = Button(this).apply {
            text = "−"
            contentDescription = getString(R.string.zone_count_less)
            setOnClickListener { changeCount(-1) }
        }
        countMore = Button(this).apply {
            text = "+"
            contentDescription = getString(R.string.zone_count_more)
            setOnClickListener { changeCount(1) }
        }
        countText = TextView(this).apply {
            gravity = android.view.Gravity.CENTER
            textSize = 17f
        }
        zoneSection.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(countLess, LinearLayout.LayoutParams(dp(62), dp(48)))
            addView(countText, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(countMore, LinearLayout.LayoutParams(dp(62), dp(48)))
        })
        estimate = TextView(this)
        zoneSection.addView(estimate)
        overlapText = TextView(this)
        zoneSection.addView(overlapText)
        zoneSection.addView(SeekBar(this).apply {
            max = 120
            progress = draft.overlapPx
            minimumHeight = dp(48)
            contentDescription = getString(R.string.zone_overlap_label)
            configControls += this
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, px: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    draft = draft.copy(overlapPx = px, manualOverlap = true)
                    refreshPreview()
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = applyDraft()
            })
        })
        zoneSection.addView(CheckBox(this).apply {
            setText(R.string.zone_clip_top_short)
            isChecked = draft.clipTopCaption
            configControls += this
            setOnCheckedChangeListener { _, checked ->
                draft = draft.copy(clipTopCaption = checked)
                applyDraft()
            }
        })
        restoreButton = Button(this).apply {
            setText(R.string.fov_restore_windows)
            setOnClickListener {
                val service = HandMouseAccessibilityService.instance
                if (service == null) status.setText(R.string.fov_service_required)
                else service.requestFovZones(true)
            }
        }
        zoneSection.addView(restoreButton)
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        zoneSection.addView(status)
        tuningSection.addView(LinearLayout(this).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(text(R.string.fov_tuning_title,23f),LinearLayout.LayoutParams(0,-2,1f))
            addView(ImageButton(this@FovZoneSettingsActivity).apply {
                setImageResource(R.drawable.ic_info)
                contentDescription=getString(R.string.cd_show_description)
                setPadding(dp(12),dp(12),dp(12),dp(12))
                scaleType=ImageView.ScaleType.FIT_CENTER
                setOnClickListener {
                    AlertDialog.Builder(this@FovZoneSettingsActivity)
                        .setTitle(R.string.fov_tuning_title).setMessage(R.string.fov_tuning_guide)
                        .setPositiveButton(android.R.string.ok,null).show()
                }
            },LinearLayout.LayoutParams(dp(48),dp(48)))
        })
        tuningSection.addView(Button(this).apply {
            text="Aura hardware / IMU / diagnostics"
            setOnClickListener {
                if(!DexTuneUiState.value.busy && !DexTuneUiState.value.confirming && !FovZoneUiState.value.busy)
                    startActivity(Intent(this@FovZoneSettingsActivity,com.raphael.handmouse.aura.AuraHardwareActivity::class.java))
            }
        })
        tuningSection.addView(Button(this).apply {
            setText(R.string.remote_action_zones)
            setOnClickListener { showSection(tuning = false) }
        })
        val otherPresets = DexDisplayOverrides.Preset.entries.filterNot { it == DexDisplayOverrides.Preset.SIZE_1200 }
        tuneChoice = Spinner(this).apply {
            adapter = ArrayAdapter(this@FovZoneSettingsActivity, android.R.layout.simple_spinner_dropdown_item,
                otherPresets.map { getString(it.labelRes) })
            setSelection(savedInstanceState?.getInt("tunePreset", 0) ?: 0)
            contentDescription = getString(R.string.fov_tuning_title)
            minimumHeight = dp(48)
        }
        fun tuneButton(label: Int, action: (HandMouseAccessibilityService) -> Unit): Button = Button(this).apply {
            setText(label)
            minHeight = dp(48)
            setOnClickListener {
                hideKeyboard()
                val svc = HandMouseAccessibilityService.instance
                if (svc == null) tuneStatus.setText(R.string.fov_service_required) else action(svc)
            }
        }
        tuneTry1200 = tuneButton(R.string.fov_tune_try_1200) {
            it.requestDexTune(DexDisplayOverrides.Preset.SIZE_1200)
        }
        tuneRead = tuneButton(R.string.fov_tune_read) { it.requestDexTune(null) }
        tuneTry = tuneButton(R.string.fov_tune_try) {
            val preset = otherPresets.getOrNull(tuneChoice.selectedItemPosition)
            if (preset != null) it.requestDexTune(preset)
        }
        tuneKeep = tuneButton(R.string.fov_tune_keep) { it.keepDexTune() }
        tuneUndo = tuneButton(R.string.fov_tune_undo) { it.undoDexTune() }
        tuneKeep.contentDescription = getString(R.string.fov_tune_keep)
        tuneKeep.setText(R.string.fov_tune_keep_short)
        tuneUndo.contentDescription = getString(R.string.fov_tune_undo)
        tuneUndo.setText(R.string.fov_tune_undo_short)
        tuningSection.addView(tuneTry1200)
        tuningSection.addView(tuneChoice)
        // Manual profile selection only. Loading a preset never changes wm state; the existing
        // explicit timed DPI trial is still the only apply path.
        val dpiPrefs=getSharedPreferences("dex_anchor_placement",MODE_PRIVATE)
        val korean=resources.configuration.locales[0].language=="ko"
        fun tr(ko:String,en:String)=if(korean) ko else en
        var dpiProfile=AnchorQuickPolicy.Profile.FLAT
        var profileReadToken=0
        val profileStatus=TextView(this).apply {
            text=tr("DPI 프로필 (수동 선택 · 아직 불러오지 않음)","DPI profile (manual; not loaded)")
        }
        tuningSection.addView(profileStatus)
        val profileButtons=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL }
        val profileNames=listOf("2D","UW","SBS")
        fun selectDpiProfile(profile:AnchorQuickPolicy.Profile) {
            dpiProfile=profile
            val saved=AnchorQuickPolicy.dpiPreset(dpiPrefs.getString(AnchorQuickPolicy.dpiKey(profile),null))
            val choice=saved ?: DexDisplayOverrides.Preset.RESET_DPI
            tuneChoice.setSelection(otherPresets.indexOf(choice))
            profileStatus.text=profileNames[profile.ordinal]+": "+if(saved==null)
                tr("미저장 · 기본 복원 선택됨","not saved; reset selected")
                else getString(saved.labelRes)+tr(" · 불러오기만 함"," · loaded only")
        }
        AnchorQuickPolicy.Profile.entries.forEachIndexed { index,profile ->
            val button=Button(this).apply {
                text=profileNames[index]; minHeight=dp(48)
                setOnClickListener { profileReadToken++; selectDpiProfile(profile) }
            }
            configControls+=button
            profileButtons.addView(button,LinearLayout.LayoutParams(0,-2,1f))
        }
        tuningSection.addView(profileButtons)
        tuningSection.addView(Button(this).apply {
            text=tr("현재 하드웨어 모드 프로필 읽기","Read current hardware mode profile"); minHeight=dp(48)
            setOnClickListener {
                val token=++profileReadToken
                val service=HandMouseAccessibilityService.instance
                profileStatus.text=tr("하드웨어 모드 조회 중","Reading hardware mode")
                val started=service?.detectAuraProfile { profile ->
                    if(token==profileReadToken && !isFinishing && !isDestroyed) {
                        if(profile==null) profileStatus.text=tr("모드 확인 실패 · 자동 적용 없음","Mode unknown; nothing applied")
                        else selectDpiProfile(profile)
                    }
                }==true
                if(!started)profileStatus.text=tr("Aura 연결 또는 제어 상태 확인","Check Aura connection or busy state")
            }
            configControls+=this
        })
        tuningSection.addView(Button(this).apply {
            text=tr("선택 DPI 프로필에 저장","Save selected DPI to profile"); minHeight=dp(48)
            setOnClickListener {
                val preset=otherPresets.getOrNull(tuneChoice.selectedItemPosition)
                if(preset==null || preset.resolution) {
                    profileStatus.text=tr("DPI 항목만 저장할 수 있습니다.","Only DPI presets can be saved.")
                } else {
                    dpiPrefs.edit().putString(AnchorQuickPolicy.dpiKey(dpiProfile),preset.name).apply()
                    profileStatus.text=profileNames[dpiProfile.ordinal]+": "+getString(preset.labelRes)+
                        tr(" · 저장됨 (적용 아님)"," · saved, not applied")
                }
            }
            configControls+=this
        })
        tuningSection.addView(tuneTry)
        tuningSection.addView(tuneRead)
        tuneStatus = TextView(this).apply { setTextIsSelectable(true) }
        tuningSection.addView(tuneStatus)
        scroll = ScrollView(this).apply { addView(body) }
        showSection(savedInstanceState?.getBoolean(EXTRA_SHOW_TUNING) == true)
        trialStatus = TextView(this).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            // Countdown text is visible; don't make a screen reader announce every second.
        }
        trialActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(32, 45, 57))
            visibility = View.GONE
            addView(trialStatus)
            addView(LinearLayout(this@FovZoneSettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(tuneKeep, LinearLayout.LayoutParams(0, -2, 1f))
                addView(tuneUndo, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(trialActions, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        setContentView(root)
        root.requestApplyInsets()
        savedInstanceState?.getInt("scrollY")?.let { y -> scroll.post { scroll.scrollTo(0, y) } }
        refreshPreview()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        openRequestedSection(intent, initial = true)
        if (savedInstanceState?.getBoolean(EXTRA_SHOW_HELP) == true || intent.getBooleanExtra(EXTRA_SHOW_HELP, false)) {
            intent.removeExtra(EXTRA_SHOW_HELP)
            showZoneHelp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestedSection(intent)
        if (intent.getBooleanExtra(EXTRA_SHOW_HELP, false)) {
            intent.removeExtra(EXTRA_SHOW_HELP)
            showZoneHelp()
        }
    }

    private fun openRequestedSection(intent: Intent, initial: Boolean = false) {
        val tuning = intent.getBooleanExtra(EXTRA_SHOW_TUNING, false)
        intent.removeExtra(EXTRA_SHOW_TUNING)
        val anchors = intent.getBooleanExtra(EXTRA_SHOW_ANCHORS, false)
        intent.removeExtra(EXTRA_SHOW_ANCHORS)
        if (tuning || anchors || !initial) showSection(tuning && !anchors, refresh = tuning && !anchors)
        if (anchors) scroll.post { openAnchorDialog() }
    }

    private fun openAnchorDialog() {
        if (isFinishing || isDestroyed || anchorDialog?.isShowing == true) return
        val svc = HandMouseAccessibilityService.instance
        val token = ++anchorReadToken
        val accepted = svc?.readAnchorWorkspace { workspace ->
            if (token != anchorReadToken || isFinishing || isDestroyed) return@readAnchorWorkspace
            if (workspace == null) Toast.makeText(this,R.string.anchor_failed,Toast.LENGTH_LONG).show()
            else anchorDialog = AnchorPlacementDialog.show(this, workspace) { snapshot, action, result ->
                svc.requestAnchorPlacement(snapshot,action,result)
            }
        } ?: false
        if (!accepted) Toast.makeText(this,R.string.anchor_failed,Toast.LENGTH_LONG).show()
    }

    private fun showSection(tuning: Boolean, refresh: Boolean = false) {
        zoneSection.visibility = if (tuning) View.GONE else View.VISIBLE
        tuningSection.visibility = if (tuning) View.VISIBLE else View.GONE
        scroll.scrollTo(0, 0)
        if (refresh) scroll.post { if (tuneRead.isEnabled) tuneRead.performClick() }
    }

    private fun showZoneHelp() {
        if (helpDialog?.isShowing == true) return
        helpDialog = AlertDialog.Builder(this)
            .setTitle(R.string.zone_help_title)
            .setMessage(R.string.zone_help_body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_SHOW_HELP, helpDialog?.isShowing == true)
        outState.putInt("centerWidth", draft.centerWidth)
        outState.putInt("centerTop", draft.centerTop)
        outState.putInt("centerBottom", draft.centerBottom)
        outState.putInt("overlapPx", draft.overlapPx)
        outState.putBoolean(EXTRA_SHOW_TUNING, tuningSection.visibility == View.VISIBLE)
        outState.putInt("tunePreset", tuneChoice.selectedItemPosition)
        outState.putInt("scrollY", scroll.scrollY)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        FovZoneUiState.observe(stateListener)
        DexTuneUiState.observe(tuneListener)
        HandMouseAccessibilityService.instance?.showDexTuneRecovery()
    }

    override fun onStop() {
        anchorReadToken++
        anchorDialog?.dismiss()
        anchorDialog = null
        DexTuneUiState.remove(tuneListener)
        FovZoneUiState.remove(stateListener)
        super.onStop()
    }

    private fun changeCount(delta: Int) {
        requestedCount = (requestedCount + delta).coerceIn(1, 8)
        applyDraft()
    }

    private fun applyDraft() {
        val config = draft.copy(manualOverlap = true)
        val changed = config != FovZonePrefs.read(this) || requestedCount != FovZonePrefs.manualCount(this)
        if (!changed && FovZonePrefs.configured(this)) return
        draft = config
        FovZonePrefs.save(this, config, requestedCount)
        refreshPreview()
        val service = HandMouseAccessibilityService.instance
        if (service == null) status.setText(R.string.fov_service_required)
        else service.requestFovZones(false)
    }

    private fun refreshPreview() {
        if (!::tuneChoice.isInitialized || !::tuneTry1200.isInitialized) return
        val state = FovZoneUiState.value
        val free = !state.busy && !DexTuneUiState.value.busy && !DexTuneUiState.value.confirming
        configControls.forEach { it.isEnabled = free }
        countLess.isEnabled = free && requestedCount > 1
        countMore.isEnabled = free && requestedCount < 8
        restoreButton.isEnabled = free
        tuneRead.isEnabled = free
        tuneTry.isEnabled = free
        tuneTry1200.isEnabled = free
        tuneChoice.isEnabled = free
        val work = state.work ?: DexTasks.Bounds(0, 0, 1920, 1024)
        val layout = ManualZonePlan.layout(work, draft, requestedCount, state.minimum)
        countText.text = getString(R.string.fov_window_count, requestedCount)
        estimate.text = if (layout.slots.size < requestedCount)
            getString(R.string.zone_available_minimum, layout.slots.size, state.minimum.width, state.minimum.height)
        else ""
        estimate.visibility = if (estimate.text.isEmpty()) View.GONE else View.VISIBLE
        overlapText.text = getString(R.string.zone_overlap_pixels, draft.overlapPx)
        preview.contentDescription = getString(R.string.zone_preview_description)
        preview.show(work, draft, layout.slots)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun hideKeyboard() {
        currentFocus?.clearFocus()
        window.insetsController?.hide(WindowInsets.Type.ime())
    }
}
