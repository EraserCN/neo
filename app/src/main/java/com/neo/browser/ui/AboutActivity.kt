package com.neo.browser.ui

import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.neo.browser.BuildConfig
import com.neo.browser.databinding.ActivityAboutBinding

class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val pInfo = packageManager.getPackageInfo(packageName, 0)
        val verName = pInfo.versionName ?: "1.0.0"
        binding.tvAboutVersion.text = "v$verName · 开源无广告"
        binding.tvPackageName.text = packageName
        binding.tvBuildTime.text = BuildConfig.BUILD_TIME
        binding.tvBuildEnv.text = "${BuildConfig.BUILD_ENV} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        val wvPkg = WebView.getCurrentWebViewPackage()
        if (wvPkg != null) {
            binding.tvWebViewVersion.text = "WebView ${wvPkg.versionName}"
        }
    }
}
