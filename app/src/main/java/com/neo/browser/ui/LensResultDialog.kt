package com.neo.browser.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 类似 AI 总结弹窗风格的网页 Google Lens 识图结果弹窗：
 * 带 Apple Intelligence 跑马灯边框 + 内嵌 WebView，不新建标签页。
 */
class LensResultDialog(
    context: Context,
    private val croppedBitmap: Bitmap,
    private val scope: CoroutineScope,
    private val matrixMode: Boolean = false
) : Dialog(context, android.R.style.Theme_DeviceDefault_Light_NoActionBar) {

    @SuppressLint("SetJavaScriptEnabled")
    override fun show() {
        val dm = context.resources.displayMetrics
        val sheetHeight = (dm.heightPixels * 0.68f).toInt()

        val outer = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            setOnClickListener { dismiss() }
        }

        val card = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadii = floatArrayOf(48f, 48f, 48f, 48f, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            setOnClickListener { /* consume */ }
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(40, 28, 24, 20)
        }
        val title = TextView(context).apply {
            text = "Google Lens 识图"
            textSize = 16f
            setTextColor(Color.parseColor("#111827"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClose = ImageButton(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { dismiss() }
        }
        header.addView(title)
        header.addView(btnClose)
        content.addView(header)

        val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 8)
        }
        content.addView(progress)

        val webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    progress.visibility = View.GONE
                }
            }
            webChromeClient = WebChromeClient()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        content.addView(webView)
        card.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val marquee = AppleGlowBorderView(context, matrixMode)
        card.addView(
            marquee,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        outer.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                sheetHeight,
                Gravity.BOTTOM
            )
        )

        setContentView(outer)
        window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
        }
        super.show()

        scope.launch(Dispatchers.IO) {
            val result = uploadToWebLens(croppedBitmap)
            withContext(Dispatchers.Main) {
                if (!isShowing) return@withContext
                if (result.first != null) {
                    webView.loadUrl(result.first!!)
                } else if (result.second != null) {
                    webView.loadDataWithBaseURL(
                        "https://lens.google.com/",
                        result.second!!,
                        "text/html",
                        "UTF-8",
                        null
                    )
                } else {
                    progress.visibility = View.GONE
                    webView.loadUrl("https://lens.google.com/")
                }
            }
        }
    }

    private fun uploadToWebLens(bitmap: Bitmap): Pair<String?, String?> {
        return runCatching {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            val imgBytes = baos.toByteArray()

            val cookieMgr = android.webkit.CookieManager.getInstance()
            val existingCookie = cookieMgr.getCookie("https://lens.google.com")
            val boundary = "----NeoLensBoundary${System.currentTimeMillis()}"
            val url = "https://lens.google.com/v3/upload?hl=zh-CN&st=${System.currentTimeMillis()}"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Referer", "https://lens.google.com/")
                setRequestProperty("Origin", "https://lens.google.com")
                if (!existingCookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", existingCookie)
                }
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
            }

            conn.outputStream.use { out ->
                out.write("--$boundary\r\n".toByteArray())
                out.write("Content-Disposition: form-data; name=\"encoded_image\"; filename=\"crop.jpg\"\r\n".toByteArray())
                out.write("Content-Type: image/jpeg\r\n\r\n".toByteArray())
                out.write(imgBytes)
                out.write("\r\n--$boundary\r\n".toByteArray())
                out.write("Content-Disposition: form-data; name=\"sbisrc\"\r\n\r\n".toByteArray())
                out.write("cr_1_5_2\r\n".toByteArray())
                out.write("--$boundary--\r\n".toByteArray())
            }

            val code = conn.responseCode
            conn.headerFields?.forEach { (key, values) ->
                if (key.equals("Set-Cookie", ignoreCase = true)) {
                    values.forEach { v ->
                        cookieMgr.setCookie("https://lens.google.com", v)
                        cookieMgr.setCookie("https://www.google.com", v)
                    }
                }
            }
            cookieMgr.flush()

            val location = conn.getHeaderField("Location")
            if (code in 300..399 && !location.isNullOrBlank()) {
                Pair(location, null)
            } else {
                val html = conn.inputStream.bufferedReader().use { it.readText() }
                Pair(null, html)
            }
        }.getOrDefault(Pair(null, null))
    }
}
