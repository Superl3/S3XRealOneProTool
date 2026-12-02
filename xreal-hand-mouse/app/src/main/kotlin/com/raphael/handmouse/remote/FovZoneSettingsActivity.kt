package com.raphael.handmouse.remote

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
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
    }

    private var helpDialog: AlertDialog? = null
    private lateinit var mode: Spinner
    private lateinit var width: EditText
    private lateinit var height: EditText
    private lateinit var overlap: EditText
    private lateinit var manual: CheckBox
    private lateinit var clipTop: CheckBox
    private lateinit var preview: View
    private lateinit var status: TextView
    private lateinit var estimate: TextView
    private lateinit var previewCount: Spinner
    private lateinit var applyButton: Button
    private lateinit var restoreButton: Button
    private lateinit var saveButton: Button
    private lateinit var scroll: ScrollView
    private lateinit var zoneSection: LinearLayout
    private lateinit var tuningSection: LinearLayout
    private val configControls = mutableListOf<View>()
    private var lastCount: Int? = null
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
            status.text = state.message
            val count = state.taskCount
            lastCount = count // report only; never replace the user's fixed zone count
            tuneListener(DexTuneUiState.value)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val v = FovZonePrefs.read(this)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        zoneSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tuningSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(zoneSection)
        body.addView(tuningSection)
        fun text(id: Int, size: Float = 14f) = TextView(this).apply { setText(id); textSize = size }
        zoneSection.addView(text(R.string.fov_title, 23f))
        zoneSection.addView(text(R.string.fov_remote_guide))
        zoneSection.addView(text(R.string.fov_layout_guide))
        zoneSection.addView(Button(this).apply {
            setText(R.string.zone_help_title)
            setOnClickListener { showZoneHelp() }
        })
        zoneSection.addView(Button(this).apply {
            setText(R.string.remote_action_display_settings)
            setOnClickListener { showSection(tuning = true, refresh = true) }
        })
        mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@FovZoneSettingsActivity, android.R.layout.simple_spinner_dropdown_item,
                resources.getStringArray(R.array.fov_mode_labels))
            setSelection(savedInstanceState?.getInt("mode", v.mode.ordinal) ?: v.mode.ordinal)
            contentDescription = getString(R.string.fov_mode_label)
            minimumHeight = dp(48)
        }
        configControls += mode
        zoneSection.addView(mode)
        fun number(labelId: Int, min: Int, max: Int, value: Int, key: String): EditText {
            val field = EditText(this).apply {
                id = View.generateViewId()
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(savedInstanceState?.getString(key) ?: value.toString())
                setSingleLine()
                setSelectAllOnFocus(true)
                minimumHeight = dp(48)
            }
            zoneSection.addView(text(labelId).apply { labelFor = field.id })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val bar = SeekBar(this).apply {
                this.max = max - min
                progress = ((field.text.toString().toIntOrNull() ?: value) - min).coerceIn(0, max - min)
                contentDescription = getString(labelId)
                minimumHeight = dp(48)
            }
            var updating = false
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser || updating) return
                    updating = true
                    field.setText((p + min).toString())
                    field.error = null
                    updating = false
                    refreshPreview()
                }
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) = Unit
            })
            field.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (updating) return
                    val n = s?.toString()?.toIntOrNull()
                    if (n != null && n in min..max) {
                        field.error = null
                        updating = true
                        bar.progress = n - min
                        updating = false
                    } else field.error = getString(R.string.fov_number_range, min, max)
                    refreshPreview()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
            configControls += field
            configControls += bar
            row.addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(field, LinearLayout.LayoutParams(dp(84), -2))
            zoneSection.addView(row)
            return field
        }
        width = number(R.string.fov_center_width, 20, 65, v.centerWidth, "width")
        height = number(R.string.fov_center_height, 25, 75, v.centerHeight, "height")
        overlap = number(R.string.fov_caption_overlap, 0, 120, v.overlapPx, "overlap")
        manual = CheckBox(this).apply {
            setText(R.string.fov_manual_overlap)
            isChecked = savedInstanceState?.getBoolean("manual", v.manualOverlap) ?: v.manualOverlap
            minimumHeight = dp(48)
            setOnCheckedChangeListener { _, _ -> refreshPreview() }
        }
        zoneSection.addView(manual)
        configControls += manual
        clipTop = CheckBox(this).apply {
            setText(R.string.fov_clip_top)
            isChecked = savedInstanceState?.getBoolean("clipTop", v.clipTopCaption) ?: v.clipTopCaption
            minimumHeight = dp(48)
            setOnCheckedChangeListener { _, _ -> refreshPreview() }
        }
        zoneSection.addView(clipTop)
        configControls += clipTop
        zoneSection.addView(text(R.string.fov_clip_guide))
        zoneSection.addView(text(R.string.fov_preview_count))
        previewCount = Spinner(this).apply {
            adapter = ArrayAdapter(this@FovZoneSettingsActivity, android.R.layout.simple_spinner_dropdown_item,
                (1..8).map { getString(R.string.fov_window_count, it) })
            setSelection(savedInstanceState?.getInt("previewCount", FovZonePrefs.manualCount(this@FovZoneSettingsActivity)-1)
                ?: (FovZonePrefs.manualCount(this@FovZoneSettingsActivity)-1))
            contentDescription = getString(R.string.fov_preview_count)
            minimumHeight = dp(48)
        }
        lastCount = savedInstanceState?.getInt("lastCount", -1)?.takeIf { it >= 0 }
        zoneSection.addView(previewCount)
        configControls += previewCount
        preview = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val cfg = config() ?: return
                canvas.drawColor(Color.BLACK)
                val state = FovZoneUiState.value
                val work = state.work ?: DexTasks.Bounds(0, 0, 1920, 1024)
                val layout = ManualZonePlan.layout(work, cfg, previewCount.selectedItemPosition + 1, state.minimum)
                val clear = FovZones.clearArea(work, cfg)
                val scale = minOf(this.width.toFloat() / work.width, this.height.toFloat() / work.height)
                canvas.save()
                canvas.translate((this.width - work.width * scale) / 2, (this.height - work.height * scale) / 2)
                canvas.translate(-work.left * scale, -work.top * scale)
                for ((index, slot) in layout.slots.withIndex()) {
                    val b = slot.content
                    p.color = Color.rgb(42, 76, 105)
                    canvas.drawRect(b.left * scale + 2, b.top * scale + 2, b.right * scale - 2, b.bottom * scale - 2, p)
                    // Manual moves use the exact slot, without negative or overlapping bounds.
                    p.color = Color.WHITE
                    p.textAlign = Paint.Align.CENTER
                    p.textSize = 12 * resources.displayMetrics.scaledDensity
                    canvas.drawText((index + 1).toString(), (b.left + b.right) * scale / 2, (b.top + b.bottom) * scale / 2, p)
                }
                p.color = Color.rgb(105, 204, 164)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f
                canvas.drawRect(clear.left * scale + 1, clear.top * scale + 1,
                    clear.right * scale - 1, clear.bottom * scale - 1, p)
                p.style = Paint.Style.FILL
                canvas.restore()
            }
        }
        zoneSection.addView(preview, LinearLayout.LayoutParams(-1, dp(190)))
        estimate = TextView(this)
        zoneSection.addView(estimate)
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        zoneSection.addView(status)
        val selectionListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { refreshPreview() }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        mode.onItemSelectedListener = selectionListener
        previewCount.onItemSelectedListener = selectionListener
        applyButton = Button(this).apply {
            setText(R.string.fov_apply)
            setOnClickListener {
                hideKeyboard()
                val cfg = config()
                if (cfg == null) { status.setText(R.string.fov_invalid_numbers); return@setOnClickListener }
                FovZonePrefs.save(this@FovZoneSettingsActivity, cfg, previewCount.selectedItemPosition+1)
                status.setText(R.string.zone_saved)
            }
        }
        zoneSection.addView(applyButton)
        restoreButton = Button(this).apply {
            setText(R.string.fov_restore_windows)
            setOnClickListener {
                val service = HandMouseAccessibilityService.instance
                if (service == null) FovZoneUiState.update {
                    it.copy(message = getString(R.string.fov_service_required), busy = false)
                } else service.requestFovZones(true)
            }
        }
        zoneSection.addView(restoreButton)
        tuningSection.addView(text(R.string.fov_tuning_title, 23f))
        tuningSection.addView(text(R.string.fov_tuning_guide))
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
        tuningSection.addView(tuneTry)
        tuningSection.addView(tuneRead)
        tuneStatus = TextView(this).apply { setTextIsSelectable(true) }
        tuningSection.addView(tuneStatus)
        saveButton = Button(this).apply {
            setText(R.string.fov_save_close)
            setOnClickListener {
                val cfg = config()
                if (cfg == null) status.setText(R.string.fov_invalid_numbers)
                else { FovZonePrefs.save(this@FovZoneSettingsActivity, cfg, previewCount.selectedItemPosition+1); finish() }
            }
        }
        zoneSection.addView(saveButton)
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
        if (tuning || !initial) showSection(tuning, refresh = tuning)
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
        outState.putInt("mode", mode.selectedItemPosition)
        outState.putString("width", width.text.toString())
        outState.putString("height", height.text.toString())
        outState.putString("overlap", overlap.text.toString())
        outState.putBoolean("manual", manual.isChecked)
        outState.putBoolean("clipTop", clipTop.isChecked)
        outState.putInt("previewCount", previewCount.selectedItemPosition)
        outState.putInt("lastCount", lastCount ?: -1)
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
        DexTuneUiState.remove(tuneListener)
        FovZoneUiState.remove(stateListener)
        super.onStop()
    }

    private fun config(): FovZones.Config? {
        if (!::width.isInitialized || !::height.isInitialized || !::overlap.isInitialized ||
            !::manual.isInitialized || !::clipTop.isInitialized) return null
        return FovZones.Config(
            FovZones.Mode.values().getOrNull(mode.selectedItemPosition) ?: return null,
            width.text.toString().toIntOrNull() ?: return null,
            height.text.toString().toIntOrNull() ?: return null,
            overlap.text.toString().toIntOrNull() ?: return null, manual.isChecked, clipTop.isChecked,
        ).takeIf { it.valid() }
    }

    private fun refreshPreview() {
        if (!::preview.isInitialized || !::estimate.isInitialized || !::previewCount.isInitialized) return
        val cfg = config()
        if (::saveButton.isInitialized) {
            val free = !FovZoneUiState.value.busy && !DexTuneUiState.value.busy && !DexTuneUiState.value.confirming
            configControls.forEach { it.isEnabled = free }
            applyButton.isEnabled = free && cfg != null
            saveButton.isEnabled = free && cfg != null
            restoreButton.isEnabled = free
            tuneRead.isEnabled = free
            tuneTry.isEnabled = free
            tuneTry1200.isEnabled = free
            tuneChoice.isEnabled = free
        }
        preview.invalidate()
        if (cfg == null) { estimate.setText(R.string.fov_invalid_numbers); return }
        val state = FovZoneUiState.value
        val work = state.work ?: DexTasks.Bounds(0, 0, 1920, 1024)
        val requestedCount = previewCount.selectedItemPosition + 1
        val layout = ManualZonePlan.layout(work, cfg, requestedCount, state.minimum)
        val lines = layout.slots.mapIndexed { index, s ->
            val b = s.content
            val ratio = String.format(java.util.Locale.US, "%.2f", s.ratio)
            getString(R.string.fov_slot_estimate, index + 1, b.width, b.height, ratio,
                getString(if (s.landscape) R.string.fov_landscape else R.string.fov_portrait))
        }
        val actualCount = state.taskCount?.let { getString(R.string.fov_last_count, it) }.orEmpty()
        val source = getString(if (state.work == null) R.string.fov_reference else R.string.fov_measured)
        val base = getString(R.string.fov_estimate_summary, source, work.width, work.height,
            state.minimum.width, state.minimum.height, layout.capacity, actualCount)
        val limit = if (layout.slots.size < requestedCount) {
            getString(R.string.fov_zone_count_limited, layout.slots.size, requestedCount) + "\n"
        } else ""
        estimate.text = base + limit + lines.joinToString("\n")
        preview.contentDescription = estimate.text
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun hideKeyboard() {
        currentFocus?.clearFocus()
        window.insetsController?.hide(WindowInsets.Type.ime())
    }
}
