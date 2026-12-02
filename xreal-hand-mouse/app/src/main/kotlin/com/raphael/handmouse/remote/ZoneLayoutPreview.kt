package com.raphael.handmouse.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

/** Touch editor for the same slot geometry used by the DeX picker and arranger. */
internal class ZoneLayoutPreview(
    context: Context,
    private val changed: (FovZones.Config, Boolean) -> Unit,
) : View(context) {
    private enum class Handle { LEFT, RIGHT, TOP, BOTTOM }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val screen = RectF()
    private var work = DexTasks.Bounds(0, 0, 1920, 1024)
    private var config = FovZones.Config()
    private var slots = emptyList<FovZones.Slot>()
    private var handle: Handle? = null
    private var downX = 0f
    private var downY = 0f
    private var start: FovZones.Config? = null
    private var dragged = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density

    fun show(work: DexTasks.Bounds, config: FovZones.Config, slots: List<FovZones.Slot>) {
        this.work = work
        this.config = config
        this.slots = slots
        invalidate()
    }

    private fun x(px: Int) = screen.left + screen.width() * (px - work.left) / work.width
    private fun y(px: Int) = screen.top + screen.height() * (px - work.top) / work.height
    private fun rect(bounds: DexTasks.Bounds) = RectF(x(bounds.left), y(bounds.top), x(bounds.right), y(bounds.bottom))
    private fun center() = rect(FovZones.clearArea(work, config))
    private fun gripY(top: Boolean, center: RectF) =
        if (top) minOf(center.top, center.centerY() - 15 * density).coerceAtLeast(screen.top + 16 * density)
        else maxOf(center.bottom, center.centerY() + 15 * density).coerceAtMost(screen.bottom - 16 * density)

    override fun onDraw(canvas: Canvas) {
        val margin = 8 * density
        val scale = minOf((width - 2 * margin) / work.width, (height - 2 * margin) / work.height)
        if (scale <= 0) return
        val w = work.width * scale
        val h = work.height * scale
        screen.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        paint.color = Color.rgb(19, 24, 32)
        canvas.drawRoundRect(screen, 9 * density, 9 * density, paint)
        val center = center()
        paint.color = Color.rgb(25, 52, 50)
        canvas.drawRect(center, paint)
        for ((index, slot) in slots.withIndex()) {
            val bounds = rect(slot.content).apply { inset(density, density) }
            paint.color = if (slot.column == 1) Color.rgb(40, 116, 102) else Color.rgb(46, 86, 129)
            canvas.drawRoundRect(bounds, 5 * density, 5 * density, paint)
            if (config.overlapPx > 0 && slots.any { it.column == slot.column && it.content.bottom == slot.content.top }) {
                paint.color = Color.rgb(244, 171, 85)
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + 3 * density, paint)
            }
            label(canvas, (index + 1).toString(), bounds.centerX(), bounds.centerY(), 14f)
        }
        val (top, bottom) = config.centerBands()
        grip(canvas, center.left, center.centerY(), "↔")
        grip(canvas, center.right, center.centerY(), "↔")
        grip(canvas, center.centerX(), gripY(true, center), if (top == 0) "+" else "↕")
        grip(canvas, center.centerX(), gripY(false, center), if (bottom == 0) "+" else "↕")
    }

    private fun grip(canvas: Canvas, x: Float, y: Float, glyph: String) {
        paint.color = Color.rgb(26, 40, 53)
        canvas.drawCircle(x, y, 12 * density, paint)
        label(canvas, glyph, x, y, 16f)
    }

    private fun label(canvas: Canvas, text: String, x: Float, y: Float, size: Float) {
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size * density
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || screen.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val center = center()
                val x = event.x
                val y = event.y
                if (!screen.contains(x, y)) return false
                val hit = 24 * density
                val topDistance = abs(y - gripY(true, center))
                val bottomDistance = abs(y - gripY(false, center))
                handle = when {
                    abs(x - center.centerX()) < hit && minOf(topDistance, bottomDistance) < hit ->
                        if (topDistance <= bottomDistance) Handle.TOP else Handle.BOTTOM
                    abs(x - center.left) < hit -> Handle.LEFT
                    abs(x - center.right) < hit -> Handle.RIGHT
                    x in center.left..center.right -> if (y < screen.centerY()) Handle.TOP else Handle.BOTTOM
                    else -> return false
                }
                downX = x
                downY = y
                start = config
                dragged = false
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val drag = handle ?: return false
                val original = start ?: return false
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragged && abs(dx) <= slop && abs(dy) <= slop) return true
                dragged = true
                val next = when (drag) {
                    Handle.LEFT, Handle.RIGHT -> {
                        val sign = if (drag == Handle.LEFT) -1 else 1
                        val width = original.centerWidth + (200 * dx / screen.width() * sign).roundToInt()
                        original.copy(centerWidth = width.coerceIn(20, 65))
                    }
                    Handle.TOP, Handle.BOTTOM -> {
                        val (top, bottom) = original.centerBands()
                        val height = if (drag == Handle.TOP) top + 100 * dy / screen.height()
                        else bottom - 100 * dy / screen.height()
                        if (top > 0 && bottom > 0) {
                            val symmetric = height.roundToInt().coerceIn(1, 46)
                            original.copy(centerTop = symmetric, centerBottom = symmetric)
                        } else setBand(original, drag, height.roundToInt().coerceAtLeast(1))
                    }
                }
                changed(next, false)
            }
            MotionEvent.ACTION_UP -> {
                val drag = handle ?: return false
                val original = start ?: return false
                if (dragged) changed(config, true)
                else if (drag == Handle.TOP || drag == Handle.BOTTOM) {
                    val (top, bottom) = original.centerBands()
                    val current = if (drag == Handle.TOP) top else bottom
                    val opposite = if (drag == Handle.TOP) bottom else top
                    val next = when {
                        current != 0 -> setBand(original, drag, 0)
                        opposite != 0 -> original.copy(centerTop = minOf(opposite, 46), centerBottom = minOf(opposite, 46))
                        else -> setBand(original, drag, 46)
                    }
                    changed(next, true)
                    performClick()
                }
                endGesture()
            }
            MotionEvent.ACTION_CANCEL -> {
                start?.let { changed(it, false) }
                endGesture()
            }
        }
        return true
    }

    private fun setBand(original: FovZones.Config, handle: Handle, value: Int): FovZones.Config {
        val (top, bottom) = original.centerBands()
        return if (handle == Handle.TOP)
            original.copy(centerTop = value.coerceIn(0, minOf(60, 92 - bottom)), centerBottom = bottom)
        else original.copy(centerTop = top, centerBottom = value.coerceIn(0, minOf(60, 92 - top)))
    }

    private fun endGesture() {
        handle = null
        start = null
        parent.requestDisallowInterceptTouchEvent(false)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
