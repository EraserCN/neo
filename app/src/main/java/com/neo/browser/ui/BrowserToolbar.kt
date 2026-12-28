package com.neo.browser.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.neo.browser.R
import com.neo.browser.browser.BrowserTab
import com.neo.browser.databinding.ActivityMainBinding
import kotlin.math.roundToInt

/** Shared geometry and page controls for both toolbar positions. */
internal class BrowserToolbar(private val b: ActivityMainBinding) {
    private val context = b.root.context
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Float) = (value * density).roundToInt()
    private var scale = 1f
    private var wide = false
    private var compact = false
    private var forwardFits = false
    private var loading = false
    private var siteUrl = ""
    private var siteLabel = ""
    private var previousTint: Int? = null
    private var count = -1
    private var home = true
    private var homeShortcuts = true
    private var forward = false
    private var video = false
    private var privateTab = false
    private var lastWidth = 0

    init {
        b.bottomBarDock.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val width = v.width - v.paddingLeft - v.paddingRight
            if (width > 0 && lastWidth != width) resize(width)
        }
    }

    fun applyScale(percent: Int) {
        scale = percent.coerceIn(70, 150) / 100f
        count = -1
        resize(lastWidth.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels)
    }

    private fun resize(width: Int) = with(b) {
        lastWidth = width
        val available = width / density
        // Preserve an editable address even with enlarged buttons and split-screen windows.
        val hit = (44f * scale).coerceIn(40f, 56f).coerceAtMost((available / 7f).coerceAtLeast(36f))
        val addressWidth = available - hit * 3 // New tab, tab count and menu.
        wide = addressWidth - hit >= 178
        forwardFits = addressWidth - hit >= 144
        compact = addressWidth < 150
        val height = (48f * scale).coerceIn(44f, 72f)
        val size = (24f * scale).coerceIn(18f, 32f)
        fun View.fit(w: Float?, h: Float) {
            val lp = layoutParams
            val targetWidth = w?.let(::dp) ?: lp.width
            if (lp.width == targetWidth && lp.height == dp(h)) return
            lp.width = targetWidth
            lp.height = dp(h)
            layoutParams = lp
        }
        fun ImageView.icon(target: Float, icon: Float) {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val px = dp((target - icon).coerceAtLeast(0f) / 2)
            setPadding(px, 0, px, 0)
        }
        homeDockActions.fit(null, height)
        listOf(btnDockBookmarks, btnDockDownloads, btnDockExtensions, btnDockSettings).forEach {
            it.fit(null, height)
            it.scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp((height - size) / 2)
            it.setPadding(0, pad, 0, pad)
        }
        listOf(btnBrowseForward, btnQuickNewTab).forEach {
            it.fit(hit, height)
            it.icon(hit, size)
        }
        btnMenu.fit(hit, height)
        btnTabs.fit(hit, height)
        ivMenuIcon.fit(size, size)
        tvTabCount.fit(size - 1f, size - 1f)
        val addressH = (42f * scale).coerceIn(40f, 60f)
        addressBarPill.fit(null, addressH)
        btnAddressReload.fit(hit.coerceAtMost(addressH), addressH)
        btnAddressReload.icon(hit.coerceAtMost(addressH), size * .9f)
        ivAddressSite.fit(size * .74f, size * .74f)
        updateVisibility()
    }

    fun tint(overLight: Boolean?, matrixEnabled: Boolean) = with(b) {
        val matrix = matrixEnabled
        val color = when {
            matrix -> MatrixThemeManager.TEXT_PRIMARY
            overLight == true -> Color.rgb(24, 28, 34)
            overLight == false -> Color.rgb(247, 248, 250)
            else -> ContextCompat.getColor(context, R.color.neo_on_surface)
        }
        if (previousTint == color) return@with
        previousTint = color
        val tint = ColorStateList.valueOf(color)
        listOf(btnDockBookmarks, btnDockDownloads, btnDockExtensions, btnDockSettings,
            btnBrowseForward, btnQuickNewTab, ivMenuIcon).forEach { it.imageTintList = tint }
        tvTabCount.setTextColor(color)
        tvTabCount.background = GradientDrawable().apply {
            cornerRadius = dp(6f).toFloat()
            setStroke(dp(1.85f), color)
        }
        val inner = if (matrix) color else ContextCompat.getColor(context, R.color.neo_on_surface)
        btnAddressReload.imageTintList = ColorStateList.valueOf(inner)
        ivAddressSite.imageTintList = ColorStateList.valueOf(if (matrix) color
            else ContextCompat.getColor(context, R.color.neo_on_surface_muted))
    }

    fun count(total: Int) = with(b) {
        if (total == count) return@with
        count = total
        btnTabs.contentDescription = context.getString(R.string.tabs_header_fmt, total)
        tvTabCount.text = if (total > 99) "99+" else total.toString()
        tvTabCount.textSize = (if (total > 99) 9f else 12f) * scale.coerceIn(.8f, 1.3f)
    }

    fun bind(tab: BrowserTab) = with(b) {
        home = tab.isHome
        privateTab = tab.isIncognito
        btnQuickNewTab.contentDescription = context.getString(
            if (privateTab) R.string.new_incognito_tab else R.string.new_tab_title)
        forward = tab.canGoForward
        if (siteUrl != tab.currentUrl || siteLabel.isEmpty()) {
            siteUrl = tab.currentUrl
            siteLabel = siteHost(siteUrl) ?: siteUrl.substringBefore(':')
        }
        tvAddressTitle.text = if (!home) siteLabel else context.getString(
            if (privateTab) R.string.home_incognito_title else R.string.search_hint)
        addressBarPill.contentDescription = if (home) tvAddressTitle.text
            else context.getString(R.string.toolbar_open_address, siteLabel)
        ivAddressSite.setImageResource(when {
            privateTab -> R.drawable.ic_incognito
            home -> R.drawable.ic_search
            else -> R.drawable.ic_toolbar_site
        })
        progress(tab.progress)
        updateVisibility()
    }

    fun progress(value: Int) = with(b) {
        val busy = !home && value in 1..99
        if (busy != loading) {
            loading = busy
            btnAddressReload.setImageResource(if (busy) R.drawable.ic_close else R.drawable.ic_refresh)
            btnAddressReload.contentDescription = context.getString(
                if (busy) R.string.menu_stop_loading else R.string.menu_refresh)
        }
        viewAddressProgress.isVisible = busy
        viewAddressProgress.pivotX = 0f
        viewAddressProgress.scaleX = if (busy) (value / 100f).coerceAtLeast(.04f) else 0f
    }

    fun showShortcuts(show: Boolean) {
        homeShortcuts = show
        updateVisibility()
    }

    fun showVideo(show: Boolean) {
        video = show
        updateVisibility()
    }

    private fun updateVisibility() = with(b) {
        val actions = home && homeShortcuts
        homeDockActions.isVisible = actions
        addressBarPill.isVisible = !actions
        val showForward = forward && (home || forwardFits && (!video || wide))
        btnBrowseForward.isVisible = showForward
        btnBrowseForward.contentDescription = context.getString(
            if (home) R.string.toolbar_restore_page else R.string.menu_forward)
        btnQuickNewTab.isVisible = !home && !compact && (!video || wide)
        btnAddressReload.isVisible = !home && !video
        ivAddressSite.isVisible = !video && (privateTab || home || !showForward || wide)
        val start = if (ivAddressSite.isVisible) 0 else dp(12f)
        if (tvAddressTitle.paddingStart != start) tvAddressTitle.setPaddingRelative(start, 0, 0, 0)
        tvAddressTitle.isVisible = !video
        videoControlRow.isVisible = video
    }
}
