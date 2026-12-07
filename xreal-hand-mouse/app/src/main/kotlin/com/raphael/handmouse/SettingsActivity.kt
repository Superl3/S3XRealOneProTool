package com.raphael.handmouse

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import androidx.appcompat.app.AppCompatActivity
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.widget.Toast
import rikka.shizuku.Shizuku
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import com.raphael.handmouse.service.HandMouseAccessibilityService
import com.raphael.handmouse.service.DimTileService
import com.raphael.handmouse.util.KEY_DIM_AUTO
import com.raphael.handmouse.util.KEY_BTN_PHOTO
import com.raphael.handmouse.util.KEY_BTN_RECORD
import com.raphael.handmouse.util.KEY_BTN_TRACKING
import com.raphael.handmouse.util.KEY_DATASET_LABEL
import com.raphael.handmouse.util.KEY_DIM_START_LUX
import com.raphael.handmouse.util.KEY_ENHANCE_DELETE_ORIGINAL
import com.raphael.handmouse.util.KEY_HEAD_CALIBRATION
import com.raphael.handmouse.util.KEY_HEAD_COMP
import com.raphael.handmouse.util.KEY_REC_GYRO_LOG
import com.raphael.handmouse.util.Prefs
import com.raphael.handmouse.util.PREFS_FILE_NAME

/**
 * Eye Tools fork settings (hand mouse tuning, gesture set, recorder, background). Writes to the
 * same SharedPreferences file as [com.raphael.handmouse.util.Prefs]; the services listen for
 * changes and apply them live (no restart needed).
 */
class SettingsActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_DIM_ONLY = "com.raphael.handmouse.DIM_ONLY"
        fun dimmingIntent(context: Context) =
            Intent(context, SettingsActivity::class.java).putExtra(EXTRA_DIM_ONLY, true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        if (intent.getBooleanExtra(EXTRA_DIM_ONLY, false)) {
            findViewById<TextView>(R.id.settingsTitle).setText(R.string.settings_dimming_title)
        }
        findViewById<View>(R.id.settingsBack).setOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settingsContainer, SettingsFragment())
                .commit()
        }
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        private val buttonKeys = listOf(KEY_BTN_RECORD, KEY_BTN_PHOTO, KEY_BTN_TRACKING)
        private val expandedSectionsKey = "eye.settings.expanded_sections"
        private val managerPackage = "moe.shizuku.privileged.api"
        private val shizukuRequestCode = 0x5348
        private var shizukuPending = false
        private val binderReceived = Shizuku.OnBinderReceivedListener { refreshShizuku() }
        private val binderDead = Shizuku.OnBinderDeadListener {
            shizukuPending = false
            refreshShizuku()
        }
        private val permissionResult = Shizuku.OnRequestPermissionResultListener { request, _ ->
            if (request == shizukuRequestCode) {
                shizukuPending = false
                refreshShizuku()
            }
        }
        private fun shizukuCard() = findPreference<ShizukuSetupPreference>("shizuku_setup")
        private fun installed() = runCatching {
            requireContext().packageManager.getApplicationInfo(managerPackage, 0)
            true
        }.getOrDefault(false)
        private fun shizukuState(manager: Boolean): ShizukuSetupState = runCatching {
            if (!Shizuku.pingBinder()) ShizukuSetupPolicy.classify(manager,false,false,false,false)
            else if (Shizuku.isPreV11()) ShizukuSetupState.UNSUPPORTED
            else {
                val granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                ShizukuSetupPolicy.classify(manager,true,true,granted,
                    !granted && Shizuku.shouldShowRequestPermissionRationale())
            }
        }.getOrDefault(ShizukuSetupState.UNKNOWN)
        private fun refreshShizuku() {
            if (!isAdded) return
            val card = shizukuCard() ?: return
            val manager = installed()
            card.update(shizukuState(manager),manager,shizukuPending)
        }
        private fun openShizuku() {
            val ctx = context ?: return
            if (!installed()) {
                androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setTitle(R.string.shizuku_setup_title)
                    .setMessage(R.string.shizuku_install_guide)
                    .setPositiveButton(R.string.shizuku_official_site) { _,_ ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))) }
                            .onFailure { Toast.makeText(ctx,R.string.shizuku_action_failed,Toast.LENGTH_SHORT).show() }
                    }.setNegativeButton(android.R.string.cancel,null).show()
                return
            }
            val intent = ctx.packageManager.getLaunchIntentForPackage(managerPackage)
                ?: Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$managerPackage"))
            runCatching { startActivity(intent) }.onFailure {
                Toast.makeText(ctx,R.string.shizuku_action_failed,Toast.LENGTH_SHORT).show()
            }
        }
        private fun shizukuAction() {
            if (shizukuPending || !isAdded) return
            when (ShizukuSetupPolicy.action(shizukuState(installed()))) {
                ShizukuSetupAction.OPEN_MANAGER -> openShizuku()
                ShizukuSetupAction.REFRESH -> refreshShizuku()
                ShizukuSetupAction.REQUEST_PERMISSION -> {
                    // Explicit user action only; never auto-grant or start privileged services.
                    shizukuPending = true
                    refreshShizuku()
                    runCatching { Shizuku.requestPermission(shizukuRequestCode) }.onFailure {
                        shizukuPending = false
                        refreshShizuku()
                        context?.let { Toast.makeText(it,R.string.shizuku_action_failed,Toast.LENGTH_SHORT).show() }
                    }
                }
            }
        }
        override fun onStart() {
            super.onStart()
            if (shizukuCard() != null) {
                Shizuku.addBinderReceivedListenerSticky(binderReceived)
                Shizuku.addBinderDeadListener(binderDead)
                Shizuku.addRequestPermissionResultListener(permissionResult)
                refreshShizuku()
            }
        }
        override fun onStop() {
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
            Shizuku.removeRequestPermissionResultListener(permissionResult)
            shizukuPending = false
            super.onStop()
        }

        private fun sections(group: PreferenceGroup): List<ExpandableSettingsCategory> = buildList {
            for (i in 0 until group.preferenceCount) {
                val child = group.getPreference(i)
                if (child is ExpandableSettingsCategory) add(child)
                if (child is PreferenceGroup) addAll(sections(child))
            }
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)
            outState.putStringArrayList(expandedSectionsKey, ArrayList(
                sections(preferenceScreen).filter { it.sectionExpanded }.mapNotNull { it.key }
            ))
        }
        private var sensorManager: SensorManager? = null
        private val ambientLightListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                findPreference<Preference>(KEY_DIM_START_LUX)?.summary =
                    getString(R.string.pref_dim_start_lux_current, event.values[0])
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in buttonKeys) refreshButtonSummaries()
            if (key == KEY_HEAD_CALIBRATION) refreshHeadCompSummary()
            if (key == KEY_DIM_AUTO) context?.let { DimTileService.refresh(it) }
        }

        /** Static descriptions move into a tooltip (long-press / hover) and the summary line is
         * hidden. Summaries that show a value or live state (SimpleSummaryProvider, the button
         * assignments, ambient light, head calibration, dataset label) or warn about deleting
         * data (enhance-delete-original) or cost storage (gyro log, ~110 MB/h; also too long for
         * a tooltip, which the system cuts at three lines) stay visible. */
        private val summaryAlwaysVisibleKeys = buttonKeys + listOf(
            KEY_DIM_START_LUX, KEY_HEAD_COMP, KEY_DATASET_LABEL, KEY_ENHANCE_DELETE_ORIGINAL, KEY_REC_GYRO_LOG,
            "remote_overlay_permission",
        )

        @SuppressLint("RestrictedApi")
        override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> =
            object : PreferenceGroupAdapter(preferenceScreen) {
                // Keep original widths for recycled holders. Values must not retain their weak keys.
                private val originalInfoWidths = java.util.WeakHashMap<View, android.widget.LinearLayout.LayoutParams>()

                override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                    val row=holder.itemView as? android.widget.LinearLayout
                    // Undo our previous bind before AndroidX restores summary visibility and values.
                    row?.findViewWithTag<View>("eye_pref_info")?.let { old ->
                        (old.parent as? android.view.ViewGroup)?.removeView(old)
                    }
                    if(row!=null) for(i in 0 until row.childCount) {
                        val child=row.getChildAt(i)
                        originalInfoWidths.remove(child)?.let { child.layoutParams=it }
                    }
                    super.onBindViewHolder(holder, position)
                    val pref = getItem(position)
                    val tip = pref?.takeIf { it !is ExpandableSettingsCategory && it !is ShizukuSetupPreference && it.summaryProvider == null && it.key !in summaryAlwaysVisibleKeys }
                        ?.summary?.takeIf { it.isNotEmpty() }
                    TooltipCompat.setTooltipText(holder.itemView, tip)
                    // Only standard horizontal rows get a separate information action. Never
                    // replace the switch, seekbar, list selector or original row click listener.
                    if(row!=null && row.orientation==android.widget.LinearLayout.HORIZONTAL) {
                        if(tip!=null) {
                            // AndroidX seekbar rows use a MATCH_PARENT content child. Appending
                            // a fixed-width button without reserving width clipped it on a real
                            // 1080px/510dpi S25 Edge (only 51 of 153px remained visible).
                            val children=(0 until row.childCount).map { row.getChildAt(it) }
                                .filter { it.visibility!=View.GONE }
                            val params=children.map { it.layoutParams as? android.widget.LinearLayout.LayoutParams }
                            if(params.any { it==null }) return
                            val plan=PreferenceInfoRowWidth.plan(params.map {
                                val p=requireNotNull(it)
                                PreferenceInfoRowWidth.Child(p.width,p.weight)
                            })
                            if(plan==null) return // Unfamiliar row: preserve visible summary.
                            if(plan>=0) {
                                val child=children[plan]
                                val original=child.layoutParams as android.widget.LinearLayout.LayoutParams
                                originalInfoWidths[child]=original
                                child.layoutParams=android.widget.LinearLayout.LayoutParams(original).apply {
                                    width=0
                                    if(weight<=0f) weight=1f
                                }
                            }
                            val size=(48*row.resources.displayMetrics.density+.5f).toInt()
                            val pad=(12*row.resources.displayMetrics.density+.5f).toInt()
                            val info=android.widget.ImageButton(row.context).apply {
                                tag="eye_pref_info"
                                setImageResource(R.drawable.ic_info)
                                imageTintList=android.content.res.ColorStateList.valueOf(
                                    androidx.core.content.ContextCompat.getColor(context,R.color.hm_text_secondary))
                                scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                                setPadding(pad,pad,pad,pad)
                                setBackgroundResource(android.R.color.transparent)
                                contentDescription=getString(R.string.cd_show_description)+": "+pref?.title?.toString().orEmpty()
                                isFocusable=true
                                isEnabled=true
                                setOnClickListener {
                                    androidx.appcompat.app.AlertDialog.Builder(row.context)
                                        .setTitle(pref?.title).setMessage(tip)
                                        .setPositiveButton(android.R.string.ok,null).show()
                                }
                            }
                            row.addView(info,android.widget.LinearLayout.LayoutParams(size,size).apply {
                                gravity=android.view.Gravity.CENTER_VERTICAL
                            })
                            holder.findViewById(android.R.id.summary)?.visibility=View.GONE
                        }
                    }
                    // For other row layouts, leave the original summary visible.
                }
            }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = PREFS_FILE_NAME
            setPreferencesFromResource(R.xml.preferences, rootKey)
            // These two are documentation-only rows. The title is also an explicit info action.
            for(key in listOf("dim_window_readability_note","remote_action_guide")) {
                findPreference<Preference>(key)?.setOnPreferenceClickListener { pref ->
                    androidx.appcompat.app.AlertDialog.Builder(requireContext())
                        .setTitle(pref.title).setMessage(pref.summary)
                        .setPositiveButton(android.R.string.ok,null).show()
                    true
                }
            }
            // Reuse the original display preferences, including live lux readings and dependency
            // rules; the dimming shortcut shows only that category, not a duplicate settings store.
            if (requireActivity().intent.getBooleanExtra(EXTRA_DIM_ONLY, false)) {
                val screen = preferenceScreen
                for (i in screen.preferenceCount - 1 downTo 0) {
                    val pref = screen.getPreference(i)
                    if (pref.key != "display_settings") screen.removePreference(pref)
                }
            }
            // All general sections start closed. The dedicated dimming shortcut remains
            // expanded so that it still opens directly to its controls. These are view-only
            // choices: never write disclosure state to the production SharedPreferences.
            val expanded = savedInstanceState?.getStringArrayList(expandedSectionsKey)?.toSet()
                ?: if (requireActivity().intent.getBooleanExtra(EXTRA_DIM_ONLY, false))
                    setOf("display_settings") else emptySet()
            sections(preferenceScreen).forEach { it.setSectionExpanded(it.key in expanded) }
            shizukuCard()?.apply {
                primaryAction = { shizukuAction() }
                managerAction = { openShizuku() }
            }
            refreshShizuku()
            // Button assignment: tap → the next button press anywhere is captured by the
            // accessibility service (it is the only component that sees key events system-wide).
            for (key in buttonKeys) {
                findPreference<Preference>(key)?.setOnPreferenceClickListener { pref ->
                    if (HandMouseAccessibilityService.instance == null) {
                        pref.summary = getString(R.string.pref_btn_need_a11y)
                    } else {
                        HandMouseAccessibilityService.startLearning(key)
                        pref.summary = getString(R.string.pref_btn_press_now)
                        // back to the real value if nothing was pressed in time
                        listView?.postDelayed({ refreshButtonSummaries() }, HandMouseAccessibilityService.LEARN_TIMEOUT_MS + 200)
                    }
                    true
                }
            }
            findPreference<Preference>("aura_network_camera")?.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), com.raphael.handmouse.capture.AuraNetworkCameraActivity::class.java))
                true
            }
            findPreference<Preference>("remote_overlay_permission")?.setOnPreferenceClickListener {
                val ctx = requireContext()
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))
                runCatching { startActivity(intent) }.onFailure {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
                true
            }
            findPreference<Preference>("add_tiles")?.setOnPreferenceClickListener {
                requestAddTiles()
                true
            }
            findPreference<Preference>("btn_clear")?.setOnPreferenceClickListener {
                preferenceManager.sharedPreferences?.edit()?.apply { buttonKeys.forEach { remove(it) } }?.apply()
                refreshButtonSummaries()
                true
            }
        }

        override fun onResume() {
            super.onResume()
            shizukuPending = false
            refreshShizuku()
            preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(listener)
            refreshButtonSummaries()
            refreshHeadCompSummary()
            findPreference<Preference>("remote_overlay_permission")?.summary =
                getString(if (Settings.canDrawOverlays(requireContext())) R.string.remote_overlay_permission_granted
                    else R.string.remote_overlay_permission_needed)
            sensorManager = requireContext().getSystemService(SensorManager::class.java)
            val light = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
            if (light == null || sensorManager?.registerListener(
                    ambientLightListener, light, SensorManager.SENSOR_DELAY_NORMAL,
                ) != true
            ) {
                findPreference<Preference>(KEY_DIM_START_LUX)?.summary =
                    getString(R.string.pref_dim_start_lux_unavailable)
            }
        }

        override fun onPause() {
            super.onPause()
            preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(listener)
            sensorManager?.unregisterListener(ambientLightListener)
            sensorManager = null
        }

        /** Asks the system to add the Eye record / photo tiles to the quick panel (one system
         * dialog per tile, the second after the first is answered). */
        private fun requestAddTiles() {
            val ctx = requireContext()
            val sbm = ctx.getSystemService(android.app.StatusBarManager::class.java) ?: return
            val tiles = listOf(
                Triple(com.raphael.handmouse.service.RecordTileService::class.java, R.string.tile_record, android.R.drawable.presence_video_online),
                Triple(com.raphael.handmouse.service.PhotoTileService::class.java, R.string.tile_photo, android.R.drawable.ic_menu_camera),
            )
            fun ask(i: Int) {
                val (cls, label, icon) = tiles.getOrNull(i) ?: return
                sbm.requestAddTileService(
                    android.content.ComponentName(ctx, cls),
                    getString(label),
                    android.graphics.drawable.Icon.createWithResource(ctx, icon),
                    ctx.mainExecutor,
                ) { ask(i + 1) }
            }
            ask(0)
        }

        /** The head-motion compensation's description plus the stored calibration (the enhancer writes it). */
        private fun refreshHeadCompSummary() {
            val cal = Prefs(requireContext()).headCalibration
            val status = if (cal == null) getString(R.string.pref_head_comp_status_none)
            else getString(R.string.pref_head_comp_status, cal.latencyMs, cal.r2, cal.frames)
            findPreference<Preference>(KEY_HEAD_COMP)?.summary = getString(R.string.pref_head_comp_sum) + "\n" + status
        }

        private fun refreshButtonSummaries() {
            val sp = preferenceManager.sharedPreferences ?: return
            for (key in buttonKeys) {
                val code = sp.getInt(key, 0)
                findPreference<Preference>(key)?.summary =
                    if (code == 0) getString(R.string.pref_btn_none)
                    else KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
            }
        }
    }
}
