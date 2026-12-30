package com.neo.browser.ui

import com.neo.browser.data.BrowserSettings

internal val BrowserSettings.homeRabbitVisible: Boolean
    get() = matrixThemeEnabled && showHomeRabbit

// All three output channels use the same luminance. Keep white below clipping.
internal fun siteIconColorMatrix() = floatArrayOf(
    0.21f, 0.42f, 0.07f, 0f, -80f,
    0.24f, 0.48f, 0.08f, 0f, 50f,
    0.18f, 0.36f, 0.06f, 0f, 12f,
    0f, 0f, 0f, 1f, 0f
)

// Sample at most 24 x 24 pixels. Ignore transparent padding and tiny antialiasing fringes.
internal inline fun isWhiteGlyph(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
    var transparent = false
    var visible = 0
    var white = 0
    for (y in 0 until height step (height + 23) / 24) {
        for (x in 0 until width step (width + 23) / 24) {
            val color = pixel(x, y)
            if (color ushr 24 < 32) {
                transparent = true
                continue
            }
            visible++
            if ((color shr 16 and 255) >= 230 && (color shr 8 and 255) >= 230 && (color and 255) >= 230) white++
        }
    }
    return transparent && visible > 0 && white * 10 >= visible * 9
}

internal data class HomeIconStyle(
    val matrix: Boolean = false,
    val round: Boolean = false,
    val tinted: Boolean = false
) {
    constructor(settings: BrowserSettings) : this(
        matrix = settings.matrixThemeEnabled,
        round = settings.roundSpeedDialIcons,
        tinted = settings.matrixThemeEnabled && settings.matrixHomeIconTint
    )

    fun separateAddButton(count: Int) = round && count % COLUMNS == 0

    companion object {
        const val COLUMNS = 4
    }
}
