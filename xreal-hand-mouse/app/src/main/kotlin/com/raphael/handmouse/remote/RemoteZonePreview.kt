package com.raphael.handmouse.remote

/** Public UI-only values; no shell command or task handle escapes the controller. */
data class RemoteZonePreview(
    val target: String,
    val cells: List<Cell>,
) {
    data class Cell(
        val key: String, val index: Int, val left: Float, val top: Float,
        val right: Float, val bottom: Float, val occupant: String?,
        val selected: Boolean, val enabled: Boolean,
    )
}
