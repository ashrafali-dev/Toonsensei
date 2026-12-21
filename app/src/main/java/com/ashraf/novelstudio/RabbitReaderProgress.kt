package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Thin static progress line (solid accent on a faint track). Kept under its old
 * name for callers; the value is drawn immediately, with no animation.
 */
class RabbitReaderProgress(context: Context) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiTheme.accent }

    var progress: Int = 0
        set(v) {
            val t = v.coerceIn(0, 100)
            if (t == field) return
            field = t
            invalidate()
        }

    /** Kept for callers; a static line has no running state. */
    var running: Boolean = false

    fun holdMs(): Long = 0L

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        c.drawRoundRect(0f, 0f, w, h, r, r, track)
        val fw = w * progress / 100f
        if (fw > 0f) c.drawRoundRect(0f, 0f, maxOf(fw, h), h, r, r, fill)
    }
}
