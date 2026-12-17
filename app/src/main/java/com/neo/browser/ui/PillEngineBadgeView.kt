package com.neo.browser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.random.Random

/**
 * Glossy Redpill (GeckoView) / Bluepill (System WebView) badge displayed below the homepage "neo" wordmark.
 * Transforms into a Cyberpunk chromatic-glitch capsule when Matrix Mode is enabled.
 */
class PillEngineBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var isRedPill = false
    private var isMatrixMode = false
    private var isGlitching = false

    private val density = resources.displayMetrics.density
    private val pillW = 46f * density
    private val pillH = 20f * density
    private val capsuleRect = RectF()
    private val clipPath = Path()
    private val seamPath = Path()

    private val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
    }
    private val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val cyberGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }
    private val glitchSlicePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private data class GlitchSlice(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val color: Int
    )

    private val glitchSlices = mutableListOf<GlitchSlice>()
    private val handler = Handler(Looper.getMainLooper())

    private val glitchTicker = object : Runnable {
        override fun run() {
            if (!isMatrixMode || visibility != VISIBLE) return
            spawnGlitch(durationMs = 135L)
            handler.postDelayed(this, Random.nextLong(2100L, 4200L))
        }
    }

    private val stopGlitchRunnable = Runnable {
        isGlitching = false
        glitchSlices.clear()
        invalidate()
    }

    fun configure(isRedPill: Boolean, isMatrixMode: Boolean) {
        val changed = this.isRedPill != isRedPill || this.isMatrixMode != isMatrixMode
        this.isRedPill = isRedPill
        this.isMatrixMode = isMatrixMode

        handler.removeCallbacks(glitchTicker)
        handler.removeCallbacks(stopGlitchRunnable)
        isGlitching = false
        glitchSlices.clear()

        if (isMatrixMode && visibility == VISIBLE) {
            handler.postDelayed(glitchTicker, 900L)
        }
        if (changed) {
            updateShaders()
        }
        invalidate()
    }

    fun playTapFeedback() {
        animate().cancel()
        scaleX = 0.84f
        scaleY = 0.84f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260L)
            .setInterpolator(OvershootInterpolator(2.8f))
            .start()

        if (isMatrixMode) {
            spawnGlitch(durationMs = 200L)
        }
    }

    private fun spawnGlitch(durationMs: Long) {
        if (width <= 0 || height <= 0) return
        handler.removeCallbacks(stopGlitchRunnable)
        glitchSlices.clear()
        val cy = height * 0.5f
        val baseLeft = (width - pillW) * 0.5f
        val baseRight = baseLeft + pillW
        val baseTop = cy - pillH * 0.5f

        val primaryColor = if (isRedPill) Color.argb(170, 255, 0, 85) else Color.argb(170, 0, 240, 255)
        val matrixGreen = Color.argb(165, 0, 255, 102)
        repeat(3) {
            val top = baseTop + Random.nextFloat() * (pillH - 3f * density)
            val sliceH = (1.6f + Random.nextFloat() * 3.0f) * density
            val shift = (Random.nextFloat() - 0.5f) * 14f * density
            glitchSlices.add(
                GlitchSlice(
                    left = (baseLeft + shift).coerceAtLeast(2f * density),
                    top = top,
                    right = (baseRight + shift).coerceAtMost(width - 2f * density),
                    bottom = top + sliceH,
                    color = if (it % 2 == 0) primaryColor else matrixGreen
                )
            )
        }
        isGlitching = true
        invalidate()
        handler.postDelayed(stopGlitchRunnable, durationMs)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val left = (w - pillW) * 0.5f
        val top = (h - pillH) * 0.5f
        capsuleRect.set(left, top, left + pillW, top + pillH)
        val radius = pillH * 0.5f
        clipPath.reset()
        clipPath.addRoundRect(capsuleRect, radius, radius, Path.Direction.CW)

        seamPath.reset()
        val midX = w * 0.5f
        if (isMatrixMode) {
            seamPath.moveTo(midX + 3.5f * density, top + 1.5f * density)
            seamPath.lineTo(midX - 3.5f * density, top + pillH - 1.5f * density)
        } else {
            seamPath.moveTo(midX, top + 2f * density)
            seamPath.lineTo(midX, top + pillH - 2f * density)
        }

        updateShaders()
    }

    private fun updateShaders() {
        if (capsuleRect.isEmpty) return
        val top = capsuleRect.top
        val bottom = capsuleRect.bottom

        if (isMatrixMode) {
            val neonMain = if (isRedPill) Color.parseColor("#FF0055") else Color.parseColor("#00F0FF")
            val neonDeep = if (isRedPill) Color.parseColor("#540520") else Color.parseColor("#053447")
            val coreLeft = if (isRedPill) Color.parseColor("#1E0410") else Color.parseColor("#041E26")
            val coreRight = if (isRedPill) Color.parseColor("#11030A") else Color.parseColor("#031419")

            leftPaint.shader = LinearGradient(0f, top, 0f, bottom, coreLeft, neonDeep, Shader.TileMode.CLAMP)
            rightPaint.shader = LinearGradient(0f, top, 0f, bottom, neonDeep, coreRight, Shader.TileMode.CLAMP)
            highlightPaint.shader = LinearGradient(
                0f, top, 0f, top + pillH * 0.5f,
                Color.argb(95, Color.red(neonMain), Color.green(neonMain), Color.blue(neonMain)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            borderPaint.color = neonMain
            cyberGlowPaint.color = Color.argb(72, 0, 255, 102)
            seamPaint.color = Color.parseColor("#00FF66")
        } else {
            val c1Top = if (isRedPill) Color.parseColor("#FF3352") else Color.parseColor("#3B93FF")
            val c1Bot = if (isRedPill) Color.parseColor("#D90024") else Color.parseColor("#1366E0")
            val c2Top = if (isRedPill) Color.parseColor("#C20020") else Color.parseColor("#125EC9")
            val c2Bot = if (isRedPill) Color.parseColor("#8F0017") else Color.parseColor("#0B4399")

            leftPaint.shader = LinearGradient(0f, top, 0f, bottom, c1Top, c1Bot, Shader.TileMode.CLAMP)
            rightPaint.shader = LinearGradient(0f, top, 0f, bottom, c2Top, c2Bot, Shader.TileMode.CLAMP)
            highlightPaint.shader = LinearGradient(
                0f, top + 1.5f * density, 0f, top + pillH * 0.48f,
                Color.argb(145, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP
            )
            borderPaint.color = Color.argb(150, 255, 255, 255)
            seamPaint.color = Color.argb(85, 255, 255, 255)
        }

        // Rebuild seam path to reflect straight vs diagonal cyberpunk seam
        if (width > 0 && height > 0) {
            seamPath.reset()
            val midX = width * 0.5f
            if (isMatrixMode) {
                seamPath.moveTo(midX + 3.5f * density, capsuleRect.top + 1.5f * density)
                seamPath.lineTo(midX - 3.5f * density, capsuleRect.bottom - 1.5f * density)
            } else {
                seamPath.moveTo(midX, capsuleRect.top + 2f * density)
                seamPath.lineTo(midX, capsuleRect.bottom - 2f * density)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (capsuleRect.isEmpty) return

        val radius = pillH * 0.5f
        val midX = capsuleRect.centerX()

        if (isMatrixMode) {
            val glowOffset = 1.6f * density
            val glowRect = RectF(
                capsuleRect.left - glowOffset,
                capsuleRect.top - glowOffset,
                capsuleRect.right + glowOffset,
                capsuleRect.bottom + glowOffset
            )
            canvas.drawRoundRect(glowRect, radius + glowOffset, radius + glowOffset, cyberGlowPaint)
        }

        val save = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(capsuleRect.left, capsuleRect.top, midX, capsuleRect.bottom, leftPaint)
        canvas.drawRect(midX, capsuleRect.top, capsuleRect.right, capsuleRect.bottom, rightPaint)
        canvas.drawRect(
            capsuleRect.left + 3f * density,
            capsuleRect.top + 1.5f * density,
            capsuleRect.right - 3f * density,
            capsuleRect.top + pillH * 0.48f,
            highlightPaint
        )
        canvas.drawPath(seamPath, seamPaint)
        canvas.restoreToCount(save)

        canvas.drawRoundRect(capsuleRect, radius, radius, borderPaint)

        if (isMatrixMode) {
            // Micro cyber corner telemetry brackets
            val bw = 4f * density
            val pad = 3.5f * density
            val x0 = capsuleRect.left - pad
            val x1 = capsuleRect.right + pad
            val y0 = capsuleRect.top - 1.5f * density
            val y1 = capsuleRect.bottom + 1.5f * density
            canvas.drawLine(x0, y0, x0 + bw, y0, seamPaint)
            canvas.drawLine(x0, y0, x0, y0 + bw, seamPaint)
            canvas.drawLine(x1 - bw, y1, x1, y1, seamPaint)
            canvas.drawLine(x1, y1 - bw, x1, y1, seamPaint)
        }

        if (isMatrixMode && isGlitching) {
            for (s in glitchSlices) {
                glitchSlicePaint.color = s.color
                canvas.drawRect(s.left, s.top, s.right, s.bottom, glitchSlicePaint)
            }
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        handler.removeCallbacks(glitchTicker)
        if (visibility == VISIBLE && isMatrixMode) {
            handler.postDelayed(glitchTicker, 900L)
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}
