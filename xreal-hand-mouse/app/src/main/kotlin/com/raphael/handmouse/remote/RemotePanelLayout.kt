package com.raphael.handmouse.remote

/** Pure upright-dp budget for a single handedness-selectable action rail. */
internal object RemotePanelLayout {
    const val RAIL_GAP_DP = 6
    private const val RAIL_DEFAULT_DP = 48
    private const val RAIL_MIN_DP = 36
    private const val PAD_MIN_DP = 172
    private const val PAD_MAX_DP = 368
    private const val SETTINGS_MAX_DP = 224
    private const val SETTINGS_MIN_DP = 120
    private const val PANEL_PADDING_DP = 16
    private const val EDGE_MARGIN_DP = 40
    private const val SETTINGS_GAP_DP = 8

    data class Widths(val rail: Int, val pad: Int, val settings: Int)

    fun railWidthDp(contentWidthDp: Int): Int =
        (contentWidthDp - PAD_MIN_DP - RAIL_GAP_DP).coerceIn(RAIL_MIN_DP, RAIL_DEFAULT_DP)

    fun landscape(usableWidthDp: Int, settingsOpen: Boolean): Widths {
        val inner = (usableWidthDp - PANEL_PADDING_DP - EDGE_MARGIN_DP).coerceAtLeast(1)
        val available = inner - if (settingsOpen) SETTINGS_GAP_DP else 0
        val rail = railWidthDp(available - if (settingsOpen) SETTINGS_MIN_DP else 0)
        val forContent = (available - rail - RAIL_GAP_DP).coerceAtLeast(1)
        if (!settingsOpen) return Widths(rail, forContent.coerceAtMost(PAD_MAX_DP), 0)
        val settings = (forContent - PAD_MIN_DP).coerceIn(1, SETTINGS_MAX_DP)
        return Widths(rail, (forContent - settings).coerceIn(1, PAD_MAX_DP), settings)
    }
}
