package com.neo.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

class AppleIntelligenceGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val colors = intArrayOf(
        Color.parseColor("#FF5E7E"),
        Color.parseColor("#C86DD7"),
        Color.parseColor("#6C7BFF"),
        Color.parseColor("#38D4FF"),
        Color.parseColor("#FFB36B"),
        Color.parseColor("#FF5E7E")
    )

    private val density = resources.displayMetrics.density
    private val cornerRadius = 28f * density

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f * density
        maskFilter = BlurMaskFilter(10f * density, BlurMaskFilter.Blur.NORMAL)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
    }

    private val rect = RectF()
    private val shaderMatrix = Matrix()
    private var sweepGradient: SweepGradient? = null
    private var rotationAngle = 0f
    private var isStreaming = false

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            rotationAngle = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setStreaming(streaming: Boolean) {
        isStreaming = streaming
        outerGlowPaint.alpha = if (streaming) 190 else 95
        borderPaint.alpha = if (streaming) 255 else 160
        if (streaming) {
            if (!animator.isRunning) animator.start()
        } else {
            animator.cancel()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            sweepGradient = SweepGradient(w / 2f, h / 2f, colors, null)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gradient = sweepGradient ?: return
        val inset = 8f * density
        rect.set(inset, inset, width - inset, height - inset)

        shaderMatrix.setRotate(rotationAngle, width / 2f, height / 2f)
        gradient.setLocalMatrix(shaderMatrix)

        outerGlowPaint.shader = gradient
        borderPaint.shader = gradient

        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, outerGlowPaint)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
