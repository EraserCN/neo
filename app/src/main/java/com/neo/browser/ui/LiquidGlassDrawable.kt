package com.neo.browser.ui

import android.content.Context
import android.content.res.Configuration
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
 * refractive rim lighting, adaptive light/dark glass contrast, zero drop shadow, and
 * Matrix Mode obsidian-emerald styling.
 */
class LiquidGlassDrawable(
    private val context: Context,
    private val cornerDp: Float = 28f,
    private val isInnerPill: Boolean = false,
    private val isMatrixTheme: Boolean = false
) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val cornerPx = cornerDp * density
    private val strokePx = (if (isInnerPill) 0.9f else 1.2f) * density
    private val isDarkUi: Boolean
        get() = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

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

        val dark = isDarkUi
        val (fillColors, sheenColors, rimColors) = when {
            isMatrixTheme && isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(210, 12, 46, 26),
                    Color.argb(190, 7, 30, 17),
                    Color.argb(206, 10, 40, 22)
                ),
                intArrayOf(
                    Color.argb(48, 0, 255, 102),
                    Color.argb(0, 0, 255, 102)
                ),
                intArrayOf(
                    Color.argb(150, 0, 255, 102),
                    Color.argb(54, 0, 196, 82),
                    Color.argb(115, 0, 255, 102)
                )
            )
            isMatrixTheme -> Triple(
                intArrayOf(
                    Color.argb(232, 7, 30, 17),
                    Color.argb(218, 4, 20, 11),
                    Color.argb(230, 6, 26, 15)
                ),
                intArrayOf(
                    Color.argb(56, 0, 255, 102),
                    Color.argb(0, 0, 255, 102)
                ),
                intArrayOf(
                    Color.argb(185, 0, 255, 102),
                    Color.argb(68, 0, 176, 72),
                    Color.argb(145, 0, 255, 102)
                )
            )
            dark && isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(205, 42, 48, 58),
                    Color.argb(186, 33, 38, 47),
                    Color.argb(204, 40, 45, 55)
                ),
                intArrayOf(
                    Color.argb(38, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(112, 255, 255, 255),
                    Color.argb(42, 130, 145, 165),
                    Color.argb(88, 255, 255, 255)
                )
            )
            dark -> Triple(
                intArrayOf(
                    Color.argb(234, 30, 34, 42),
                    Color.argb(218, 23, 27, 34),
                    Color.argb(232, 28, 32, 40)
                ),
                intArrayOf(
                    Color.argb(44, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(128, 255, 255, 255),
                    Color.argb(48, 120, 132, 150),
                    Color.argb(96, 255, 255, 255)
                )
            )
            isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(185, 234, 239, 247),
                    Color.argb(165, 224, 230, 241),
                    Color.argb(184, 244, 247, 252)
                ),
                intArrayOf(
                    Color.argb(96, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(210, 255, 255, 255),
                    Color.argb(96, 160, 172, 190),
                    Color.argb(175, 255, 255, 255)
                )
            )
            else -> Triple(
                intArrayOf(
                    Color.argb(236, 252, 253, 255),
                    Color.argb(214, 238, 242, 249),
                    Color.argb(232, 248, 250, 255)
                ),
                intArrayOf(
                    Color.argb(132, 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(245, 255, 255, 255),
                    Color.argb(118, 172, 184, 202),
                    Color.argb(215, 255, 255, 255)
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
