package com.neo.browser.reader

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.neo.browser.R

internal enum class ReaderColors(val page: Int, val ink: Int, val muted: Int, val accent: Int) {
    LIGHT(0xfffdfdfc.toInt(), 0xff1b222a.toInt(), 0xff58616b.toInt(), 0xff1456a5.toInt()),
    SEPIA(0xfff6eedc.toInt(), 0xff413224.toInt(), 0xff756049.toInt(), 0xff884317.toInt()),
    DARK(0xff15171b.toInt(), 0xffe3e4e6.toInt(), 0xffa8b0bb.toInt(), 0xff94c2ff.toInt());

    val rule = ColorUtils.blendARGB(page, ink, .105f)
    val dark get() = this == DARK
}

internal data class ReaderStyle(
    val theme: Int = 0,
    val font: Int = 0,
    val size: Int = 18,
    val spacing: Int = 2,
    val width: Int = 1
) {
    val face: Typeface get() = if (font == 1) Typeface.SERIF else Typeface.SANS_SERIF
    val spacingFactor get() = 1f + spacing * .15f

    fun colors(): ReaderColors {
        if (theme > 0) return ReaderColors.entries[theme - 1]
        // Neo can force its own night mode independently of the device.
        val mode = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return if (mode == Configuration.UI_MODE_NIGHT_YES) ReaderColors.DARK else ReaderColors.LIGHT
    }

    fun save(prefs: SharedPreferences) = prefs.edit {
        putInt("theme", theme)
        putInt("font", font)
        putInt("size", size)
        putInt("spacing", spacing)
        putInt("width", width)
    }

    companion object {
        fun from(prefs: SharedPreferences) = ReaderStyle(
            theme = prefs.getInt("theme", 0).coerceIn(0, 3),
            font = prefs.getInt("font", 0).coerceIn(0, 1),
            size = prefs.getInt("size", 18).coerceIn(14, 32),
            spacing = prefs.getInt("spacing", 2).coerceIn(0, 4),
            width = prefs.getInt("width", 1).coerceIn(0, 2)
        )
    }
}

/** Preview adjustments immediately, with a separate back action for the sheet. */
internal fun readerSettings(
    context: Context,
    initial: ReaderStyle,
    applyStyle: (ReaderStyle) -> Unit
): BottomSheetDialog {
    val dialog = BottomSheetDialog(context, R.style.NeoBottomSheetDialog)
    val density = context.resources.displayMetrics.density
    fun dp(n: Int) = (n * density).toInt()
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(12), dp(18), dp(22))
    }
    var style = initial
    var colors = style.colors()
    val redraw = mutableListOf<() -> Unit>()
    fun change(next: ReaderStyle) {
        style = next
        colors = next.colors()
        applyStyle(style)
        redraw.forEach { it() }
    }

    fun row() = LinearLayout(context).also {
        it.gravity = Gravity.CENTER_VERTICAL
        it.minimumHeight = dp(56)
        column.addView(it, MATCH_PARENT, WRAP_CONTENT)
    }

    fun LinearLayout.label(title: String, size: Float = 15f, fixedWidth: Int = 0) = TextView(context).also { v ->
        v.text = title
        v.textSize = size
        v.gravity = Gravity.CENTER_VERTICAL
        v.minHeight = dp(48)
        val lp = if (fixedWidth > 0) LinearLayout.LayoutParams(dp(fixedWidth), WRAP_CONTENT)
            else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        addView(v, lp)
        redraw.add { v.setTextColor(colors.ink) }
    }

    fun TextView.surface(fill: Int, tint: Int, selected: Boolean = false) {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(fill)
            if (selected) setStroke(dp(2), tint)
        }
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, 36)), shape, null)
        setTextColor(tint)
        isSelected = selected
        gravity = Gravity.CENTER
    }

    val header = row()
    header.label(context.getString(R.string.reader_view_settings), 19f).apply {
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        ViewCompat.setAccessibilityHeading(this, true)
    }
    val reset = header.label(context.getString(R.string.reader_view_reset), 14f, 80)
    reset.setOnClickListener { change(ReaderStyle()) }
    redraw.add {
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.backgroundTintList = ColorStateList.valueOf(colors.page)
        reset.surface(Color.TRANSPARENT, colors.accent)
    }

    val themes = row()
    context.resources.getStringArray(R.array.reader_view_themes).forEachIndexed { index, text ->
        val option = themes.label(text, 13f)
        (option.layoutParams as LinearLayout.LayoutParams).marginEnd = if (index == 3) 0 else dp(6)
        option.setOnClickListener { change(style.copy(theme = index)) }
        redraw.add {
            val sample = style.copy(theme = index).colors()
            option.surface(if (sample == colors) colors.rule else sample.page, sample.ink, index == style.theme)
        }
    }

    val fonts = row()
    fonts.label(context.getString(R.string.reader_view_font))
    context.resources.getStringArray(R.array.reader_view_fonts).forEachIndexed { index, text ->
        val option = fonts.label(text, 14f)
        (option.layoutParams as LinearLayout.LayoutParams).marginStart = dp(6)
        option.typeface = if (index == 0) Typeface.SANS_SERIF else Typeface.SERIF
        option.setOnClickListener { change(style.copy(font = index)) }
        redraw.add {
            option.surface(colors.rule, colors.ink, index == style.font)
        }
    }

    fun stepper(
        title: Int, range: IntRange, value: () -> Int, format: (Int) -> String, set: (Int) -> ReaderStyle
    ) {
        val row = row()
        val name = context.getString(title)
        row.label(name)
        val minus = row.label("−", 23f, 48)
        val current = row.label("", 14f, 76).apply { gravity = Gravity.CENTER }
        val plus = row.label("+", 23f, 48)
        minus.contentDescription = context.getString(R.string.reader_view_less, name)
        plus.contentDescription = context.getString(R.string.reader_view_more, name)
        minus.setOnClickListener { change(set(value() - 1)) }
        plus.setOnClickListener { change(set(value() + 1)) }
        redraw.add {
            val v = value()
            current.text = format(v)
            minus.isEnabled = v > range.first
            plus.isEnabled = v < range.last
            for (button in listOf(minus, plus)) {
                button.surface(colors.rule, colors.ink)
                button.alpha = if (button.isEnabled) 1f else .35f
            }
        }
    }

    val widths = context.resources.getStringArray(R.array.reader_view_widths)
    stepper(R.string.reader_view_size, 14..32, { style.size }, { it.toString() }) { style.copy(size = it) }
    stepper(R.string.reader_view_spacing, 0..4, { style.spacing }, { "${100 + 15 * it}%" }) { style.copy(spacing = it) }
    stepper(R.string.reader_view_width, 0..2, { style.width }, { widths[it] }) { style.copy(width = it) }

    dialog.setContentView(NestedScrollView(context).apply { addView(column, MATCH_PARENT, WRAP_CONTENT) })
    dialog.window?.setDimAmount(.18f)
    dialog.behavior.skipCollapsed = true
    dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    redraw.forEach { it() }
    return dialog
}
