package com.ashraf.novelstudio

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ScrollView

/**
 * Novel Studio design system: neutral Material 3 dark surfaces with one restrained
 * light-blue accent. No gradients, no glow, and no animation anywhere: every state
 * change is applied immediately.
 */
object UiTheme {
    // Material 3 dark neutral surfaces.
    val bg = 0xFF111318.toInt()
    val sheet = 0xFF1B1E24.toInt()
    val surface = 0xFF1E2128.toInt()
    val surfaceHigh = 0xFF262A32.toInt()
    val text = 0xFFE3E6EB.toInt()
    val dim = 0xFF9AA0A6.toInt()
    val faint = 0xFF80868B.toInt()
    val iconIdle = 0xFFC4C7C5.toInt()
    // One accent only. accentA/accentB stay as names for existing callers but are
    // the same solid colour, so nothing can render as a gradient.
    val accent = 0xFF8AB4F8.toInt()
    val accentA = accent
    val accentB = accent
    val onAccent = 0xFF0B1A33.toInt()
    val ok = 0xFF81C995.toInt()
    val danger = 0xFFF28B82.toInt()
    const val stroke = 0x2EFFFFFF
    const val strokeSoft = 0x1AFFFFFF
}

internal fun Context.dpi(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
internal fun Context.dpf(v: Number): Float = v.toFloat() * resources.displayMetrics.density

// ============================================================================ icons

enum class Ic {
    BACK, FORWARD, RELOAD, HOME, GRID, DOTS, PLUS, CLOSE, SHARE, SEARCH, BOLT, BOOKMARK, BOOK,
    CHAT, SPLIT, SPARK, SAVE, STOP, GLOBE, CHECK, LOCK, CLOCK, SLIDERS, MOON, SHIELD, TEXT, CHEVRON, TRANSLATE
}

/** 24x24 stroke icons, drawn at any size. */
class IconDrawable(private val ic: Ic, private var color: Int, private val strokeUnits: Float = 1.9f) : Drawable() {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    private fun poly(c: Canvas, vararg p: Float, close: Boolean = false) {
        path.reset()
        path.moveTo(p[0], p[1])
        var i = 2
        while (i + 1 < p.size) { path.lineTo(p[i], p[i + 1]); i += 2 }
        if (close) path.close()
        c.drawPath(path, stroke)
    }

    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) = c.drawLine(x1, y1, x2, y2, stroke)

    private fun arrowHead(c: Canvas, tx: Float, ty: Float, dx: Float, dy: Float, len: Float) {
        val a = 0.75
        for (sign in intArrayOf(-1, 1)) {
            val cs = Math.cos(a * sign).toFloat()
            val sn = Math.sin(a * sign).toFloat()
            val rx = dx * cs - dy * sn
            val ry = dx * sn + dy * cs
            c.drawLine(tx, ty, tx - rx * len, ty - ry * len, stroke)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val size = minOf(b.width(), b.height()).toFloat()
        val s = size / 24f
        stroke.color = color
        stroke.strokeWidth = strokeUnits
        fill.color = color
        canvas.save()
        canvas.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f)
        canvas.scale(s, s)
        when (ic) {
            Ic.BACK -> poly(canvas, 15f, 5f, 8f, 12f, 15f, 19f)
            Ic.FORWARD -> poly(canvas, 9f, 5f, 16f, 12f, 9f, 19f)
            Ic.CHEVRON -> poly(canvas, 9f, 6f, 15f, 12f, 9f, 18f)
            Ic.RELOAD -> {
                rect.set(5f, 5f, 19f, 19f)
                canvas.drawArc(rect, -40f, 290f, false, stroke)
                // clockwise tangent at the arc end (250 degrees)
                val th = Math.toRadians(250.0)
                val tx = 12f + 7f * Math.cos(th).toFloat()
                val ty = 12f + 7f * Math.sin(th).toFloat()
                arrowHead(canvas, tx, ty, -Math.sin(th).toFloat(), Math.cos(th).toFloat(), 3.8f)
            }
            Ic.HOME -> {
                poly(canvas, 4f, 11f, 12f, 4f, 20f, 11f)
                poly(canvas, 6f, 10f, 6f, 20f, 18f, 20f, 18f, 10f)
            }
            Ic.GRID -> {
                rect.set(4.5f, 4.5f, 10.5f, 10.5f); canvas.drawRoundRect(rect, 1.8f, 1.8f, stroke)
                rect.set(13.5f, 4.5f, 19.5f, 10.5f); canvas.drawRoundRect(rect, 1.8f, 1.8f, stroke)
                rect.set(4.5f, 13.5f, 10.5f, 19.5f); canvas.drawRoundRect(rect, 1.8f, 1.8f, stroke)
                rect.set(13.5f, 13.5f, 19.5f, 19.5f); canvas.drawRoundRect(rect, 1.8f, 1.8f, stroke)
            }
            Ic.DOTS -> {
                canvas.drawCircle(5.5f, 12f, 1.8f, fill)
                canvas.drawCircle(12f, 12f, 1.8f, fill)
                canvas.drawCircle(18.5f, 12f, 1.8f, fill)
            }
            Ic.PLUS -> { line(canvas, 12f, 5f, 12f, 19f); line(canvas, 5f, 12f, 19f, 12f) }
            Ic.CLOSE -> { line(canvas, 6f, 6f, 18f, 18f); line(canvas, 18f, 6f, 6f, 18f) }
            Ic.SHARE -> {
                poly(canvas, 6f, 12f, 6f, 19f, 18f, 19f, 18f, 12f)
                line(canvas, 12f, 4f, 12f, 15f)
                poly(canvas, 8.5f, 7.5f, 12f, 4f, 15.5f, 7.5f)
            }
            Ic.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.5f, stroke)
                line(canvas, 15f, 15f, 20f, 20f)
            }
            Ic.BOLT, Ic.TRANSLATE -> {
                // Translate glyph: a letter with an arrow to a second script block.
                fill.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                fill.textAlign = Paint.Align.LEFT
                fill.textSize = 11f
                canvas.drawText("A", 3.5f, 12f, fill)
                line(canvas, 12.5f, 8f, 19.5f, 8f)
                poly(canvas, 16.8f, 5.2f, 19.8f, 8f, 16.8f, 10.8f)
                rect.set(12.5f, 13.5f, 20f, 20f); canvas.drawRoundRect(rect, 2f, 2f, stroke)
                line(canvas, 14.8f, 16.2f, 17.8f, 16.2f)
                line(canvas, 14.8f, 18.4f, 16.6f, 18.4f)
            }
            Ic.BOOKMARK -> poly(canvas, 7f, 4f, 17f, 4f, 17f, 20f, 12f, 16f, 7f, 20f, close = true)
            Ic.BOOK -> {
                path.reset()
                path.moveTo(12f, 6f)
                path.cubicTo(9f, 4f, 6f, 4f, 3.5f, 5f)
                path.lineTo(3.5f, 19f)
                path.cubicTo(6f, 18f, 9f, 18f, 12f, 20f)
                path.cubicTo(15f, 18f, 18f, 18f, 20.5f, 19f)
                path.lineTo(20.5f, 5f)
                path.cubicTo(18f, 4f, 15f, 4f, 12f, 6f)
                path.close()
                canvas.drawPath(path, stroke)
                line(canvas, 12f, 6f, 12f, 20f)
            }
            Ic.CHAT -> {
                rect.set(4f, 5f, 20f, 16f); canvas.drawRoundRect(rect, 4f, 4f, stroke)
                poly(canvas, 9f, 16f, 9f, 20f, 13.5f, 16f)
            }
            Ic.SPLIT -> {
                rect.set(4f, 5f, 20f, 19f); canvas.drawRoundRect(rect, 4f, 4f, stroke)
                line(canvas, 4f, 12f, 20f, 12f)
            }
            Ic.SPARK -> {
                path.reset()
                path.moveTo(12f, 3f); path.lineTo(14f, 10f); path.lineTo(21f, 12f); path.lineTo(14f, 14f)
                path.lineTo(12f, 21f); path.lineTo(10f, 14f); path.lineTo(3f, 12f); path.lineTo(10f, 10f); path.close()
                canvas.drawPath(path, fill)
                stroke.strokeWidth = 1.2f
                canvas.drawPath(path, stroke)
            }
            Ic.SAVE -> {
                line(canvas, 12f, 4f, 12f, 15f)
                poly(canvas, 8f, 11f, 12f, 15f, 16f, 11f)
                poly(canvas, 5f, 16f, 5f, 20f, 19f, 20f, 19f, 16f)
            }
            Ic.STOP -> {
                rect.set(7f, 7f, 17f, 17f)
                canvas.drawRoundRect(rect, 2.5f, 2.5f, fill)
            }
            Ic.GLOBE -> {
                canvas.drawCircle(12f, 12f, 8f, stroke)
                line(canvas, 4f, 12f, 20f, 12f)
                rect.set(8f, 4f, 16f, 20f); canvas.drawOval(rect, stroke)
            }
            Ic.CHECK -> poly(canvas, 5f, 12.5f, 10f, 17.5f, 19f, 7f)
            Ic.LOCK -> {
                rect.set(6f, 11f, 18f, 20f); canvas.drawRoundRect(rect, 2.5f, 2.5f, stroke)
                rect.set(8.5f, 4f, 15.5f, 14f); canvas.drawArc(rect, 180f, 180f, false, stroke)
            }
            Ic.CLOCK -> {
                canvas.drawCircle(12f, 12f, 8f, stroke)
                poly(canvas, 12f, 7f, 12f, 12f, 15.5f, 14f)
            }
            Ic.SLIDERS -> {
                line(canvas, 4f, 7f, 20f, 7f); line(canvas, 4f, 12f, 20f, 12f); line(canvas, 4f, 17f, 20f, 17f)
                fill.color = UiTheme.sheet
                canvas.drawCircle(9f, 7f, 2.3f, fill); canvas.drawCircle(15f, 12f, 2.3f, fill); canvas.drawCircle(8f, 17f, 2.3f, fill)
                canvas.drawCircle(9f, 7f, 2.3f, stroke); canvas.drawCircle(15f, 12f, 2.3f, stroke); canvas.drawCircle(8f, 17f, 2.3f, stroke)
            }
            Ic.MOON -> {
                val outer = Path().apply { addCircle(12f, 12f, 8.2f, Path.Direction.CW) }
                val cut = Path().apply { addCircle(16.2f, 8.6f, 7f, Path.Direction.CW) }
                outer.op(cut, Path.Op.DIFFERENCE)
                canvas.drawPath(outer, fill)
            }
            Ic.SHIELD -> {
                path.reset()
                path.moveTo(12f, 3f); path.lineTo(19f, 6f); path.lineTo(19f, 12f)
                path.cubicTo(19f, 16.5f, 16f, 19.5f, 12f, 21f)
                path.cubicTo(8f, 19.5f, 5f, 16.5f, 5f, 12f)
                path.lineTo(5f, 6f); path.close()
                canvas.drawPath(path, stroke)
            }
            Ic.TEXT -> {
                fill.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                fill.textAlign = Paint.Align.CENTER
                fill.textSize = 13f
                canvas.drawText("Aa", 12f, 16.4f, fill)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { stroke.colorFilter = cf; fill.colorFilter = cf }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// ============================================================================ surfaces

object Glass {
    /** Solid neutral surface with a hairline edge. */
    fun panel(c: Context, radiusDp: Number, strong: Boolean = false): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = c.dpf(radiusDp)
            setColor(if (strong) UiTheme.surfaceHigh else UiTheme.surface)
            setStroke(c.dpi(1), UiTheme.strokeSoft)
        }

    fun field(c: Context, radiusDp: Number, focused: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = c.dpf(radiusDp)
            setColor(UiTheme.surface)
            setStroke(c.dpi(if (focused) 1.5f else 1f), if (focused) UiTheme.accent else UiTheme.strokeSoft)
        }

    /** Solid accent fill (the orientation argument is kept for callers; there is no gradient). */
    fun accent(c: Context, radiusDp: Number, orientation: GradientDrawable.Orientation = GradientDrawable.Orientation.LEFT_RIGHT): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = c.dpf(radiusDp)
            setColor(UiTheme.accent)
        }

    fun solid(c: Context, color: Int, radiusDp: Number, strokeColor: Int = 0, strokeDp: Number = 1): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = c.dpf(radiusDp)
            setColor(color)
            if (strokeColor != 0) setStroke(c.dpi(strokeDp), strokeColor)
        }

    fun oval(color: Int, strokeColor: Int = 0, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (strokeColor != 0) setStroke(strokePx, strokeColor)
        }

    /** Touch ripple over [content] (optional), round or rounded-rectangle. */
    fun ripple(c: Context, content: Drawable?, radiusDp: Number? = null): RippleDrawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            if (radiusDp == null) shape = GradientDrawable.OVAL else cornerRadius = c.dpf(radiusDp)
        }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask)
    }
}

/** Square icon button with a round ripple. */
 with a round ripple. */
internal fun Context.iconButton(ic: Ic, desc: String, sizeDp: Int = 22, boxDp: Int = 44, color: Int = UiTheme.iconIdle, onClick: () -> Unit): ImageView =
    ImageView(this).apply {
        setImageDrawable(IconDrawable(ic, color))
        val pad = dpi((boxDp - sizeDp) / 2f)
        setPadding(pad, pad, pad, pad)
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = Glass.ripple(this@iconButton, null)
        contentDescription = desc
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

// ============================================================================ progress line

/** Thin static progress line: solid accent fill, set immediately, never animated. */
class GlowBar(ctx: Context) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiTheme.accent }
    private var target = 0

    /** 0..100, applied at once. */
    var progress: Int
        get() = target
        set(v) {
            val t = v.coerceIn(0, 100)
            if (t == target) return
            target = t
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        c.drawRoundRect(0f, 0f, w, h, r, r, track)
        val fw = w * target / 100f
        if (fw > 0f) c.drawRoundRect(0f, 0f, maxOf(fw, h), h, r, r, fillP)
    }
}

// ============================================================================ extract button

/**
 * The centre Translate button of the dock: a solid accent rounded square with a
 * translate glyph. Same slot and centre as before; tap / double-tap / long-press
 * handling lives in MainActivity and is unchanged. The small dot is a static
 * status light (green/grey for auto on/off, or the current stage colour).
 */
class ExtractButton(ctx: Context) : View(ctx) {
    /** Kept for callers; progress is shown by the thin line under the address bar, not a ring. */
    var ringProgress: Int = -1
    var autoOn: Boolean = true
        set(v) { field = v; invalidate() }

    private val dens = ctx.resources.displayMetrics.density
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiTheme.bg }
    private val glyph = IconDrawable(Ic.TRANSLATE, UiTheme.onAccent, 2.1f)
    private val rect = RectF()

    /** 0 = Novel, 1 = Scan, 2 = Live. Kept for callers; the button keeps one accent in every mode. */
    var modeIndex: Int = 0

    private var activityIndicatorColor: Int? = null
    private var activityIndicatorLabel = ""

    /** Static status dot; [blinking] is accepted for callers and deliberately ignored. */
    fun setActivityIndicator(color: Int, blinking: Boolean, label: String) {
        if (activityIndicatorColor != color || activityIndicatorLabel != label) {
            activityIndicatorColor = color
            activityIndicatorLabel = label
            contentDescription = "Translate. $label"
            invalidate()
        }
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Translate"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (74f * dens).toInt()
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        invalidate() // pressed shade applies instantly; no scale animation
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val half = 28f * dens
        rect.set(cx - half, cy - half, cx + half, cy + half)
        disc.color = if (isPressed) 0xFF6EA3F0.toInt() else UiTheme.accent
        c.drawRoundRect(rect, 18f * dens, 18f * dens, disc)
        val s = (30f * dens).toInt()
        glyph.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt())
        glyph.draw(c)
        // static status dot on the top-right corner
        val bx = cx + half - 2f * dens
        val by = cy - half + 2f * dens
        c.drawCircle(bx, by, 6f * dens, badgeRing)
        badge.color = activityIndicatorColor ?: if (autoOn) UiTheme.ok else UiTheme.faint
        c.drawCircle(bx, by, 4f * dens, badge)
    }
}

// ============================================================================ dialogs / sheets

object Sheets {
    /**
     * A borderless dialog hosting [content]. Bottom sheets are lifted by the dock
     * height so the dock stays visible and usable underneath; nothing slides or fades.
     */
    fun create(activity: Activity, content: View, fullScreen: Boolean = false, bottom: Boolean = true, dim: Float = 0.5f): Dialog {
        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCanceledOnTouchOutside(true)
        d.setContentView(content)
        val w = d.window
        if (w != null) {
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, if (fullScreen) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT)
            w.setGravity(if (bottom) Gravity.BOTTOM else Gravity.CENTER)
            w.setDimAmount(dim)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            try { w.setWindowAnimations(0) } catch (_: Throwable) {}
            if (bottom && !fullScreen) {
                // Dock height: 68dp bar + 18dp top padding + 12dp bottom padding.
                val lp = w.attributes
                lp.y = activity.dpi(98)
                w.attributes = lp
            }
        }
        return d
    }

    /** Kept for callers: sheets appear immediately, with no slide. */
    fun slideUp(v: View) {
        v.alpha = 1f
        v.translationY = 0f
    }

    /** Solid rounded top-corner background for sheets. */
    fun sheetBackground(c: Context, topRadiusDp: Number = 24): GradientDrawable {
        val r = c.dpf(topRadiusDp)
        return GradientDrawable().apply {
            setColor(UiTheme.sheet)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setStroke(c.dpi(1), UiTheme.strokeSoft)
        }
    }
}

/** ScrollView that never grows past [maxHeightPx] (sheets keep a gap above them). */
class MaxHeightScroll(ctx: Context, private val maxHeightPx: Int) : ScrollView(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeightPx, View.MeasureSpec.AT_MOST))
    }
}
