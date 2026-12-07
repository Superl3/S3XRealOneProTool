package com.raphael.handmouse

/**
 * Presentation-only section state. Save direct child visibility on collapse and restore it
 * on expand. A nested section is a direct child, but its own descendants remain independent.
 * Neither dependency flags nor saved preference values are changed.
 */
internal class SettingsSectionDisclosure<T> {
    var expanded: Boolean = true
        private set
    private var restoreVisibility: Map<T, Boolean> = emptyMap()

    fun change(target: Boolean, children: Map<T, Boolean>): Map<T, Boolean> {
        if (target == expanded) return emptyMap()
        val result = if (target) {
            children.mapValues { (child, visible) -> restoreVisibility[child] ?: visible }
                .also { restoreVisibility = emptyMap() }
        } else {
            restoreVisibility = children.toMap()
            children.mapValues { false }
        }
        expanded = target
        return result
    }
}
