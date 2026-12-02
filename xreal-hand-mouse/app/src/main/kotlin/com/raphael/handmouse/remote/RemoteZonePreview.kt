package com.raphael.handmouse.remote

import kotlin.math.roundToInt

/** Public UI-only values; no shell command or task handle escapes the controller. */
data class RemoteZonePreview(
    val target: String,
    val aspectRatio: Float,
    val cells: List<Cell>,
) {
    internal fun mapFrame(width: Int, height: Int): DexTasks.Bounds {
        val mapWidth = minOf(width, (height * aspectRatio).roundToInt())
        val mapHeight = minOf(height, (width / aspectRatio).roundToInt())
        val left = (width - mapWidth) / 2
        val top = (height - mapHeight) / 2
        return DexTasks.Bounds(left, top, left + mapWidth, top + mapHeight)
    }

    data class Cell(
        val key: String, val index: Int, val left: Float, val top: Float,
        val right: Float, val bottom: Float, val occupant: String?,
        val selected: Boolean, val enabled: Boolean,
    )
}
