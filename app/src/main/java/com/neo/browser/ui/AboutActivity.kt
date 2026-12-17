package com.neo.browser.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.neo.browser.BuildConfig
import com.neo.browser.NeoApp
import com.neo.browser.databinding.ActivityAboutBinding

class AboutActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_NAME = "neo_easter_egg"
        private const val KEY_MATRIX_UNLOCKED = "matrix_theme_unlocked"

        fun isMatrixThemeUnlocked(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_MATRIX_UNLOCKED, false)

        fun setMatrixThemeUnlocked(context: Context, unlocked: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MATRIX_UNLOCKED, unlocked)
                .apply()
        }
    }

    private lateinit var binding: ActivityAboutBinding
    private var logoTapCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.aboutContentRoot)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val pInfo = packageManager.getPackageInfo(packageName, 0)
        val verName = pInfo.versionName ?: "1.0.8"
        binding.tvAboutVersion.text = "v$verName"

        val settings = (application as NeoApp).browserRepository.settings.value
        val matrixEnabled = settings.matrixThemeEnabled

        if (matrixEnabled) {
            binding.tvAuthorValue.text = "Thomas Anderson"
            binding.tvBuildTime.text = BuildConfig.BUILD_TIME.replaceFirst(Regex("^\\d{4}"), "1999")
            binding.tvBuildEnv.text = "The Matrix · Construct v2.1 (Zion Mainframe · Redpill Kernel)"
        } else {
            binding.tvAuthorValue.text = "EraserCN"
            binding.tvBuildTime.text = BuildConfig.BUILD_TIME
            binding.tvBuildEnv.text = "${BuildConfig.BUILD_ENV} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        }

        MatrixThemeManager.applySubActivityTheme(binding.aboutContentRoot, matrixEnabled, binding.toolbar)

        if (matrixEnabled) {
            binding.aboutFrameRoot.setBackgroundColor(MatrixThemeManager.BG_CANVAS)
            binding.aboutContentRoot.setBackgroundColor(Color.TRANSPARENT)
            binding.ivAboutBrandTitle.setColorFilter(MatrixThemeManager.ACCENT_CYAN)
            binding.matrixAboutBg.setThemeEnabled(true)
            binding.matrixAboutCrt.configure(
                crt = settings.matrixCrtEnabled,
                glitch = settings.matrixGlitchEnabled,
                visible = true
            )

            binding.aboutContentRoot.alpha = 0f
            binding.matrixIntroView.play {
                if (!isFinishing && !isDestroyed) {
                    binding.aboutContentRoot.animate()
                        .alpha(1f)
                        .setDuration(320L)
                        .start()
                    binding.matrixAboutCrt.triggerGlitchBurst()
                }
            }
        }

        binding.ivAboutLogo.setOnClickListener {
            HapticHelper.tick(it)
            if (isMatrixThemeUnlocked(this)) {
                Toast.makeText(this, "Matrix Mode 已解锁，可在设置中开启", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            logoTapCount++
            if (logoTapCount >= 5) {
                binding.ivAboutLogo.isEnabled = false
                setMatrixThemeUnlocked(this, true)
                HapticHelper.confirm(it)
                binding.matrixIntroView.play {
                    if (!isFinishing && !isDestroyed) {
                        setResult(RESULT_OK, Intent().putExtra("scroll_to_matrix", true))
                        finish()
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        binding.matrixIntroView.cancel()
        super.onDestroy()
    }
}
