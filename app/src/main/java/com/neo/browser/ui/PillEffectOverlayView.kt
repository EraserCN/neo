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
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Full-screen non-interactive overlay rendering celebratory confetti in standard mode
 * and overflowing code-corruption glitch streams in Matrix Mode when the homepage pill is tapped.
 */
class PillEffectOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private enum class Mode { NONE, CONFETTI, CODE_OVERFLOW }

    private data class ConfettiPiece(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var w: Float,
        var h: Float,
        var angle: Float,
        var spin: Float,
        var color: Int,
        var isCircle: Boolean
    )

    private data class CodeToken(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        val text: String,
        val color: Int,
        val sizePx: Float
    )

    private data class GlitchTear(
        val top: Float,
        val height: Float,
        val left: Float,
        val right: Float,
        val color: Int
    )

    private var mode = Mode.NONE
    private var progress = 0f
    private var animator: ValueAnimator? = null

    private val confettiList = mutableListOf<ConfettiPiece>()
    private val codeTokens = mutableListOf<CodeToken>()
    private val glitchTears = mutableListOf<GlitchTear>()

    private val confettiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }
    private val tearPaint = Paint()

    private val overflowLiterals = arrayOf(
        "0xDEAD_BEEF", "CORE_OVERFLOW", "0x00FF66", "SEGFAULT",
        "SYS_BREACH", "STACK_DUMP", "MEM_LEAK!", "01101101",
        "TRACE://1999", "ERR_MATRIX", "アイウエオ", "カキクケコ"
    )

    fun launchConfetti(originX: Float, originY: Float, isRedPill: Boolean) {
        animator?.cancel()
        confettiList.clear()
        codeTokens.clear()
        glitchTears.clear()
        mode = Mode.CONFETTI
        visibility = VISIBLE

        val palette = if (isRedPill) {
            intArrayOf(
                Color.parseColor("#EB0028"),
                Color.parseColor("#FF4D6D"),
                Color.parseColor("#FBBF24"),
                Color.parseColor("#34D399"),
                Color.parseColor("#60A5FA"),
                Color.parseColor("#FFFFFF")
            )
        } else {
            intArrayOf(
                Color.parseColor("#1677FF"),
                Color.parseColor("#38BDF8"),
                Color.parseColor("#FBBF24"),
                Color.parseColor("#34D399"),
                Color.parseColor("#FB7185"),
                Color.parseColor("#FFFFFF")
            )
        }

        repeat(42) {
            val deg = Random.nextDouble(-160.0, -20.0)
            val rad = Math.toRadians(deg)
            val speed = (5.5f + Random.nextFloat() * 11.5f) * density
            confettiList.add(
                ConfettiPiece(
                    x = originX + (Random.nextFloat() - 0.5f) * 18f * density,
                    y = originY,
                    vx = (cos(rad) * speed).toFloat(),
                    vy = (sin(rad) * speed).toFloat(),
                    w = (4.5f + Random.nextFloat() * 5.5f) * density,
                    h = (2.5f + Random.nextFloat() * 3.5f) * density,
                    angle = Random.nextFloat() * 360f,
                    spin = (Random.nextFloat() - 0.5f) * 18f,
                    color = palette[Random.nextInt(palette.size)],
                    isCircle = Random.nextInt(4) == 0
                )
            )
        }

        startAnimator(durationMs = 1150L) {
            val gravity = 0.42f * density
            for (p in confettiList) {
                p.vx *= 0.985f
                p.vy += gravity
                p.x += p.vx
                p.y += p.vy
                p.angle += p.spin
            }
        }
    }

    fun launchCodeOverflow(originX: Float, originY: Float, isRedPill: Boolean) {
        animator?.cancel()
        confettiList.clear()
        codeTokens.clear()
        glitchTears.clear()
        mode = Mode.CODE_OVERFLOW
        visibility = VISIBLE

        val accent = if (isRedPill) Color.parseColor("#FF0055") else Color.parseColor("#00F0FF")
        val green = Color.parseColor("#00FF66")
        val mint = Color.parseColor("#E2FFEC")

        repeat(24) { idx ->
            val deg = Random.nextDouble(-175.0, 10.0)
            val rad = Math.toRadians(deg)
            val speed = (3.5f + Random.nextFloat() * 9.0f) * density
            val color = when {
                idx % 5 == 0 -> accent
                idx % 4 == 0 -> mint
                else -> green
            }
            codeTokens.add(
                CodeToken(
                    x = originX + (Random.nextFloat() - 0.5f) * 44f * density,
                    y = originY + (Random.nextFloat() - 0.5f) * 14f * density,
                    vx = (cos(rad) * speed).toFloat(),
                    vy = (sin(rad) * speed).toFloat() - 1.5f * density,
                    text = overflowLiterals[Random.nextInt(overflowLiterals.size)],
                    color = color,
                    sizePx = (10f + Random.nextFloat() * 3.5f) * density
                )
            )
        }

        val w = width.toFloat().coerceAtLeast(320f * density)
        repeat(7) {
            val top = (originY + (Random.nextFloat() - 0.5f) * 260f * density).coerceIn(0f, height.toFloat())
            val h = (2f + Random.nextFloat() * 7f) * density
            val l = Random.nextFloat() * w * 0.45f
            val r = (l + w * (0.25f + Random.nextFloat() * 0.65f)).coerceAtMost(w)
            glitchTears.add(
                GlitchTear(
                    top = top,
                    height = h,
                    left = l,
                    right = r,
                    color = if (it % 2 == 0) accent else green
                )
            )
        }

        startAnimator(durationMs = 980L) {
            val gravity = 0.28f * density
            for (c in codeTokens) {
                c.vx *= 0.96f
                c.vy += gravity
                c.x += c.vx
                c.y += c.vy
            }
        }
    }

    private fun startAnimator(durationMs: Long, stepPhysics: () -> Unit) {
        progress = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                progress = anim.animatedValue as Float
                stepPhysics()
                invalidate()
                if (progress >= 1f) {
                    mode = Mode.NONE
                    visibility = GONE
                }
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == Mode.NONE) return

        val fadeAlpha = ((1f - (progress - 0.55f).coerceAtLeast(0f) / 0.45f) * 255f)
            .toInt()
            .coerceIn(0, 255)

        if (mode == Mode.CONFETTI) {
            for (p in confettiList) {
                confettiPaint.color = p.color
                confettiPaint.alpha = fadeAlpha
                val save = canvas.save()
                canvas.translate(p.x, p.y)
                canvas.rotate(p.angle)
                if (p.isCircle) {
                    canvas.drawCircle(0f, 0f, p.h * 0.8f, confettiPaint)
                } else {
                    canvas.drawRect(-p.w * 0.5f, -p.h * 0.5f, p.w * 0.5f, p.h * 0.5f, confettiPaint)
                }
                canvas.restoreToCount(save)
            }
        } else if (mode == Mode.CODE_OVERFLOW) {
            if (progress < 0.38f) {
                val tearAlpha = ((1f - progress / 0.38f) * 115f).toInt().coerceIn(0, 115)
                for (t in glitchTears) {
                    tearPaint.color = t.color
                    tearPaint.alpha = tearAlpha
                    canvas.drawRect(t.left, t.top, t.right, t.top + t.height, tearPaint)
                }
            }
            for (c in codeTokens) {
                codePaint.color = c.color
                codePaint.alpha = fadeAlpha
                codePaint.textSize = c.sizePx
                canvas.drawText(c.text, c.x, c.y, codePaint)
            }
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
