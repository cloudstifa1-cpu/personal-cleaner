package com.raven.personalcleaner

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.TextView

/** Raven's Hub colors and buttons: near-black background, dark panels, a soft color strip down the left. */
object Ui {
    const val BG = 0xFF0B0D12.toInt()
    const val PANEL = 0xFF161A23.toInt()
    const val LINE = 0xFF2E3545.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val INK = 0xFF111111.toInt()
    const val CREAM = 0xFFF6EEDC.toInt()
    const val YELLOW = 0xFFFFCF3F.toInt()
    const val BLUE = 0xFF5AA9FF.toInt()
    const val ORANGE = 0xFFFF8A5C.toInt()
    const val GREEN = 0xFF4FE08A.toInt()
    const val PURPLE = 0xFFD59BFF.toInt()

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun head(c: Context): Typeface = c.resources.getFont(R.font.space_grotesk_bold)
    fun round(c: Context, color: Int, r: Int = 10) = GradientDrawable().apply { cornerRadius = dp(c, r).toFloat(); setColor(color) }

    fun text(c: Context, s: String, size: Float, color: Int = WHITE, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = head(c)
    }

    /** Hub tile: dark panel with a color strip. */
    fun tile(c: Context, label: String, strip: Int, size: Float = 17f, onClick: () -> Unit) = Button(c).apply {
        text = label; textSize = size; isAllCaps = false; setTextColor(WHITE); typeface = head(c)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        background = Strip(c, strip); stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(c, 16), dp(c, 4), dp(c, 8), dp(c, 4))
        setOnClickListener { onClick() }
    }

    /** Solid button with dark words, for the main action. */
    fun solid(c: Context, label: String, color: Int, size: Float = 17f, onClick: () -> Unit) = Button(c).apply {
        text = label; textSize = size; isAllCaps = false; typeface = head(c); stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(c, 8), 0, dp(c, 8), 0)
        fill(this, color)
        setOnClickListener { onClick() }
    }

    fun fill(b: Button, color: Int) {
        val dark = color == PANEL
        b.setTextColor(if (dark) WHITE else INK)
        b.background = round(b.context, color).apply { if (dark) setStroke(dp(b.context, 2), LINE) }
    }

    class Strip(c: Context, private val color: Int) : Drawable() {
        private val d = c.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(cv: Canvas) {
            val l = bounds.left.toFloat(); val t = bounds.top.toFloat(); val r = bounds.right.toFloat(); val b = bounds.bottom.toFloat()
            val rad = 10 * d
            val shape = Path().apply { addRoundRect(l, t, r, b, rad, rad, Path.Direction.CW) }
            p.shader = null; p.style = Paint.Style.FILL; p.color = PANEL
            cv.drawPath(shape, p)
            cv.save(); cv.clipPath(shape)
            p.color = WHITE
            p.shader = LinearGradient(l, 0f, l + 34 * d, 0f, (color and 0xFFFFFF) or 0x55000000, color and 0xFFFFFF, Shader.TileMode.CLAMP)
            cv.drawRect(l, t, l + 34 * d, b, p)
            p.shader = null; p.color = color
            cv.drawRect(l, t, l + 6 * d, b, p)
            cv.restore()
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = LINE
            cv.save(); cv.clipRect(l + 6 * d, t, r, b)
            cv.drawRoundRect(l + d, t + d, r - d, b - d, rad, rad, p)
            cv.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
