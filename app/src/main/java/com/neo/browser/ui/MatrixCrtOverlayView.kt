package com.neo.browser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import kotlin.random.Random

class MatrixCrtOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var crtEnabled = false
    private var glitchEnabled = false
    private var isGlitchBurst = false

    private val density = resources.displayMetrics.density
    private val scanStep = 3f * density

    private val scanlinePaint = Paint().apply {
        color = Color.argb(24, 0, 8, 10)
        strokeWidth = 1f * density
    }

    private val phosphorLinePaint = Paint().apply {
        color = Color.argb(9, 0, 255, 209)
        strokeWidth = 1f * density
    }

    private val vignettePaint = Paint()
    private val glitchPaint = Paint()

    private data class GlitchSlice(
        val top: Float,
        val height: Float,
        val offsetX: Float,
        val color: Int
    )

    private val slices = mutableListOf<GlitchSlice>()
    private val handler = Handler(Looper.getMainLooper())

    private val glitchTicker = object : Runnable {
        override fun run() {
            if (!glitchEnabled || visibility != VISIBLE) return
            spawnGlitchBurst()
            handler.postDelayed(this, Random.nextLong(3200L, 6000L))
        }
    }

    fun configure(crt: Boolean, glitch: Boolean, visible: Boolean) {
        crtEnabled = crt
        glitchEnabled = glitch
        visibility = if (visible && (crt || glitch)) VISIBLE else GONE
        handler.removeCallbacks(glitchTicker)
        isGlitchBurst = false
        slices.clear()
        if (visibility == VISIBLE && glitchEnabled) {
            handler.postDelayed(glitchTicker, 1100L)
        }
        invalidate()
    }

    fun triggerGlitchBurst() {
        if (!glitchEnabled || visibility != VISIBLE) return
        spawnGlitchBurst()
    }

    private fun spawnGlitchBurst() {
        if (width <= 0 || height <= 0) return
        slices.clear()
        val count = Random.nextInt(2, 4)
        val palette = intArrayOf(
            Color.argb(80, 0, 255, 209),
            Color.argb(70, 0, 230, 140),
            Color.argb(65, 255, 46, 99)
        )
        repeat(count) {
            val top = Random.nextFloat() * height
            val h = (1.5f + Random.nextFloat() * 4.5f) * density
            val offset = (Random.nextFloat() - 0.5f) * 32f * density
            slices.add(GlitchSlice(top, h, offset, palette[Random.nextInt(palette.size)]))
        }
        isGlitchBurst = true
        invalidate()
        handler.postDelayed({
            isGlitchBurst = false
            slices.clear()
            invalidate()
        }, 115L)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            vignettePaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(46, 0, 20, 24),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(58, 0, 20, 24)
                ),
                floatArrayOf(0f, 0.10f, 0.90f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (crtEnabled) {
            var y = 0f
            var row = 0
            while (y < height) {
                canvas.drawLine(0f, y, width.toFloat(), y, if (row % 2 == 0) scanlinePaint else phosphorLinePaint)
                y += scanStep
                row++
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)
        }
        if (isGlitchBurst && glitchEnabled) {
            for (s in slices) {
                glitchPaint.color = s.color
                canvas.drawRect(
                    s.offsetX.coerceAtLeast(0f),
                    s.top,
                    (width + s.offsetX).coerceAtMost(width.toFloat()),
                    s.top + s.height,
                    glitchPaint
                )
            }
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}
