package com.neo.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.roundToInt
import kotlin.random.Random

/** Decorative sibling behind the engine pill. This view never handles touch events. */
class PixelRabbitView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private val paint = Paint().apply { isFilterBitmap = false }
    private val viewport = Rect()
    private val density = resources.displayMetrics.density
    private var visible = false
    private var running = false
    private var position = 0.22f
    private var facingRight = true
    private var run: RabbitRun? = null
    private var startedAt = 0L

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        updatePlayback()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        updatePlayback()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updatePlayback()
    }

    override fun onDetachedFromWindow() {
        visible = false
        updatePlayback()
        super.onDetachedFromWindow()
    }

    fun updatePlayback() {
        val play = visible && hasWindowFocus() && ValueAnimator.areAnimatorsEnabled() &&
            width > 0 && getLocalVisibleRect(viewport)
        if (running == play) return
        running = play
        if (play) {
            postDelayed(step, 650L)
        } else {
            removeCallbacks(step)
            run = null
            invalidate()
        }
    }

    // No redraws during the random pauses between runs.
    private val step = object : Runnable {
        override fun run() {
            updatePlayback()
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val motion = run ?: RabbitRun(position, travel() / density).also {
                run = it
                facingRight = it.facingRight
                startedAt = now
            }
            val elapsed = now - startedAt
            motion.advance(elapsed)
            position = motion.position
            if (elapsed >= motion.durationMs) run = null
            invalidate()
            postDelayed(this, if (run == null) Random.nextLong(1200L, 3900L) else 40L)
        }
    }

    private fun pixel() = (height / 21f).roundToInt().coerceAtLeast(1)
    private fun travel() = (width - 22 * pixel()).coerceAtLeast(0)

    override fun onDraw(canvas: Canvas) {
        val pixel = pixel().toFloat()
        val x = (position * travel()).roundToInt() + pixel
        val y = height - (17f + 4f * (run?.lift ?: 0f)) * pixel
        canvas.save()
        canvas.translate(if (facingRight) x else x + 20f * pixel, y.roundToInt().toFloat())
        canvas.scale(if (facingRight) pixel else -pixel, pixel)
        canvas.drawBitmap(frames[run?.pose ?: 0], 0f, 0f, paint)
        canvas.restore()
    }

    companion object {
        private fun sprite(vararg lines: String): Bitmap {
            val bitmap = Bitmap.createBitmap(20, 16, Bitmap.Config.ARGB_8888)
            bitmap.density = Bitmap.DENSITY_NONE
            lines.forEachIndexed { y, row ->
                row.forEachIndexed pixel@{ x, c ->
                    val color = when (c) {
                        '#' -> 0xFF293747.toInt()
                        'W' -> 0xFFFFFFFF.toInt()
                        's' -> 0xFFC6DAE2.toInt()
                        'p' -> 0xFFFFA6B2.toInt()
                        else -> return@pixel
                    }
                    bitmap.setPixel(x, y, color)
                }
            }
            return bitmap
        }

        // Right-facing rest, crouch, extension and landing. Keep the paws on row 16.
        private val frames by lazy {
            arrayOf(
                sprite(
                    "........##..##",
                    ".......#WW##WW#",
                    ".......#Wp##pW#",
                    ".......#Wp##pW#",
                    "........#Wp#pW#",
                    "........#WWWWW##",
                    ".......#WWWWWWWW#",
                    ".....##WWWWWWW#W#",
                    "....#WWWWWWWWW#WW#",
                    "...#WWWWWWWWpWWWp#",
                    ".###WWWWWWsWWWWW#",
                    "#WW#WWWWWWWsW###",
                    "#Ws#WWWWWWWsW#",
                    ".##sWWWWsWWsW#",
                    "....#sssWW#sWW#",
                    ".....#####.###"
                ),
                sprite(
                    "", "", "",
                    "......###..###",
                    "......#WW##WW#",
                    ".......#ppW#pW#",
                    "........#WWWWW##",
                    ".....###WWWWWWWW#",
                    "....#WWWWWWWWW#W#",
                    "..##WWWWWWWWWW#WW#",
                    ".#W#WWWWWWWWpWWWp#",
                    ".#s#WWWWWWWsWWWW#",
                    "..#WWWWWWWWsW###",
                    "...#sWWWWWWsWW#",
                    "....#ssWW##ssWW#",
                    ".....####..####"
                ),
                sprite(
                    "", "", "", "",
                    "......####.###",
                    "......#WWW##WW#",
                    ".......#ppWWppW##",
                    ".....###WWWWWWWWW#",
                    ".####WWWWWWWWWW#W#",
                    "#WW#WWWWWWWWWWW#WW#",
                    "#ssWWWWWWWWWWpWWWp#",
                    ".##WWWWWWWWsWWWWW#",
                    "..#WWs####ssWWW##",
                    ".#Ws#.....###sWWW#",
                    ".###.........####", ""
                ),
                sprite(
                    "", "",
                    "........###",
                    ".......#WWW#.##",
                    "........#ppW#WW#",
                    ".........#Wp#pW#",
                    "..........#WWWW##",
                    "...##.####WWWWWWW#",
                    "..#WW#WWWWWWWWW#W#",
                    "..#ssWWWWWWWWWW#WW#",
                    "...#WWWWWWWWWpWWWp#",
                    "...#WWWWWWWsWWWWW#",
                    "....#sWWWWssWW###",
                    ".....#sWW###sW#",
                    "......###...#sWW#",
                    ".............###"
                )
            )
        }
    }
}
