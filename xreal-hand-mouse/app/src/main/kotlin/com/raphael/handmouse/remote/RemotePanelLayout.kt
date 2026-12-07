package com.raphael.handmouse.remote

/** Pure upright-dp budget for a single handedness-selectable action rail. */
internal object RemotePanelLayout {
    const val RAIL_GAP_DP = 6
    const val EDITOR_ROW_DP = 48

    /** Extra room only for the window menu; compact rotated screens scroll as a fallback. */
    fun editorHeightDp(usableHeightDp:Int):Int =
        (usableHeightDp - PANEL_PADDING_DP - 8).coerceIn(1,320)

    fun speedStep(value:Float,delta:Int,min:Float,max:Float):Float {
        require(delta==1 || delta==-1)
        require(value.isFinite() && min.isFinite() && max.isFinite() && min<=max)
        return (kotlin.math.round(value*20+delta)/20).coerceIn(min,max)
    }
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
    data class Heights(val pad: Int, val settings: Int)

    /** A scrollable sheet must leave the touchpad and its three controls reachable. */
    fun portrait(usableHeightDp: Int, settingsOpen: Boolean): Heights {
        val inner = (usableHeightDp - PANEL_PADDING_DP - 8).coerceAtLeast(1)
        val settings = if (settingsOpen) minOf(320, inner / 2,
            (inner - 240 - SETTINGS_GAP_DP).coerceAtLeast(0)) else 0
        val gap = if (settings > 0) SETTINGS_GAP_DP else 0
        return Heights(minOf(288, (inner - settings - gap).coerceAtLeast(1)), settings)
    }

    fun landscapeHeightDp(usableHeightDp: Int): Int =
        (usableHeightDp - PANEL_PADDING_DP - 8).coerceIn(1, 284)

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
