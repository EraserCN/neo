package com.neo.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Matrix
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
        Color.parseColor("#5E7BFF"),
        Color.parseColor("#38D4FF"),
        Color.parseColor("#FF9F43"),
        Color.parseColor("#FF5E7E")
    )

    private val density = resources.displayMetrics.density
    private val cornerRadius = 26f * density

    private val haloPaint1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloPaint2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloPaint3 = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val rect = RectF()
    private val shaderMatrix = Matrix()
    private var sweepGradient: SweepGradient? = null
    private var rotationAngle = 0f
    private var isStreaming = false

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            rotationAngle = it.animatedValue as Float
            invalidate()
        }
    }

    fun setStreaming(streaming: Boolean) {
        isStreaming = streaming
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
        if (width <= 0 || height <= 0) return

        shaderMatrix.setRotate(rotationAngle, width / 2f, height / 2f)
        gradient.setLocalMatrix(shaderMatrix)

        val intensity = if (isStreaming) 1f else 0.52f

        // Concentric hardware-accelerated Siri marquee glow strictly around popup bounds
        val inset1 = 2f * density
        rect.set(inset1, inset1, width - inset1, height - inset1)
        haloPaint1.shader = gradient
        haloPaint1.strokeWidth = 10f * density
        haloPaint1.alpha = (42 * intensity).toInt()
        canvas.drawRoundRect(rect, cornerRadius + 2f * density, cornerRadius + 2f * density, haloPaint1)

        val inset2 = 4.5f * density
        rect.set(inset2, inset2, width - inset2, height - inset2)
        haloPaint2.shader = gradient
        haloPaint2.strokeWidth = 6f * density
        haloPaint2.alpha = (90 * intensity).toInt()
        canvas.drawRoundRect(rect, cornerRadius + density, cornerRadius + density, haloPaint2)

        val inset3 = 6.5f * density
        rect.set(inset3, inset3, width - inset3, height - inset3)
        haloPaint3.shader = gradient
        haloPaint3.strokeWidth = 3.5f * density
        haloPaint3.alpha = (160 * intensity).toInt()
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, haloPaint3)

        val insetCore = 8f * density
        rect.set(insetCore, insetCore, width - insetCore, height - insetCore)
        corePaint.shader = gradient
        corePaint.strokeWidth = 2.2f * density
        corePaint.alpha = (255 * intensity).toInt()
        canvas.drawRoundRect(rect, cornerRadius - density, cornerRadius - density, corePaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
