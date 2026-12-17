package com.neo.browser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Multi-layered translucent Liquid Glass surface with upper specular sheen and diagonal
 * refractive rim lighting, zero drop shadow, and Matrix HUD fallback styling.
 */
class LiquidGlassDrawable(
    private val context: Context,
    private val cornerDp: Float = 28f,
    private val isInnerPill: Boolean = false,
    private val isMatrixTheme: Boolean = false
) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val cornerPx = cornerDp * density
    private val strokePx = (if (isInnerPill) 0.8f else 1.15f) * density

    private val rectF = RectF()
    private val strokeRectF = RectF()
    private val sheenRectF = RectF()
    private val clipPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        rectF.set(bounds)
        val halfStroke = strokePx * 0.5f
        strokeRectF.set(
            bounds.left + halfStroke,
            bounds.top + halfStroke,
            bounds.right - halfStroke,
            bounds.bottom - halfStroke
        )
        sheenRectF.set(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.top + h * 0.48f
        )

        clipPath.reset()
        clipPath.addRoundRect(rectF, cornerPx, cornerPx, Path.Direction.CW)

        val (fillColors, sheenColors, rimColors) = when {
            isMatrixTheme && isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(176, 13, 44, 52),
                    Color.argb(150, 8, 28, 34),
                    Color.argb(172, 10, 36, 44)
                ),
                intArrayOf(
                    Color.argb(46, 0, 255, 209),
                    Color.argb(0, 0, 255, 209)
                ),
                intArrayOf(
                    Color.argb(128, 0, 255, 209),
                    Color.argb(42, 0, 204, 172),
                    Color.argb(96, 0, 255, 209)
                )
            )
            isMatrixTheme -> Triple(
                intArrayOf(
                    Color.argb(214, 10, 34, 40),
                    Color.argb(196, 6, 22, 27),
                    Color.argb(212, 8, 29, 35)
                ),
                intArrayOf(
                    Color.argb(56, 0, 255, 209),
                    Color.argb(0, 0, 255, 209)
                ),
                intArrayOf(
                    Color.argb(165, 0, 255, 209),
                    Color.argb(52, 0, 180, 150),
                    Color.argb(125, 0, 255, 209)
                )
            )
            isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(136, 232, 236, 244),
                    Color.argb(112, 220, 226, 237),
                    Color.argb(134, 244, 247, 252)
                ),
                intArrayOf(
                    Color.argb(88, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(170, 255, 255, 255),
                    Color.argb(48, 176, 186, 202),
                    Color.argb(135, 255, 255, 255)
                )
            )
            else -> Triple(
                intArrayOf(
                    Color.argb(216, 252, 253, 255),
                    Color.argb(184, 236, 240, 248),
                    Color.argb(210, 249, 251, 255)
                ),
                intArrayOf(
                    Color.argb(120, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(242, 255, 255, 255),
                    Color.argb(86, 182, 192, 208),
                    Color.argb(200, 255, 255, 255)
                )
            )
        }

        fillPaint.shader = LinearGradient(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.left.toFloat(),
            bounds.bottom.toFloat(),
            fillColors,
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )

        sheenPaint.shader = LinearGradient(
            sheenRectF.left,
            sheenRectF.top,
            sheenRectF.left,
            sheenRectF.bottom,
            sheenColors,
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        rimPaint.shader = LinearGradient(
            bounds.left.toFloat(),
            bounds.top.toFloat(),
            bounds.right.toFloat(),
            bounds.bottom.toFloat(),
            rimColors,
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        if (rectF.isEmpty) return
        val save = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRoundRect(rectF, cornerPx, cornerPx, fillPaint)
        canvas.drawRect(sheenRectF, sheenPaint)
        canvas.restoreToCount(save)

        val innerCorner = (cornerPx - strokePx * 0.5f).coerceAtLeast(0f)
        canvas.drawRoundRect(strokeRectF, innerCorner, innerCorner, rimPaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        sheenPaint.alpha = alpha
        rimPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        sheenPaint.colorFilter = colorFilter
        rimPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
