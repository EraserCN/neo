package com.neo.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.random.Random

/**
 * Retro-futuristic background canvas rendered ONLY behind homepage content when Matrix theme is ON.
 * Uses subtle low-alpha cyber HUD grid + gentle digital rain columns so foreground cards stay legible.
 */
class MatrixBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val glyphChars = "01アイウエオカキクケコサシスセソNEO".toCharArray()

    private val gridPaint = Paint().apply {
        color = Color.argb(18, 0, 255, 209)
        strokeWidth = 1f * density
    }

    private val horizonPaint = Paint().apply {
        color = Color.argb(34, 0, 255, 209)
        strokeWidth = 1.4f * density
    }

    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private data class Column(
        val x: Float,
        var y: Float,
        val speed: Float,
        val length: Int
    )

    private val columns = mutableListOf<Column>()
    private var tickCount = 0

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            if (visibility != VISIBLE) return@addUpdateListener
            tickCount++
            for (c in columns) {
                c.y += c.speed
                if (c.y - c.length * 14f * density > height) {
                    c.y = -Random.nextFloat() * 120f * density
                }
            }
            invalidate()
        }
    }

    fun setThemeEnabled(enabled: Boolean) {
        visibility = if (enabled) VISIBLE else GONE
        if (enabled) {
            if (!animator.isRunning) animator.start()
        } else {
            animator.cancel()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        columns.clear()
        if (w <= 0 || h <= 0) return
        val step = 28f * density
        var x = 10f * density
        while (x < w) {
            columns.add(
                Column(
                    x = x,
                    y = Random.nextFloat() * h,
                    speed = (1.1f + Random.nextFloat() * 1.8f) * density,
                    length = Random.nextInt(5, 11)
                )
            )
            x += step
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        // Subtle retro-futuristic HUD grid
        val cell = 44f * density
        var gx = 0f
        while (gx < width) {
            canvas.drawLine(gx, 0f, gx, height.toFloat(), gridPaint)
            gx += cell
        }
        var gy = 0f
        while (gy < height) {
            canvas.drawLine(0f, gy, width.toFloat(), gy, gridPaint)
            gy += cell
        }

        // Gentle cyan-green digital rain behind UI cards
        val stepY = 14f * density
        for ((idx, c) in columns.withIndex()) {
            for (k in 0 until c.length) {
                val py = c.y - k * stepY
                if (py < -stepY || py > height + stepY) continue
                val fade = ((c.length - k).toFloat() / c.length).coerceIn(0f, 1f)
                rainPaint.color = if (k == 0) {
                    Color.argb(72, 0, 255, 209)
                } else {
                    Color.argb((42 * fade).toInt(), 0, 230, 140)
                }
                val ch = glyphChars[(idx + k + tickCount / 14) % glyphChars.size]
                canvas.drawText(ch.toString(), c.x, py, rainPaint)
            }
        }

        // Subtle HUD corner brackets
        val m = 16f * density
        val b = 18f * density
        // Top-left
        canvas.drawLine(m, m, m + b, m, horizonPaint)
        canvas.drawLine(m, m, m, m + b, horizonPaint)
        // Top-right
        canvas.drawLine(width - m - b, m, width - m, m, horizonPaint)
        canvas.drawLine(width - m, m, width - m, m + b, horizonPaint)
        // Bottom-left
        canvas.drawLine(m, height - m, m + b, height - m, horizonPaint)
        canvas.drawLine(m, height - m - b, m, height - m, horizonPaint)
        // Bottom-right
        canvas.drawLine(width - m - b, height - m, width - m, height - m, horizonPaint)
        canvas.drawLine(width - m, height - m - b, width - m, height - m, horizonPaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
