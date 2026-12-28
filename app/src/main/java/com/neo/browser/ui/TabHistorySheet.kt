package com.neo.browser.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.browser.BrowserTab
import com.neo.browser.databinding.ItemTabTrailBinding
import com.neo.browser.databinding.SheetTabTrailBinding
import com.neo.browser.engine.EngineHistoryItem

/** A live tab's own stack. Never look up pages in the persistent history, including in private tabs. */
internal object TabHistorySheet {
    fun show(activity: Activity, tab: BrowserTab, onAllHistory: () -> Unit) {
        val dialog = BottomSheetDialog(activity, R.style.NeoBottomSheetDialog)
        val sheet = SheetTabTrailBinding.inflate(activity.layoutInflater)
        val matrix = (activity.application as NeoApp).browserRepository.settings.value.matrixThemeEnabled
        val accent = ThemeAccentHelper.resolveAccentColor(activity)
        val muted = if (matrix) MatrixThemeManager.TEXT_SECONDARY else activity.getColor(R.color.neo_on_surface_muted)
        val primary = if (matrix) MatrixThemeManager.TEXT_PRIMARY else activity.getColor(R.color.neo_on_surface)
        val background = if (matrix) MatrixThemeManager.BG_CANVAS else activity.getColor(R.color.neo_surface)
        // Darken saturated engine colors on light sheets for the small action text.
        val ink = ColorUtils.blendARGB(accent, primary, if (ColorUtils.calculateLuminance(background) > .5) .32f else .27f)
        dialog.setContentView(sheet.root)
        if (matrix) {
            dialog.findViewById<ViewGroup>(com.google.android.material.R.id.design_bottom_sheet)
                ?.backgroundTintList = ColorStateList.valueOf(background)
            sheet.handle.setBackgroundColor(MatrixThemeManager.DIVIDER)
        }
        sheet.heading.setTextColor(primary)
        ViewCompat.setAccessibilityHeading(sheet.heading, true)
        sheet.emptyTrail.setTextColor(muted)
        if (tab.isIncognito) {
            sheet.heading.setText(R.string.trail_private_title)
            sheet.allHistory.isVisible = false
        } else {
            sheet.allHistory.setTextColor(ink)
            sheet.allHistory.iconTint = ColorStateList.valueOf(ink)
            sheet.allHistory.setOnClickListener {
                dialog.dismiss()
                onAllHistory()
            }
        }
        val (index, stack) = tab.getBackForwardHistory()
        // Display the newest page first. Keep native indices, including gaps for hidden engine pages.
        val rows = if (tab.isHome || index !in stack.indices) emptyList() else stack.asReversed().filter {
            it.url.isNotBlank() && it.url != "about:blank" && it.url != BrowserTab.HOME_URL
        }
        sheet.emptyTrail.isVisible = rows.isEmpty()
        sheet.pages.isVisible = rows.isNotEmpty()
        val manager = LinearLayoutManager(activity)
        sheet.pages.layoutManager = manager
        sheet.pages.adapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = rows.size

            override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
                Holder(ItemTabTrailBinding.inflate(LayoutInflater.from(parent.context), parent, false))

            override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.binding) {
                val item = rows[position]
                val offset = item.index - index
                val current = offset == 0
                val uri = Uri.parse(item.url)
                val host = uri.host?.let { if (uri.port == -1) it else "$it:${uri.port}" }
                val title = if (current && tab.currentUrl == item.url) tab.title else item.title
                pageTitle.text = title.takeUnless { it.isBlank() || it == item.url }
                    ?: host ?: activity.getString(R.string.tab_fallback_page)
                pageTitle.setTextColor(primary)
                pageTitle.setTypeface(null, if (current) Typeface.BOLD else Typeface.NORMAL)
                pageAddress.text = if (host == null) uri.scheme.orEmpty() else host + uri.encodedPath.orEmpty().removeSuffix("/")
                pageAddress.setTextColor(muted)
                step.text = when {
                    current -> activity.getString(R.string.trail_current)
                    offset < 0 -> activity.getString(R.string.trail_back, -offset)
                    else -> activity.getString(R.string.trail_forward, offset)
                }
                step.setTextColor(if (current) ink else muted)
                val stroke = if (matrix) MatrixThemeManager.DIVIDER else activity.getColor(R.color.neo_track_stroke)
                val density = root.resources.displayMetrics.density
                lineTop.isInvisible = position == 0
                lineBottom.isInvisible = position == rows.lastIndex
                lineTop.setBackgroundColor(stroke)
                lineBottom.setBackgroundColor(stroke)
                marker.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke((density * 2f).toInt(), if (current) accent else stroke)
                    setColor(if (current) accent else background)
                }
                root.isSelected = current
                root.background = if (!current) null else GradientDrawable().apply {
                    cornerRadius = 16 * density
                    setColor(ColorUtils.setAlphaComponent(accent, 28))
                }
                root.setOnClickListener {
                    dialog.dismiss()
                    if (!current && tab.isActiveTab && !tab.isHibernated && !tab.isHome) {
                        jump(activity, tab, item)
                    }
                }
            }
        }
        val currentRow = rows.indexOfFirst { it.index == index }
        if (currentRow >= 0) sheet.pages.doOnLayout { list ->
            val height = manager.getChildAt(0)?.height ?: return@doOnLayout
            manager.scrollToPositionWithOffset(currentRow, ((list.height - height) / 2).coerceAtLeast(0))
        }
        dialog.behavior.apply {
            maxHeight = (activity.window.decorView.height * 0.8f).toInt().takeIf { it > 0 } ?: -1
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.show()
    }

    private fun jump(activity: Activity, tab: BrowserTab, target: EngineHistoryItem) {
        // A redirect or pushState may have arrived while the sheet was open.
        val (current, entries) = tab.getBackForwardHistory()
        if (current !in entries.indices || entries.getOrNull(target.index)?.url != target.url) {
            Toast.makeText(activity, R.string.trail_changed, Toast.LENGTH_SHORT).show()
            return
        }
        if (target.index != current) tab.goBackOrForward(target.index - current)
    }

    private class Holder(val binding: ItemTabTrailBinding) : RecyclerView.ViewHolder(binding.root)
}
