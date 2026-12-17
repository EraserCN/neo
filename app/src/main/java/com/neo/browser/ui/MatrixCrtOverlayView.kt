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

/**
 * Cyberpunk 2077 Relic / Kiroshi HUD-inspired Glitch Art + CRT scanline overlay for Matrix Mode.
 * Glitch artifacts activate strictly during scrolling, page loading, or blank-screen page wait.
 */
class MatrixCrtOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var crtEnabled = false
    private var glitchEnabled = false
    private var isGlitchBurst = false
    private var isLoadingOrWaiting = false
    private var lastScrollGlitchAt = 0L

    private val density = resources.displayMetrics.density
    private val scanStep = 3f * density

    private val scanlinePaint = Paint().apply {
        color = Color.argb(26, 0, 10, 4)
        strokeWidth = 1f * density
    }

    private val phosphorLinePaint = Paint().apply {
        color = Color.argb(10, 0, 255, 102)
        strokeWidth = 1f * density
    }

    private val vignettePaint = Paint()
    private val glitchPaint = Paint()

    private data class GlitchBand(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val color: Int
    )

    private val bands = mutableListOf<GlitchBand>()
    private val handler = Handler(Looper.getMainLooper())

    private val clearBurstRunnable = Runnable {
        isGlitchBurst = false
        bands.clear()
        invalidate()
    }

    private val activeLoadingTicker = object : Runnable {
        override fun run() {
            if (!glitchEnabled || !isLoadingOrWaiting || visibility != VISIBLE) return
            spawnCyberpunkGlitch(intense = true)
            handler.postDelayed(this, Random.nextLong(220L, 480L))
        }
    }

    fun configure(crt: Boolean, glitch: Boolean, visible: Boolean) {
        crtEnabled = crt
        glitchEnabled = glitch
        visibility = if (visible && (crt || glitch)) VISIBLE else GONE
        handler.removeCallbacks(activeLoadingTicker)
        handler.removeCallbacks(clearBurstRunnable)
        isGlitchBurst = false
        bands.clear()
        if (visibility == VISIBLE && glitchEnabled && isLoadingOrWaiting) {
            handler.post(activeLoadingTicker)
        }
        invalidate()
    }

    fun triggerGlitchBurst() {
        if (!glitchEnabled || visibility != VISIBLE) return
        spawnCyberpunkGlitch(intense = false)
    }

    /** Trigger brief Cyberpunk chromatic tear burst when user scrolls page or homepage. */
    fun notifyScrolling() {
        if (!glitchEnabled || visibility != VISIBLE) return
        val now = System.currentTimeMillis()
        if (now - lastScrollGlitchAt < 420L) return
        lastScrollGlitchAt = now
        spawnCyberpunkGlitch(intense = false)
    }

    /** Continuous Relic-style glitch pulse while a page is loading or waiting on white/blank screen. */
    fun setWebLoadingOrBlankWait(active: Boolean) {
        if (isLoadingOrWaiting == active) return
        isLoadingOrWaiting = active
        handler.removeCallbacks(activeLoadingTicker)
        if (active && glitchEnabled && visibility == VISIBLE) {
            handler.post(activeLoadingTicker)
        } else {
            handler.postDelayed(clearBurstRunnable, 90L)
        }
    }

    private fun spawnCyberpunkGlitch(intense: Boolean) {
        if (width <= 0 || height <= 0) return
        handler.removeCallbacks(clearBurstRunnable)
        bands.clear()

        val w = width.toFloat()
        val h = height.toFloat()
        val sliceCount = if (intense) Random.nextInt(4, 8) else Random.nextInt(2, 5)

        // Cyberpunk 2077 Relic aberration pair: crimson-magenta (#FF0055) + cyber-cyan (#00F0FF) + Matrix green (#00FF66)
        repeat(sliceCount) {
            val top = Random.nextFloat() * h
            val sliceH = (1.5f + Random.nextFloat() * if (intense) 10f else 5.5f) * density
            val xShift = (Random.nextFloat() - 0.5f) * 28f * density
            val segLeft = (Random.nextFloat() * w * 0.4f).coerceAtLeast(0f)
            val segRight = (segLeft + w * (0.35f + Random.nextFloat() * 0.65f)).coerceAtMost(w)

            // Chromatic RGB left-right split (Magenta vs Cyan/Green)
            bands.add(
                GlitchBand(
                    left = (segLeft - kotlin.math.abs(xShift)).coerceAtLeast(0f),
                    top = top,
                    right = (segRight - kotlin.math.abs(xShift) * 0.6f).coerceAtMost(w),
                    bottom = top + sliceH,
                    color = Color.argb(if (intense) 92 else 70, 255, 0, 85)
                )
            )
            bands.add(
                GlitchBand(
                    left = (segLeft + kotlin.math.abs(xShift) * 0.7f).coerceAtLeast(0f),
                    top = top + 1f * density,
                    right = (segRight + kotlin.math.abs(xShift)).coerceAtMost(w),
                    bottom = top + sliceH + 1f * density,
                    color = if (Random.nextBoolean()) {
                        Color.argb(if (intense) 96 else 72, 0, 255, 102)
                    } else {
                        Color.argb(if (intense) 88 else 64, 0, 240, 255)
                    }
                )
            )
        }

        // Crisp 1dp white-mint Kiroshi interference hairlines
        val hairCount = if (intense) 3 else 1
        repeat(hairCount) {
            val y = Random.nextFloat() * h
            bands.add(
                GlitchBand(
                    left = 0f,
                    top = y,
                    right = w,
                    bottom = y + 1.2f * density,
                    color = Color.argb(115, 226, 255, 236)
                )
            )
        }

        isGlitchBurst = true
        invalidate()
        handler.postDelayed(clearBurstRunnable, if (intense) 125L else 105L)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            vignettePaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(52, 2, 18, 8),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb(64, 2, 18, 8)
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
            for (b in bands) {
                glitchPaint.color = b.color
                canvas.drawRect(b.left, b.top, b.right, b.bottom, glitchPaint)
            }
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}
