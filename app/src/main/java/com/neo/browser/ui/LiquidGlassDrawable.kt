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
import kotlin.math.roundToInt

/**
 * Multi-layered translucent Liquid Glass surface with continuous opacity control (0-100%),
 * upper specular sheen, diagonal refractive rim lighting, and Matrix Mode fallback.
 * In `flat` mode (top bar fused with the status bar) all four corners are square and the
 * rim stroke is omitted, so the surface reads as one seamless band with no visible edges.
 */
class LiquidGlassDrawable(
    private val context: Context,
    private val cornerDp: Float = 28f,
    private val isInnerPill: Boolean = false,
    private val isMatrixTheme: Boolean = false,
    private val opacityPercent: Int = 80,
    private val flat: Boolean = false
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
    private val rimPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }

    private fun scaleAlpha(baseAlpha: Int, minFactor: Float = 0f): Int {
        val t = (opacityPercent.coerceIn(0, 100) / 100f).coerceAtLeast(minFactor)
        return (baseAlpha * t).roundToInt().coerceIn(0, 255)
    }

    /**
     * 底栏填充不透明度：在用户设定的透明度基础上叠加 55% 下限，
     * 避免低透明度设置下网页内容透出导致底栏图标/文字难以辨认（底栏可读性）。
     * 滑杆仍可控制顶部高光与边框强度以及 55%~100% 区间的填充浓度。
     */
    private fun fillAlpha(baseAlpha: Int): Int {
        val t = (opacityPercent.coerceIn(0, 100) / 100f).coerceAtLeast(0.55f)
        return (baseAlpha * t).roundToInt().coerceIn(0, 255)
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

        val r = if (flat) 0f else cornerPx
        buildCornerPath(clipPath, rectF, r, r, r, r)
        val innerCorner = (cornerPx - strokePx * 0.5f).coerceAtLeast(0f)
        val innerR = if (flat) 0f else innerCorner
        buildCornerPath(rimPath, strokeRectF, innerR, innerR, innerR, innerR)

        val dark = isDarkUi
        val (fillColors, sheenColors, rimColors) = when {
            isMatrixTheme && isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(235), 12, 46, 26),
                    Color.argb(fillAlpha(212), 7, 30, 17),
                    Color.argb(fillAlpha(230), 10, 40, 22)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(55), 0, 255, 102),
                    Color.argb(0, 0, 255, 102)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(185, 0.25f), 0, 255, 102),
                    Color.argb(scaleAlpha(75, 0.25f), 0, 196, 82),
                    Color.argb(scaleAlpha(145, 0.25f), 0, 255, 102)
                )
            )

            isMatrixTheme -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(255), 7, 30, 17),
                    Color.argb(fillAlpha(242), 4, 20, 11),
                    Color.argb(fillAlpha(255), 6, 26, 15)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(64), 0, 255, 102),
                    Color.argb(0, 0, 255, 102)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(215, 0.30f), 0, 255, 102),
                    Color.argb(scaleAlpha(90, 0.30f), 0, 176, 72),
                    Color.argb(scaleAlpha(175, 0.30f), 0, 255, 102)
                )
            )

            dark && isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(235), 42, 48, 58),
                    Color.argb(fillAlpha(212), 33, 38, 47),
                    Color.argb(fillAlpha(232), 40, 45, 55)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(45), 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(135, 0.28f), 255, 255, 255),
                    Color.argb(scaleAlpha(58, 0.25f), 130, 145, 165),
                    Color.argb(scaleAlpha(108, 0.28f), 255, 255, 255)
                )
            )

            dark -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(255), 30, 34, 42),
                    Color.argb(fillAlpha(245), 23, 27, 34),
                    Color.argb(fillAlpha(255), 28, 32, 40)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(52), 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(155, 0.30f), 255, 255, 255),
                    Color.argb(scaleAlpha(64, 0.25f), 120, 132, 150),
                    Color.argb(scaleAlpha(118, 0.30f), 255, 255, 255)
                )
            )

            isInnerPill -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(220), 234, 239, 247),
                    Color.argb(fillAlpha(196), 224, 230, 241),
                    Color.argb(fillAlpha(218), 244, 247, 252)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(108), 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(220, 0.30f), 255, 255, 255),
                    Color.argb(scaleAlpha(122, 0.28f), 160, 172, 190),
                    Color.argb(scaleAlpha(192, 0.30f), 255, 255, 255)
                )
            )

            else -> Triple(
                intArrayOf(
                    Color.argb(fillAlpha(255), 252, 253, 255),
                    Color.argb(fillAlpha(242), 238, 242, 249),
                    Color.argb(fillAlpha(255), 248, 250, 255)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(142), 255, 255, 255),
                    Color.argb(0, 255, 255, 255)
                ),
                intArrayOf(
                    Color.argb(scaleAlpha(245, 0.35f), 255, 255, 255),
                    Color.argb(scaleAlpha(138, 0.32f), 162, 175, 195),
                    Color.argb(scaleAlpha(220, 0.35f), 255, 255, 255)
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

    /** 构建四角独立圆角的矩形路径（tl/tr/br/bl 为各角半径）；flat 模式下四角均为直角。 */
    private fun buildCornerPath(path: Path, rect: RectF, tl: Float, tr: Float, br: Float, bl: Float) {
        path.reset()
        path.moveTo(rect.left + tl, rect.top)
        path.lineTo(rect.right - tr, rect.top)
        if (tr > 0f) path.arcTo(
            RectF(rect.right - 2f * tr, rect.top, rect.right, rect.top + 2f * tr),
            -90f,
            90f
        ) else path.lineTo(rect.right, rect.top)
        path.lineTo(rect.right, rect.bottom - br)
        if (br > 0f) path.arcTo(
            RectF(rect.right - 2f * br, rect.bottom - 2f * br, rect.right, rect.bottom),
            0f,
            90f
        ) else path.lineTo(rect.right, rect.bottom)
        path.lineTo(rect.left + bl, rect.bottom)
        if (bl > 0f) path.arcTo(
            RectF(rect.left, rect.bottom - 2f * bl, rect.left + 2f * bl, rect.bottom),
            90f,
            90f
        ) else path.lineTo(rect.left, rect.bottom)
        path.lineTo(rect.left, rect.top + tl)
        if (tl > 0f) path.arcTo(
            RectF(rect.left, rect.top, rect.left + 2f * tl, rect.top + 2f * tl),
            180f,
            90f
        ) else path.lineTo(rect.left, rect.top)
        path.close()
    }

    override fun draw(canvas: Canvas) {
        if (rectF.isEmpty) return
        val save = canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawPath(clipPath, fillPaint)
        canvas.drawRect(sheenRectF, sheenPaint)
        canvas.restoreToCount(save)

        if (!flat) canvas.drawPath(rimPath, rimPaint)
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

    override fun getOutline(outline: android.graphics.Outline) {
        if (flat) outline.setRect(bounds) else outline.setRoundRect(bounds, cornerPx)
    }
}
