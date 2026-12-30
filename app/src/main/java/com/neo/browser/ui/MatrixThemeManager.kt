package com.neo.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.neo.browser.R

object MatrixThemeManager {

    // Obsidian Black-Green Matrix Mode Palette (replaces pure blacks with deep emerald black)
    val BG_CANVAS: Int = Color.parseColor("#020C06")
    val BG_CARD: Int = Color.parseColor("#06190E")
    val BG_CARD_ALT: Int = Color.parseColor("#092415")
    val BG_PILL: Int = Color.parseColor("#0B2C1A")
    val BG_TRACK: Int = Color.parseColor("#04170C")
    val BORDER_CYAN: Int = Color.parseColor("#6600FF66")
    val BORDER_CARD: Int = Color.parseColor("#3800FF66")
    val ACCENT_CYAN: Int = Color.parseColor("#00FF66")
    val ACCENT_GREEN: Int = Color.parseColor("#00E676")
    val ACCENT_ALERT: Int = Color.parseColor("#FF0055")
    val ACCENT_CYBER_CYAN: Int = Color.parseColor("#00F0FF")
    val TEXT_PRIMARY: Int = Color.parseColor("#E2FFEC")
    val TEXT_SECONDARY: Int = Color.parseColor("#7DD89E")
    val DIVIDER: Int = Color.parseColor("#16452A")

    // Map brightness to emerald shades instead of flattening opaque icons into squares.
    // The brand has a dark opaque tile. The search engine mark sits on the search bar.
    val brandFilter by lazy { greenFilter(-28f, -12f, -7f, 1.18f) }
    val searchEngineFilter by lazy { greenFilter(-38f, 112f, 31f, 0.60f) }

    // Keep alpha and original shading, including detail within opaque favicon backgrounds.
    val siteIconFilter by lazy { ColorMatrixColorFilter(siteIconColorMatrix()) }

    private fun greenFilter(red: Float, green: Float, blue: Float, gain: Float) =
        ColorMatrixColorFilter(floatArrayOf(
            0.22f, 0.22f, 0.10f, 0f, red,
            0.4f * gain, 0.42f * gain, 0.18f * gain, 0f, green,
            0.25f, 0.26f, 0.11f, 0f, blue,
            0f, 0f, 0f, 1f, 0f
        ))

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

    fun applySegmentedTabLayoutTheme(tabLayout: TabLayout, matrixEnabled: Boolean) {
        val ctx = tabLayout.context
        if (matrixEnabled) {
            tabLayout.background = createHudCardDrawable(
                ctx,
                cornerDp = 20f,
                fillColor = BG_TRACK,
                strokeColor = BORDER_CARD,
                strokeDp = 1f
            )
            tabLayout.setSelectedTabIndicator(
                createHudCardDrawable(
                    ctx,
                    cornerDp = 16f,
                    fillColor = BG_PILL,
                    strokeColor = ACCENT_CYAN,
                    strokeDp = 1f
                )
            )
            tabLayout.setTabTextColors(TEXT_SECONDARY, ACCENT_CYAN)
        } else {
            tabLayout.background = ContextCompat.getDrawable(ctx, R.drawable.bg_segmented_track)
            tabLayout.setSelectedTabIndicator(R.drawable.bg_segmented_thumb)
            val normalText = ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
            val selectedText = ContextCompat.getColor(ctx, R.color.neo_on_surface)
            tabLayout.setTabTextColors(normalText, selectedText)
        }
    }

    fun styleChip(chip: Chip, matrixEnabled: Boolean) {
        val ctx = chip.context
        val checkedStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        if (matrixEnabled) {
            chip.chipBackgroundColor = ColorStateList(
                checkedStates,
                intArrayOf(ACCENT_CYAN, BG_CARD)
            )
            chip.setTextColor(
                ColorStateList(checkedStates, intArrayOf(BG_CANVAS, TEXT_PRIMARY))
            )
            chip.chipStrokeColor = ColorStateList(
                checkedStates,
                intArrayOf(ACCENT_CYAN, BORDER_CYAN)
            )
            chip.chipStrokeWidth = 1f * ctx.resources.displayMetrics.density
        } else {
            val primary = ThemeAccentHelper.resolveAccentColor(ctx)
            val card = ContextCompat.getColor(ctx, R.color.neo_surface_card)
            val onSurface = ContextCompat.getColor(ctx, R.color.neo_on_surface)
            val stroke = ContextCompat.getColor(ctx, R.color.neo_thumb_stroke)
            chip.chipBackgroundColor = ColorStateList(checkedStates, intArrayOf(primary, card))
            chip.setTextColor(ColorStateList(checkedStates, intArrayOf(Color.WHITE, onSurface)))
            chip.chipStrokeColor = ColorStateList(checkedStates, intArrayOf(primary, stroke))
            chip.chipStrokeWidth = 1f * ctx.resources.displayMetrics.density
        }
    }

    fun styleMaterialSwitch(sw: MaterialSwitch, matrixEnabled: Boolean) {
        if (!sw.text.isNullOrEmpty()) {
            sw.setTextColor(if (matrixEnabled) TEXT_PRIMARY else ContextCompat.getColor(sw.context, R.color.neo_on_surface))
        }
        val checkedStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        if (matrixEnabled) {
            sw.trackTintList = ColorStateList(checkedStates, intArrayOf(ACCENT_CYAN, BG_TRACK))
            sw.thumbTintList = ColorStateList(checkedStates, intArrayOf(BG_CANVAS, TEXT_SECONDARY))
            sw.trackDecorationTintList = ColorStateList(checkedStates, intArrayOf(ACCENT_CYAN, BORDER_CYAN))
        } else {
            val ctx = sw.context
            val primary = ThemeAccentHelper.resolveAccentColor(ctx)
            val trackOff = ContextCompat.getColor(ctx, R.color.neo_surface_variant)
            val muted = ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
            val stroke = ContextCompat.getColor(ctx, R.color.neo_thumb_stroke)
            sw.trackTintList = ColorStateList(checkedStates, intArrayOf(primary, trackOff))
            sw.thumbTintList = ColorStateList(checkedStates, intArrayOf(Color.WHITE, muted))
            sw.trackDecorationTintList = ColorStateList(checkedStates, intArrayOf(primary, stroke))
        }
    }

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
            is MaterialSwitch -> styleMaterialSwitch(root, enabled)
            is Chip -> styleChip(root, enabled)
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
        toolbar?.menu?.let { menu ->
            for (i in 0 until menu.size()) {
                menu.getItem(i)?.icon?.setTint(
                    if (enabled) ACCENT_CYAN else ContextCompat.getColor(ctx, R.color.neo_on_surface)
                )
            }
        }
        recolorSettingsHierarchy(root, enabled)
    }

    private fun recolorSettingsHierarchy(view: View, enabled: Boolean) {
        val ctx = view.context
        if (view is ViewGroup && view.id != R.id.toolbar) {
            if (view.background is GradientDrawable &&
                view !is MaterialSwitch &&
                view !is com.google.android.material.button.MaterialButton &&
                view !is TabLayout &&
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
            view is TabLayout -> applySegmentedTabLayoutTheme(view, enabled)
            view is Chip -> styleChip(view, enabled)
            view is MaterialSwitch -> styleMaterialSwitch(view, enabled)
            view is com.google.android.material.button.MaterialButton -> Unit
            view.id == R.id.tvAboutVersion -> {
                if (view is TextView) {
                    view.setTextColor(
                        if (enabled) ACCENT_CYAN else ThemeAccentHelper.resolveAccentColor(ctx)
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
