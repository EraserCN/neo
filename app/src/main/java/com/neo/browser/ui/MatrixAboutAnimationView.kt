package com.neo.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.random.Random

/**
 * Full-screen Matrix digital rain + green terminal boot sequence shown before entering About
 * when Matrix Mode is enabled.
 */
class MatrixAboutAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val glyphs = "01アイウエオカキクケコサシスセソタチツテトナニヌネノNEO1999".toCharArray()

    private val bgPaint = Paint().apply {
        color = Color.parseColor("#020C06")
    }
    private val scanPaint = Paint().apply {
        color = Color.argb(36, 0, 20, 8)
        strokeWidth = 1f * density
    }
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * density
        typeface = Typeface.MONOSPACE
    }
    private val terminalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 17f * density
        typeface = Typeface.MONOSPACE
        color = Color.parseColor("#00FF66")
        setShadowLayer(8f * density, 0f, 0f, Color.argb(180, 0, 255, 102))
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f * density
        typeface = Typeface.MONOSPACE
        color = Color.parseColor("#7DD89E")
    }

    private data class RainDrop(
        val x: Float,
        var y: Float,
        val speed: Float,
        val length: Int
    )

    private val drops = mutableListOf<RainDrop>()
    private val scriptLines = listOf(
        "> Wake up, Neo...",
        "> The Matrix has you...",
        "> Follow the white rabbit.",
        "> Knock, knock, Neo."
    )

    private var elapsedMs = 0L
    private var finished = false
    private var animator: ValueAnimator? = null
    private var onCompleteCallback: (() -> Unit)? = null
    private val totalDurationMs = 3150L

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { finishEarly() }
    }

    fun play(onComplete: () -> Unit) {
        onCompleteCallback = onComplete
        finished = false
        elapsedMs = 0L
        alpha = 1f
        visibility = VISIBLE
        animator?.cancel()

        val startAt = System.currentTimeMillis()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = totalDurationMs
            interpolator = LinearInterpolator()
            addUpdateListener {
                elapsedMs = System.currentTimeMillis() - startAt
                val speedMul = if (elapsedMs > 2500L) 2.2f else 1f
                for (d in drops) {
                    d.y += d.speed * speedMul
                    if (d.y - d.length * 16f * density > height) {
                        d.y = -Random.nextFloat() * 140f * density
                    }
                }
                invalidate()
                if (elapsedMs >= totalDurationMs && !finished) {
                    completeAnimation()
                }
            }
            start()
        }
    }

    fun cancel() {
        animator?.cancel()
        animator = null
    }

    private fun finishEarly() {
        if (!finished) completeAnimation()
    }

    private fun completeAnimation() {
        if (finished) return
        finished = true
        animator?.cancel()
        animate()
            .alpha(0f)
            .setDuration(260L)
            .withEndAction {
                visibility = GONE
                onCompleteCallback?.invoke()
                onCompleteCallback = null
            }
            .start()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drops.clear()
        if (w <= 0 || h <= 0) return
        val step = 18f * density
        var x = 8f * density
        while (x < w) {
            drops.add(
                RainDrop(
                    x = x,
                    y = Random.nextFloat() * h,
                    speed = (3.2f + Random.nextFloat() * 4.8f) * density,
                    length = Random.nextInt(8, 17)
                )
            )
            x += step
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Cascading digital rain
        val stepY = 16f * density
        val tick = (elapsedMs / 55L).toInt()
        for ((colIdx, d) in drops.withIndex()) {
            for (k in 0 until d.length) {
                val py = d.y - k * stepY
                if (py < -stepY || py > h + stepY) continue
                val fade = ((d.length - k).toFloat() / d.length).coerceIn(0f, 1f)
                rainPaint.color = if (k == 0) {
                    Color.argb(230, 226, 255, 236)
                } else {
                    Color.argb((145 * fade).toInt(), 0, 255, 102)
                }
                val ch = glyphs[(colIdx * 3 + k + tick) % glyphs.size]
                canvas.drawText(ch.toString(), d.x, py, rainPaint)
            }
        }

        // CRT horizontal scanlines
        var sy = 0f
        while (sy < h) {
            canvas.drawLine(0f, sy, w, sy, scanPaint)
            sy += 3f * density
        }

        // Terminal console backdrop box for crisp legibility over rain
        val boxPadX = 24f * density
        val boxTop = h * 0.34f
        val lineH = 30f * density
        val boxPaint = Paint().apply { color = Color.argb(190, 2, 12, 6) }
        val borderPaint = Paint().apply {
            color = Color.argb(110, 0, 255, 102)
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        canvas.drawRoundRect(
            boxPadX,
            boxTop - 24f * density,
            w - boxPadX,
            boxTop + scriptLines.size * lineH + 44f * density,
            14f * density,
            14f * density,
            boxPaint
        )
        canvas.drawRoundRect(
            boxPadX,
            boxTop - 24f * density,
            w - boxPadX,
            boxTop + scriptLines.size * lineH + 44f * density,
            14f * density,
            14f * density,
            borderPaint
        )

        // Progressive typewriter sequence
        val totalChars = scriptLines.sumOf { it.length }
        val revealProgress = ((elapsedMs - 220f) / 2050f).coerceIn(0f, 1f)
        var remainingChars = (revealProgress * totalChars).toInt()
        val cursorVisible = (elapsedMs / 280L) % 2L == 0L

        var cursorDrawn = false
        for ((idx, line) in scriptLines.withIndex()) {
            val ly = boxTop + idx * lineH + 8f * density
            val lx = boxPadX + 18f * density
            if (remainingChars <= 0) {
                if (!cursorDrawn && idx == 0) {
                    if (cursorVisible) canvas.drawText("█", lx, ly, terminalPaint)
                    cursorDrawn = true
                }
                break
            }
            val take = minOf(line.length, remainingChars)
            val slice = line.substring(0, take)
            remainingChars -= take
            val isActiveLine = remainingChars == 0 && idx < scriptLines.size - 1 ||
                (idx == scriptLines.size - 1 && remainingChars >= 0)
            val textToDraw = if (isActiveLine && cursorVisible && !cursorDrawn) {
                cursorDrawn = true
                "$slice█"
            } else {
                slice
            }
            canvas.drawText(textToDraw, lx, ly, terminalPaint)
        }

        canvas.drawText("TRACE // CONSTRUCT 1999 · TAP TO SKIP", boxPadX + 18f * density, boxTop + scriptLines.size * lineH + 24f * density, subPaint)
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }
}
