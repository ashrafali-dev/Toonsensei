package com.ashraf.novelstudio

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Small floating status pill (every reading mode): one static dot plus a short
 * plain-English label such as "Reading the page" or "Sending to chatbot".
 * It never takes touches, and every change applies immediately (no animation).
 */
class ActivityChip(context: Context) : LinearLayout(context) {
    private val dot = View(context)
    private val label = TextView(context)
    private var currentText = ""

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val d = resources.displayMetrics.density
        setPadding((12 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20 * d
            setColor(UiTheme.surface)
            setStroke((1 * d).toInt().coerceAtLeast(1), UiTheme.strokeSoft)
        }
        elevation = 6 * d
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(UiTheme.accent)
        }
        addView(dot, LayoutParams((8 * d).toInt(), (8 * d).toInt()).also { it.rightMargin = (8 * d).toInt() })
        label.apply {
            setTextColor(UiTheme.text)
            textSize = 12.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 4
            maxWidth = (context.resources.displayMetrics.widthPixels - 110 * d).toInt()
        }
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        visibility = GONE
    }

    /** text == null hides the chip. [color] tints the static dot for the current stage. */
    fun update(text: String?, color: Int) {
        if (text.isNullOrBlank()) {
            currentText = ""
            visibility = GONE
            return
        }
        (dot.background as? GradientDrawable)?.setColor(if (color != 0) color else UiTheme.accent)
        if (text != currentText) {
            currentText = text
            label.text = text
        }
        visibility = VISIBLE
    }
}
