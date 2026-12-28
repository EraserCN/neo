package com.neo.browser.reader

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.QuoteSpan
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.neo.browser.R
import com.neo.browser.databinding.ReaderViewArticleBinding
import com.neo.browser.databinding.ReaderViewHeadingBinding
import kotlin.math.ceil

/** A native reading surface. Keep the source page and its scroll position in the original tab. */
internal class ReaderDialog(
    activity: AppCompatActivity,
    private val article: ReaderArticle,
    private val onLink: (String) -> Unit
) : Dialog(activity, R.style.Theme_NeoBrowser) {
    private val prefs = activity.getSharedPreferences("reader_appearance", Context.MODE_PRIVATE)
    private var style = ReaderStyle.from(prefs)
    private var colors = style.colors()
    private lateinit var binding: ReaderViewArticleBinding
    private val layout = LinearLayoutManager(activity)
    private var controls: BottomSheetDialog? = null
    private val adapter = Paragraphs()
    private val source = Uri.parse(article.url).run { host.orEmpty() + if (port > 0) ":$port" else "" }
    private val metadata by lazy {
        var cjk = 0
        var words = 0
        for (block in article.blocks) {
            var inWord = false
            for (ch in block.text) {
                // Chinese, Japanese and Korean prose does not need whitespace between words.
                if (ch in '\u3040'..'\u30ff' || ch in '\u3400'..'\u9fff' || ch in '\uac00'..'\ud7af') {
                    cjk++
                    inWord = false
                } else {
                    val letter = ch.isLetterOrDigit()
                    if (letter && !inWord) words++
                    inWord = letter
                }
            }
        }
        val minutes = cjk / 450.0 + words / 230.0
        val duration = context.getString(R.string.reader_view_minutes, ceil(minutes).toInt().coerceAtLeast(1))
        val date = article.published.let { if (it.getOrNull(10) == 'T') it.take(10) else it }
        listOf(article.byline, date, duration)
            .filter(String::isNotBlank).joinToString("   ·   ")
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = requireNotNull(window)
        WindowCompat.setDecorFitsSystemWindows(w, false)
        binding = ReaderViewArticleBinding.inflate(layoutInflater)
        setContentView(binding.root)
        w.setLayout(MATCH_PARENT, MATCH_PARENT)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.host.text = source
        binding.exitReader.setOnClickListener { dismiss() }
        binding.appearance.setOnClickListener {
            if (controls?.isShowing != true) {
                controls = readerSettings(context, style, ::applyStyle).also { it.show() }
            }
        }
        binding.paragraphs.apply {
            layoutManager = this@ReaderDialog.layout
            itemAnimator = null
            adapter = this@ReaderDialog.adapter
            addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
                if (r - l != oldR - oldL) updateWidth()
            }
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val extent = rv.computeVerticalScrollRange() - rv.computeVerticalScrollExtent()
                    binding.progress.scaleX = when {
                        extent <= 0 || !rv.canScrollVertically(1) -> 1f
                        else -> (rv.computeVerticalScrollOffset().toFloat() / extent).coerceIn(0f, 1f)
                    }
                }
            })
        }
        binding.progress.pivotX = 0f
        applyStyle(style)
    }

    override fun onStop() {
        controls?.dismiss()
        controls = null
        super.onStop()
    }

    private fun updateWidth() = with(binding.paragraphs) {
        val margin = dp(intArrayOf(40, 23, 13)[style.width])
        val maxWidth = dp(intArrayOf(480, 620, 760)[style.width])
        val inset = maxOf(margin, (width - maxWidth) / 2)
        if (paddingLeft != inset) setPadding(inset, 0, inset, paddingBottom)
    }

    private fun applyStyle(newStyle: ReaderStyle) {
        val position = layout.findFirstVisibleItemPosition()
        val top = layout.findViewByPosition(position)?.top ?: 0
        if (newStyle != style) newStyle.save(prefs)
        style = newStyle
        colors = style.colors()
        binding.root.setBackgroundColor(colors.page)
        binding.host.setTextColor(colors.muted)
        binding.exitReader.imageTintList = ColorStateList.valueOf(colors.ink)
        binding.appearance.setTextColor(colors.ink)
        binding.track.setBackgroundColor(colors.rule)
        binding.progress.setBackgroundColor(colors.accent)
        val w = requireNotNull(window)
        WindowCompat.getInsetsController(w, w.decorView).apply {
            isAppearanceLightStatusBars = !colors.dark
            isAppearanceLightNavigationBars = !colors.dark
        }
        updateWidth()
        adapter.notifyItemRangeChanged(0, adapter.itemCount)
        if (position >= 0) layout.scrollToPositionWithOffset(position, top)
    }

    private class Row(view: View) : RecyclerView.ViewHolder(view)

    private inner class Paragraphs : RecyclerView.Adapter<Row>() {
        override fun getItemCount() = article.blocks.size + 1
        override fun getItemViewType(position: Int) = when {
            position == 0 -> 0
            article.blocks[position - 1].kind == "image" -> 1
            else -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val view = when (viewType) {
                0 -> ReaderViewHeadingBinding.inflate(layoutInflater, parent, false).root
                1 -> ImageView(context).apply {
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    maxHeight = dp(620)
                }
                else -> TextView(context).apply { setTextIsSelectable(true) }
            }
            view.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            return Row(view)
        }

        override fun onBindViewHolder(holder: Row, position: Int) {
            if (position == 0) {
                with(ReaderViewHeadingBinding.bind(holder.itemView)) {
                    site.text = article.site
                    site.isVisible = article.site.isNotBlank() && !article.site.equals(source, true)
                    site.setTextColor(colors.accent)
                    headline.text = article.title
                    headline.setTextColor(colors.ink)
                    headline.setTypeface(style.face, Typeface.BOLD)
                    headline.textSize = (style.size + 10).toFloat()
                    ViewCompat.setAccessibilityHeading(headline, true)
                    info.text = metadata
                    info.setTextColor(colors.muted)
                    rule.setBackgroundColor(colors.rule)
                }
                return
            }
            val block = article.blocks[position - 1]
            when (val view = holder.itemView) {
                is ImageView -> {
                    if (view.tag !== block) {
                        view.tag = block
                        val bitmap = inlineBitmap(block.image)
                        view.setImageBitmap(bitmap)
                        view.contentDescription = block.text.ifBlank { null }
                        view.isVisible = bitmap != null
                        view.setPadding(0, dp(4), 0, dp(10))
                    }
                }
                is TextView -> bindText(view, block)
            }
        }
    }

    private fun bindText(view: TextView, block: ReaderBlock) = with(view) {
        val heading = block.kind == "heading"
        val caption = block.kind == "caption"
        val code = block.kind == "code"
        val quote = block.kind == "quote"
        val inset = if (code) dp(12) else 0
        ViewCompat.setAccessibilityHeading(this, heading)
        setPadding(inset, if (heading) dp(10) else inset, inset,
            dp(when (block.kind) { "list" -> 7; "heading" -> 10; else -> 16 }))
        setTextColor(if (caption || quote) colors.muted else colors.ink)
        setBackgroundColor(if (code) colors.rule else 0)
        setLinkTextColor(colors.accent)
        highlightColor = ColorUtils.setAlphaComponent(colors.accent, 65)
        setTypeface(if (code) Typeface.MONOSPACE else style.face, if (heading) Typeface.BOLD else Typeface.NORMAL)
        textSize = style.size + when {
            heading -> 5f
            caption -> -3f
            code -> -2f
            else -> 0f
        }
        setLineSpacing(0f, if (heading || caption) 1.12f else style.spacingFactor)
        val body = SpannableString(block.text)
        if (quote && body.isNotEmpty()) body.setSpan(QuoteSpan(colors.accent), 0, body.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        block.links.forEach { link ->
            if (link.start < 0 || link.end > body.length || link.start >= link.end) return@forEach
            if (Uri.parse(link.url).scheme !in setOf("http", "https")) return@forEach
            body.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    if (isShowing) {
                        dismiss()
                        onLink(link.url)
                    }
                }
            }, link.start, link.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        movementMethod = if (block.links.isNotEmpty()) LinkMovementMethod.getInstance()
            else android.text.method.ArrowKeyMovementMethod.getInstance()
        text = body
    }

    /** Only small inline images from the already rendered article. No requests or disk cache. */
    private fun inlineBitmap(image: String?): Bitmap? {
        if (image == null) return null
        return runCatching {
            val bytes = Base64.decode(image.substringAfter(";base64,", ""), Base64.DEFAULT)
            val opts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inSampleSize = 1
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth !in 1..8192 || opts.outHeight !in 1..8192) return null
            while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 1440) opts.inSampleSize *= 2
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }
}
