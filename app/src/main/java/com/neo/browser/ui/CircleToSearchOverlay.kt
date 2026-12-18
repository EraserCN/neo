package com.neo.browser.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * 类似 Google Circle to Search 的全屏圈选识图浮层：
 * 展示当前网页截图，支持手指圈选/框选任意区域后裁剪并回调。
 */
class CircleToSearchDialog(
    context: Context,
    private val screenshot: Bitmap,
    private val matrixMode: Boolean = false,
    private val onRegionSelected: (Bitmap) -> Unit
) : Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {

    init {
        val root = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val screenshotView = android.widget.ImageView(context).apply {
            setImageBitmap(screenshot)
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
        }
        root.addView(
            screenshotView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val scrimView = View(context).apply {
            setBackgroundColor(Color.argb(95, 0, 0, 0))
        }
        root.addView(
            scrimView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val canvasView = CircleCanvasView(context, screenshot) { rect ->
            val cropped = cropBitmap(screenshot, rect)
            dismiss()
            onRegionSelected(cropped)
        }
        root.addView(
            canvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val hint = TextView(context).apply {
            text = "用手指圈选或框选屏幕任意区域"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(36, 18, 36, 18)
            setBackgroundColor(Color.argb(170, 20, 24, 32))
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = 72 }
        )

        val btnClose = ImageButton(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setOnClickListener { dismiss() }
        }
        root.addView(
            btnClose,
            FrameLayout.LayoutParams(110, 110, Gravity.TOP or Gravity.END).apply {
                topMargin = 56
                rightMargin = 32
            }
        )

        val marquee = AppleGlowBorderView(context, matrixMode)
        root.addView(
            marquee,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
        window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
    }

    private fun cropBitmap(src: Bitmap, viewRect: RectF): Bitmap {
        val left = viewRect.left.toInt().coerceIn(0, max(0, src.width - 1))
        val top = viewRect.top.toInt().coerceIn(0, max(0, src.height - 1))
        val right = viewRect.right.toInt().coerceIn(left + 1, src.width)
        val bottom = viewRect.bottom.toInt().coerceIn(top + 1, src.height)
        return Bitmap.createBitmap(src, left, top, right - left, bottom - top)
    }

    private class CircleCanvasView(
        context: Context,
        private val screenshot: Bitmap,
        private val onSelectionComplete: (RectF) -> Unit
    ) : View(context) {

        private val path = Path()
        private val bounds = RectF()
        private var hasMoved = false
        private var downX = 0f
        private var downY = 0f

        private val scrimPaint = Paint().apply {
            color = Color.argb(95, 0, 0, 0)
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 24f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(110, 66, 133, 244)
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            strokePaint.shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(
                    Color.parseColor("#4285F4"),
                    Color.parseColor("#34A853"),
                    Color.parseColor("#FBBC05"),
                    Color.parseColor("#EA4335")
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!path.isEmpty) {
                canvas.drawPath(path, glowPaint)
                canvas.drawPath(path, strokePaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    path.reset()
                    downX = event.x
                    downY = event.y
                    hasMoved = false
                    path.moveTo(downX, downY)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.hypot(event.x - downX, event.y - downY) > 12f) {
                        hasMoved = true
                    }
                    path.lineTo(event.x, event.y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (width <= 0 || height <= 0) return true
                    val scaleX = screenshot.width.toFloat() / width.toFloat()
                    val scaleY = screenshot.height.toFloat() / height.toFloat()
                    val selected = if (hasMoved) {
                        path.computeBounds(bounds, true)
                        val pad = 24f
                        RectF(
                            max(0f, (bounds.left - pad) * scaleX),
                            max(0f, (bounds.top - pad) * scaleY),
                            min(screenshot.width.toFloat(), (bounds.right + pad) * scaleX),
                            min(screenshot.height.toFloat(), (bounds.bottom + pad) * scaleY)
                        )
                    } else {
                        val half = 140f
                        RectF(
                            max(0f, (downX - half) * scaleX),
                            max(0f, (downY - half) * scaleY),
                            min(screenshot.width.toFloat(), (downX + half) * scaleX),
                            min(screenshot.height.toFloat(), (downY + half) * scaleY)
                        )
                    }
                    onSelectionComplete(selected)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}

/**
 * Apple Intelligence 风格的流光跑马灯边框动画视图（纯 GPU 硬件加速多层溢光与折射，支持 Matrix 赛博绿）。
 */
class AppleGlowBorderView(
    context: Context,
    private val matrixMode: Boolean = false
) : View(context) {
    private var angle = 0f
    private val matrix = android.graphics.Matrix()
    private var shader: android.graphics.SweepGradient? = null

    private val outerBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 48f
        alpha = 42
    }

    private val midBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 28f
        alpha = 85
    }

    private val refractionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 16f
        alpha = 155
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        alpha = 255
    }

    private val animator = android.animation.ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2400L
        repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        alpha = 0f
        post {
            translationY = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
            animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(420L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                .start()
        }
        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val colors = if (matrixMode) {
                intArrayOf(
                    Color.parseColor("#00FF41"),
                    Color.parseColor("#00E676"),
                    Color.parseColor("#00FFAA"),
                    Color.parseColor("#10B981"),
                    Color.parseColor("#059669"),
                    Color.parseColor("#00FF41")
                )
            } else {
                intArrayOf(
                    Color.parseColor("#4285F4"),
                    Color.parseColor("#A855F7"),
                    Color.parseColor("#EC4899"),
                    Color.parseColor("#FBBC05"),
                    Color.parseColor("#34A853"),
                    Color.parseColor("#4285F4")
                )
            }
            shader = android.graphics.SweepGradient(w / 2f, h / 2f, colors, null)
            outerBloomPaint.shader = shader
            midBloomPaint.shader = shader
            refractionPaint.shader = shader
            borderPaint.shader = shader
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = shader ?: return
        matrix.setRotate(angle, width / 2f, height / 2f)
        s.setLocalMatrix(matrix)
        val rect = RectF(6f, 6f, width - 6f, height - 6f)
        canvas.drawRoundRect(rect, 38f, 38f, outerBloomPaint)
        canvas.drawRoundRect(rect, 38f, 38f, midBloomPaint)
        canvas.drawRoundRect(rect, 38f, 38f, refractionPaint)
        canvas.drawRoundRect(rect, 38f, 38f, borderPaint)
    }
}
