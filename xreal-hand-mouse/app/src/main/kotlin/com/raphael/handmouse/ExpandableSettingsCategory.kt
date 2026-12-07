package com.raphael.handmouse

import android.content.Context
import android.util.AttributeSet
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder

/**
 * An inline, independently expandable preference category. Keep the original PreferenceGroup
 * so findPreference(), dependency handling and the real widgets keep their existing behavior.
 */
class ExpandableSettingsCategory(context: Context, attrs: AttributeSet?) :
    PreferenceCategory(context, attrs) {
    private val disclosure = SettingsSectionDisclosure<Preference>()
    val sectionExpanded: Boolean get() = disclosure.expanded

    init {
        layoutResource = R.layout.preference_expandable_section
        isPersistent = false
    }

    fun setSectionExpanded(expanded: Boolean) {
        if (sectionExpanded == expanded) return
        val children = (0 until preferenceCount).associate { index ->
            val child = getPreference(index)
            child to child.isVisible
        }
        disclosure.change(expanded, children).forEach { (child, visible) ->
            child.isVisible = visible
        }
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = holder.itemView
        val label = holder.findViewById(android.R.id.title) as TextView
        val chevron = holder.findViewById(R.id.settingsSectionChevron) as ImageView
        val subtitle = holder.findViewById(R.id.settingsSectionSubtitle) as TextView
        val icon = holder.findViewById(R.id.settingsSectionIcon) as ImageView
        val detail = when (key) {
            "section_hand" -> R.string.section_hint_hand
            "section_gestures" -> R.string.section_hint_gestures
            "section_recorder" -> R.string.section_hint_recorder
            "section_buttons" -> R.string.section_hint_buttons
            "display_settings" -> R.string.section_hint_display
            "section_background" -> R.string.section_hint_background
            "section_remote" -> R.string.section_hint_remote
            "section_audio" -> R.string.section_hint_audio
            else -> R.string.section_hint_advanced
        }
        subtitle.setText(detail)
        icon.setImageResource(when (key) {
            "section_hand", "section_gestures" -> R.drawable.ic_remote_air
            "section_recorder" -> R.drawable.ic_home_record
            "display_settings" -> R.drawable.ic_home_glasses
            "section_remote" -> R.drawable.ic_remote_zone
            "section_background" -> R.drawable.ic_home_link
            else -> R.drawable.ic_settings
        })
        subtitle.isEnabled = true
        icon.isEnabled = true
        // PreferenceCategory itself is disabled/nonselectable by design. Enable ONLY
        // its disclosure view, not the actual category or any dependent preference.
        row.isEnabled = true
        label.isEnabled = true
        chevron.isEnabled = true
        row.isFocusable = true
        row.isClickable = true
        row.isAccessibilityHeading = true
        row.contentDescription = title
        row.stateDescription = context.getString(if (sectionExpanded)
            R.string.settings_section_expanded else R.string.settings_section_collapsed)
        chevron.rotation = if (sectionExpanded) 180f else 0f
        row.isActivated = sectionExpanded
        row.setOnClickListener { setSectionExpanded(!sectionExpanded) }
    }
}
