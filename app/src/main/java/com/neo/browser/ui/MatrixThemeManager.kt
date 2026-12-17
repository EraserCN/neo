package com.neo.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.neo.browser.R

object MatrixThemeManager {

    val BG_CANVAS: Int = Color.parseColor("#041012")
    val BG_CARD: Int = Color.parseColor("#081C20")
    val BG_CARD_ALT: Int = Color.parseColor("#0A2227")
    val BG_PILL: Int = Color.parseColor("#0D2C32")
    val BORDER_CYAN: Int = Color.parseColor("#4700FFD1")
    val BORDER_CARD: Int = Color.parseColor("#3000E5B8")
    val ACCENT_CYAN: Int = Color.parseColor("#00FFD1")
    val ACCENT_GREEN: Int = Color.parseColor("#00E676")
    val ACCENT_ALERT: Int = Color.parseColor("#FF2E63")
    val TEXT_PRIMARY: Int = Color.parseColor("#E6FFF9")
    val TEXT_SECONDARY: Int = Color.parseColor("#7FD6C8")
    val DIVIDER: Int = Color.parseColor("#1D4B52")

    fun createHudCardDrawable(
        context: Context,
        cornerDp: Float = 20f,
        fillColor: Int = BG_CARD,
        strokeColor: Int = BORDER_CARD,
        strokeDp: Float = 1f
    ): GradientDrawable {
        val d = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerDp * d
            setColor(fillColor)
            setStroke((strokeDp * d).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    fun applyCardColors(
        view: View,
        enabled: Boolean,
        normalDrawableRes: Int,
        cornerDp: Float = 20f,
        fillColor: Int = BG_CARD,
        strokeColor: Int = BORDER_CARD
    ) {
        view.backgroundTintList = null
        if (enabled) {
            view.background = createHudCardDrawable(
                view.context,
                cornerDp = cornerDp,
                fillColor = fillColor,
                strokeColor = strokeColor
            )
        } else {
            view.background = ContextCompat.getDrawable(view.context, normalDrawableRes)
        }
    }

    /**
     * Recursively updates TextViews, ImageViews, and dividers inside a container
     * so contrast stays razor-sharp in Matrix Retro-Futuristic mode.
     */
    fun applyReadableContrastTree(
        root: View,
        enabled: Boolean,
        skipIds: Set<Int> = emptySet(),
        dividerIds: Set<Int> = emptySet()
    ) {
        if (skipIds.contains(root.id)) return
        val ctx = root.context
        if (dividerIds.contains(root.id) || (root.javaClass == View::class.java && root.layoutParams?.height in 1..4)) {
            if (root.id == View.NO_ID && (root.layoutParams?.height ?: 99) <= 4) {
                root.setBackgroundColor(
                    if (enabled) DIVIDER else ContextCompat.getColor(ctx, R.color.neo_divider)
                )
            }
            return
        }

        when (root) {
            is TextView -> {
                if (enabled) {
                    val isMuted = root.textSize < 13.5f * ctx.resources.displayMetrics.scaledDensity
                    root.setTextColor(if (isMuted) TEXT_SECONDARY else TEXT_PRIMARY)
                } else {
                    val isMuted = root.textSize < 13.5f * ctx.resources.displayMetrics.scaledDensity
                    root.setTextColor(
                        ContextCompat.getColor(
                            ctx,
                            if (isMuted) R.color.neo_on_surface_muted else R.color.neo_on_surface
                        )
                    )
                }
            }
            is ImageButton -> {
                root.imageTintList = ColorStateList.valueOf(
                    if (enabled) ACCENT_CYAN else ContextCompat.getColor(ctx, R.color.neo_on_surface)
                )
            }
            is ImageView -> {
                if (root.imageTintList != null) {
                    root.imageTintList = ColorStateList.valueOf(
                        if (enabled) ACCENT_CYAN else ContextCompat.getColor(ctx, R.color.neo_on_surface)
                    )
                }
            }
        }

        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyReadableContrastTree(root.getChildAt(i), enabled, skipIds, dividerIds)
            }
        }
    }

    fun applySubActivityTheme(
        root: ViewGroup,
        enabled: Boolean,
        toolbar: com.google.android.material.appbar.MaterialToolbar? = null
    ) {
        val ctx = root.context
        root.setBackgroundColor(
            if (enabled) BG_CANVAS else ContextCompat.getColor(ctx, R.color.neo_surface)
        )
        toolbar?.navigationIcon?.setTint(
            if (enabled) ACCENT_CYAN else ContextCompat.getColor(ctx, R.color.neo_on_surface)
        )
        recolorSettingsHierarchy(root, enabled)
    }

    private fun recolorSettingsHierarchy(view: View, enabled: Boolean) {
        val ctx = view.context
        if (view is ViewGroup && view.id != R.id.toolbar) {
            // Card containers typically have paddingHorizontal or bg_card; check if background was bg_card or GradientDrawable
            if (view.background is GradientDrawable &&
                view !is com.google.android.material.materialswitch.MaterialSwitch &&
                view !is com.google.android.material.button.MaterialButton &&
                view.id != R.id.toolbar
            ) {
                view.backgroundTintList = null
                if (enabled) {
                    view.background = createHudCardDrawable(ctx)
                } else {
                    view.background = ContextCompat.getDrawable(ctx, R.drawable.bg_card)
                }
            }
        }
        when {
            view is com.google.android.material.button.MaterialButton -> Unit
            view is com.google.android.material.materialswitch.MaterialSwitch -> Unit
            view.id == R.id.tvAboutVersion -> {
                if (view is TextView) {
                    view.setTextColor(
                        if (enabled) ACCENT_CYAN else ContextCompat.getColor(ctx, R.color.neo_primary)
                    )
                }
            }
            view is TextView -> {
                val sp = view.textSize / ctx.resources.displayMetrics.scaledDensity
                val color = if (enabled) {
                    if (sp <= 13.2f) TEXT_SECONDARY else TEXT_PRIMARY
                } else {
                    ContextCompat.getColor(
                        ctx,
                        if (sp <= 13.2f) R.color.neo_on_surface_muted else R.color.neo_on_surface
                    )
                }
                view.setTextColor(color)
            }
            view.javaClass == View::class.java && (view.layoutParams?.height ?: 99) in 1..4 -> {
                view.setBackgroundColor(
                    if (enabled) DIVIDER else ContextCompat.getColor(ctx, R.color.neo_divider)
                )
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                recolorSettingsHierarchy(view.getChildAt(i), enabled)
            }
        }
    }
}
