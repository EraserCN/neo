package com.neo.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.engine.EngineType

/**
 * Resolves engine-reactive Redpill (GeckoView = Red) vs Bluepill (System WebView = Blue) accents,
 * while keeping Matrix Mode locked on its Obsidian Black-Green palette without kernel recoloring.
 */
object ThemeAccentHelper {

    /**
     * Applies the Bluepill accent overlay for System WebView. The base theme already carries
     * the Redpill (GeckoView) red accent, and Matrix Mode keeps its own palette untouched.
     * Must be called in onCreate before setContentView; engine switching restarts the app,
     * so the theme always matches the active engine.
     */
    fun applyEngineAccentTheme(activity: AppCompatActivity) {
        val app = activity.applicationContext as NeoApp
        val settings = app.browserRepository.settings.value
        if (!settings.matrixThemeEnabled && app.activeEngineType == EngineType.WEBVIEW) {
            activity.theme.applyStyle(R.style.ThemeOverlay_Neo_BluePill, true)
        }
    }

    fun resolveAccentColor(context: Context, app: NeoApp = context.applicationContext as NeoApp): Int {
        if (app.browserRepository.settings.value.matrixThemeEnabled) {
            return MatrixThemeManager.ACCENT_CYAN
        }
        return if (app.activeEngineType == EngineType.GECKO) {
            ContextCompat.getColor(context, R.color.neo_primary)
        } else {
            ContextCompat.getColor(context, R.color.neo_secondary)
        }
    }

    fun isBluePillActive(app: NeoApp): Boolean {
        return !app.browserRepository.settings.value.matrixThemeEnabled &&
            app.activeEngineType == EngineType.WEBVIEW
    }

    fun progressBarColor(context: Context, app: NeoApp = context.applicationContext as NeoApp): Int {
        if (app.browserRepository.settings.value.matrixThemeEnabled) {
            return Color.argb(60, 0, 255, 102)
        }
        val base = resolveAccentColor(context, app)
        return Color.argb(42, Color.red(base), Color.green(base), Color.blue(base))
    }

    fun stylePrimaryButton(button: MaterialButton, accentColor: Int, textColor: Int = Color.WHITE) {
        button.backgroundTintList = ColorStateList.valueOf(accentColor)
        button.setTextColor(textColor)
    }

    fun styleOutlinedButton(button: MaterialButton, accentColor: Int) {
        button.strokeColor = ColorStateList.valueOf(accentColor)
        button.setTextColor(accentColor)
    }

    fun styleSlider(slider: Slider, matrixEnabled: Boolean, accentColor: Int) {
        val active = if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN else accentColor
        val inactive = if (matrixEnabled) MatrixThemeManager.BG_TRACK
        else ContextCompat.getColor(slider.context, R.color.neo_track_bg)
        slider.trackActiveTintList = ColorStateList.valueOf(active)
        slider.thumbTintList = ColorStateList.valueOf(active)
        slider.trackInactiveTintList = ColorStateList.valueOf(inactive)
        slider.haloTintList = ColorStateList.valueOf(
            Color.argb(44, Color.red(active), Color.green(active), Color.blue(active))
        )
    }

    fun createActiveTabCardDrawable(context: Context, accentColor: Int): GradientDrawable {
        val d = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * d
            setColor(ContextCompat.getColor(context, R.color.neo_surface_card))
            setStroke((1.5f * d).toInt().coerceAtLeast(1), accentColor)
        }
    }
}
