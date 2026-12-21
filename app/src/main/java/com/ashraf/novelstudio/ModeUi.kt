package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Reading-mode identity shared by the dock capsule and the centre button.
 * Index 0 = Novel, 1 = Scan (WebToon scanning), 2 = Live (WebToon real-time).
 * One accent in every mode; selection changes apply immediately, with no animation.
 */
object ModeUi {
    val names = arrayOf("Novel", "Scan", "Live")

    fun start(i: Int): Int = UiTheme.accent
    fun end(i: Int): Int = UiTheme.accent
    fun mid(i: Int): Int = UiTheme.accent

    /** [c] with its alpha replaced by [a] (0..255). */
    fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    fun lerp(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * k).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
        )
    }
}

/** Draws the three mode glyphs (book / scan frame / broadcast) on a 24-unit grid. */
class ModeGlyphPainter {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    fun draw(c: Canvas, mode: Int, cx: Float, cy: Float, size: Float, color: Int) {
        val s = size / 24f
        c.save()
        c.translate(cx - size / 2f, cy - size / 2f)
        c.scale(s, s)
        stroke.color = color
        stroke.strokeWidth = 1.9f
        fill.color = color
        when (mode) {
            0 -> {
                path.reset()
                path.moveTo(12f, 6.5f)
                path.cubicTo(10f, 4.8f, 6.5f, 4.5f, 3.5f, 5.2f)
                path.lineTo(3.5f, 18.2f)
                path.cubicTo(6.5f, 17.5f, 10f, 17.8f, 12f, 19.5f)
                path.cubicTo(14f, 17.8f, 17.5f, 17.5f, 20.5f, 18.2f)
                path.lineTo(20.5f, 5.2f)
                path.cubicTo(17.5f, 4.5f, 14f, 4.8f, 12f, 6.5f)
                path.close()
                c.drawPath(path, stroke)
                c.drawLine(12f, 6.5f, 12f, 19.5f, stroke)
            }
            1 -> {
                path.reset()
                path.moveTo(4f, 9f); path.lineTo(4f, 4f); path.lineTo(9f, 4f)
                path.moveTo(15f, 4f); path.lineTo(20f, 4f); path.lineTo(20f, 9f)
                path.moveTo(4f, 15f); path.lineTo(4f, 20f); path.lineTo(9f, 20f)
                path.moveTo(15f, 20f); path.lineTo(20f, 20f); path.lineTo(20f, 15f)
                c.drawPath(path, stroke)
                c.drawLine(3f, 12f, 21f, 12f, stroke)
            }
            else -> {
                c.drawCircle(12f, 12f, 2.2f, fill)
                for (r in floatArrayOf(5.5f, 9.5f)) {
                    rect.set(12f - r, 12f - r, 12f + r, 12f + r)
                    c.drawArc(rect, -42f, 84f, false, stroke)
                    c.drawArc(rect, 138f, 84f, false, stroke)
                }
            }
        }
        c.restore()
    }
}

// ============================================================================ dock capsule
/** Three-way reading-mode switch: icons only, solid accent thumb that jumps instantly. */
class ModeCapsule(ctx: Context) : View(ctx) {
    var onSelect: ((Int) -> Unit)? = null

    private val dens = ctx.resources.displayMetrics.density
    private val glyph = ModeGlyphPainter()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = UiTheme.surface }
    private val trackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dens
        color = UiTheme.strokeSoft
    }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiTheme.accent }
    private val rect = RectF()
    private val pad = 3f * dens
    private var selected = 0

    init {
        isClickable = true
        isFocusable = true
        isHapticFeedbackEnabled = false
        contentDescription = "Reading mode: ${ModeUi.names[0]}"
    }

    /** Bounds of one icon slot in this view's own coordinates (used by the guided tour). */
    fun segmentBounds(i: Int): RectF {
        val segW = (width - 2f * pad) / 3f
        return RectF(pad + segW * i, pad, pad + segW * (i + 1), height - pad)
    }

    /** Returns true when the selection actually changed. [animate] is ignored: no animation. */
    fun setSelectedIndex(i: Int, animate: Boolean): Boolean {
        val target = i.coerceIn(0, 2)
        if (target == selected) return false
        selected = target
        contentDescription = "Reading mode: ${ModeUi.names[target]}"
        invalidate()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize((84f * dens).toInt(), widthMeasureSpec),
            resolveSize((38f * dens).toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, r, r, track)
        val half = trackStroke.strokeWidth / 2f
        rect.set(half, half, w - half, h - half)
        c.drawRoundRect(rect, r - half, r - half, trackStroke)

        val segW = (w - 2f * pad) / 3f
        val th = h - 2f * pad
        val left = pad + selected * segW
        rect.set(left, pad, left + segW, pad + th)
        c.drawRoundRect(rect, th / 2f, th / 2f, thumb)

        for (i in 0..2) {
            val cx = pad + segW * (i + 0.5f)
            glyph.draw(c, i, cx, h / 2f, 17f * dens, if (i == selected) UiTheme.onAccent else UiTheme.iconIdle)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val segW = (width - 2f * pad) / 3f
                val i = ((e.x - pad) / segW).toInt().coerceIn(0, 2)
                performClick()
                onSelect?.invoke(i)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * Kept for callers. Mode changes apply immediately with no centre-of-page
 * animation, so this overlay never shows anything.
 */
class ModeSwitchOverlay(ctx: Context) : View(ctx) {
    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        isHapticFeedbackEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun play(m: Int) {
        visibility = GONE
    }
}
