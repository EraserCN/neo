package com.neo.browser.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.google.android.material.tabs.TabLayout
import kotlin.math.abs

/**
 * Container allowing smooth horizontal swipe gestures to switch between TabLayout pages.
 */
class SwipeSwitchFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var boundTabLayout: TabLayout? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeThresholdPx = 52f * resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var lastDx = 0f
    private var isSwiping = false

    fun bindTabLayout(tabLayout: TabLayout, @Suppress("UNUSED_PARAMETER") animateView: View? = null) {
        boundTabLayout = tabLayout
    }

    private fun setContentOffset(tx: Float, alphaVal: Float = 1f) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.animate().cancel()
            child.translationX = tx
            child.alpha = alphaVal
        }
    }

    private fun animateContentToRest(fromOffset: Float? = null) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (fromOffset != null) {
                child.translationX = fromOffset
                child.alpha = 0.72f
            }
            child.animate().translationX(0f).alpha(1f).setDuration(170).start()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val tabLayout = boundTabLayout ?: return super.onInterceptTouchEvent(ev)
        if (tabLayout.tabCount <= 1) return super.onInterceptTouchEvent(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                lastDx = 0f
                isSwiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (!isSwiping && abs(dx) > touchSlop * 1.2f && abs(dx) > abs(dy) * 1.4f) {
                    isSwiping = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isSwiping = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tabLayout = boundTabLayout ?: return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastDx = 0f
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!isSwiping && abs(dx) > touchSlop * 1.2f && abs(dx) > abs(dy) * 1.4f) {
                    isSwiping = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isSwiping) {
                    lastDx = dx
                    val cur = tabLayout.selectedTabPosition
                    val atEdge = (dx > 0f && cur <= 0) || (dx < 0f && cur >= tabLayout.tabCount - 1)
                    val factor = if (atEdge) 0.12f else 0.28f
                    setContentOffset((dx * factor).coerceIn(-120f, 120f))
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isSwiping) {
                    val cur = tabLayout.selectedTabPosition
                    val count = tabLayout.tabCount
                    val next = when {
                        lastDx < -swipeThresholdPx && cur in 0 until count - 1 -> cur + 1
                        lastDx > swipeThresholdPx && cur > 0 -> cur - 1
                        else -> -1
                    }
                    if (next >= 0) {
                        HapticHelper.tick(this)
                        tabLayout.getTabAt(next)?.select()
                        val enterOffset = if (next > cur) 54f * resources.displayMetrics.density
                        else -54f * resources.displayMetrics.density
                        animateContentToRest(enterOffset)
                    } else {
                        animateContentToRest()
                    }
                    isSwiping = false
                    lastDx = 0f
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
