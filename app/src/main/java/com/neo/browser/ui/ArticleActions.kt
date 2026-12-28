package com.neo.browser.ui

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.ai.AiSummarizerClient
import com.neo.browser.browser.BrowserTab
import com.neo.browser.databinding.ActivityMainBinding
import com.neo.browser.engine.EngineArticleReader
import com.neo.browser.engine.EngineType
import com.neo.browser.reader.ArticleSource
import com.neo.browser.reader.ReaderDialog
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Both actions belong to the current document. Never display a result over a different page. */
internal class ArticleActions(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val currentTab: () -> BrowserTab?,
    private val onLink: (String) -> Unit,
    private val onSummary: (BrowserTab) -> Unit
) {
    private val source = ArticleSource(activity)
    private val settings get() = (activity.application as NeoApp).browserRepository.settings.value
    private val aiEnabled get() = settings.aiGlobalEnabled && settings.aiAutoPromptEnabled
    private val scope get() = activity.lifecycleScope
    private var documentUrl: String? = null
    private var probe: Job? = null
    private var timeout: Job? = null
    private var extraction: Job? = null
    private var reader: ReaderDialog? = null
    private var offerReader = false

    init {
        binding.btnReaderFloatingPrompt.setOnClickListener { openReader() }
        binding.btnAiFloatingPrompt.setOnClickListener {
            currentTab()?.takeUnless { it.isHome }?.let(onSummary)
        }
    }

    private fun supported(tab: BrowserTab) =
        tab.surface is EngineArticleReader || tab.engineType == EngineType.WEBVIEW

    private fun current(tab: BrowserTab, url: String) =
        !activity.isFinishing && !activity.isDestroyed && currentTab() === tab &&
            !tab.isHome && !tab.isHibernated && tab.currentUrl == url

    fun reset() {
        hidePrompt()
        documentUrl = null
        extraction?.cancel()
        extraction = null
        reader?.dismiss()
        reader = null
    }

    fun refresh() {
        if (documentUrl != null && currentTab()?.currentUrl != documentUrl) {
            reset()
        } else if (binding.articlePrompt.isVisible && !updateButtons()) {
            hidePrompt()
        }
    }

    fun hidePrompt() {
        probe?.cancel()
        probe = null
        timeout?.cancel()
        timeout = null
        binding.articlePrompt.animate().cancel()
        binding.articlePrompt.isVisible = false
    }

    private fun updateButtons(): Boolean = with(binding) {
        btnReaderFloatingPrompt.isVisible = offerReader && settings.readerAutoPromptEnabled
        btnAiFloatingPrompt.isVisible = aiEnabled
        articlePromptDivider.isVisible = btnReaderFloatingPrompt.isVisible && btnAiFloatingPrompt.isVisible
        btnReaderFloatingPrompt.isVisible || btnAiFloatingPrompt.isVisible
    }

    /** News sites keep their early progress hint. Other pages share a local probe and one lazy-load retry. */
    fun consider(tab: BrowserTab, finished: Boolean) {
        val url = tab.currentUrl
        if (documentUrl == url || !current(tab, url) ||
            !(url.startsWith("http://") || url.startsWith("https://"))) return
        val canRead = supported(tab) && settings.readerAutoPromptEnabled
        if (!canRead && !aiEnabled) return
        val news = AiSummarizerClient.isWhitelistedNewsArticle(url)
        if (!finished && !news) return
        documentUrl = url
        probe = scope.launch {
            if (news) {
                showPrompt(canRead)
                return@launch
            }
            repeat(2) { attempt ->
                if (attempt == 1) delay(650)
                if (!current(tab, url)) return@launch
                val metrics = source.metrics(tab)
                if (!current(tab, url)) return@launch
                if (metrics?.isLongForm == true && (metrics.readable || !canRead || attempt == 1)) {
                    showPrompt(canRead && metrics.readable)
                    return@launch
                }
            }
        }
    }

    private fun showPrompt(readable: Boolean) = with(binding) {
        if (searchOverlay.isVisible || aiSummaryOverlay.isVisible || findInPageBar.isVisible ||
            amoInstallBanner.isVisible || reader != null || extraction?.isActive == true) return
        offerReader = readable
        if (!updateButtons()) return
        articlePrompt.alpha = 0f
        articlePrompt.isVisible = true
        articlePrompt.animate().alpha(1f).setDuration(220).start()
        timeout = scope.launch {
            delay(10_000)
            articlePrompt.animate().alpha(0f).setDuration(220)
                .withEndAction { articlePrompt.isVisible = false }.start()
        }
    }

    fun openReader() {
        val tab = currentTab() ?: return
        if (tab.isHome) return toast(R.string.toast_on_home)
        if (!supported(tab)) return toast(R.string.reader_need_plugin)
        if (reader != null || extraction?.isActive == true) return
        hidePrompt()
        val url = tab.currentUrl
        documentUrl = url
        extraction = scope.launch {
            var loading: AlertDialog? = null
            val indicator = launch {
                delay(350)
                if (current(tab, url)) {
                    loading = MaterialAlertDialogBuilder(activity)
                        .setMessage(R.string.reader_loading)
                        .setNegativeButton(R.string.cancel) { _, _ -> extraction?.cancel() }
                        .setOnCancelListener { extraction?.cancel() }
                        .show()
                }
            }
            val article = try {
                source.article(tab)
            } finally {
                indicator.cancel()
                loading?.dismiss()
            }
            if (!current(tab, url)) return@launch
            if (article == null) return@launch toast(R.string.reader_unavailable)
            reader = ReaderDialog(activity, article) { link ->
                if (current(tab, url)) onLink(link)
            }.apply {
                setOnDismissListener { if (reader === this) reader = null }
                show()
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
