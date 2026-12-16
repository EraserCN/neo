package com.neo.browser.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.neo.browser.R
import com.neo.browser.databinding.DialogExtensionPopupBinding
import com.neo.browser.extensions.ExtensionManager
import com.neo.browser.extensions.InstalledExtension
import com.neo.browser.extensions.TabSnapshot
import java.util.UUID

object ExtensionPopupDialog {

    fun showPopup(
        context: Context,
        extensionManager: ExtensionManager,
        extension: InstalledExtension,
        activeTab: TabSnapshot?,
        onOpenOptions: (InstalledExtension) -> Unit
    ) {
        val popupPath = extension.action?.defaultPopup
        if (popupPath.isNullOrBlank()) {
            extensionManager.triggerActionClicked(extension.id, activeTab)
            return
        }

        val dialog = BottomSheetDialog(context, R.style.NeoBottomSheetDialog)
        val binding = DialogExtensionPopupBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        binding.tvExtPopupTitle.text = extension.name
        if (!extension.optionsPage.isNullOrBlank()) {
            binding.btnExtPopupOptions.visibility = View.VISIBLE
            binding.btnExtPopupOptions.setOnClickListener {
                dialog.dismiss()
                onOpenOptions(extension)
            }
        }
        binding.btnExtPopupClose.setOnClickListener { dialog.dismiss() }

        val token = UUID.randomUUID().toString()
        val tabId = activeTab?.id ?: -1
        val popupWebView: WebView = extensionManager.createExtensionWebView(
            ext = extension,
            contextType = "popup",
            tabId = tabId,
            secretToken = token,
            hostContext = context,
            onCloseRequested = { dialog.dismiss() }
        )
        extensionManager.registerPopupWebView(extension.id, popupWebView, token)
        binding.extPopupWebContainer.addView(
            popupWebView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        popupWebView.loadUrl(extension.resolveVirtualUrl(popupPath))

        dialog.setOnDismissListener {
            extensionManager.unregisterPopupWebView(extension.id)
            try {
                popupWebView.stopLoading()
                popupWebView.destroy()
            } catch (_: Exception) {
            }
        }
        dialog.show()
    }
}
