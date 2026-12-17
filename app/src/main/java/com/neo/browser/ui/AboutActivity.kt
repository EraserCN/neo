package com.neo.browser.ui

import android.content.Context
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
        enableEdgeToEdge()
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val pInfo = packageManager.getPackageInfo(packageName, 0)
        val verName = pInfo.versionName ?: "1.0.2"
        binding.tvAboutVersion.text = "v$verName"
        binding.tvBuildTime.text = BuildConfig.BUILD_TIME
        binding.tvBuildEnv.text = "${BuildConfig.BUILD_ENV} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        val matrixEnabled = (application as NeoApp).browserRepository.settings.value.matrixThemeEnabled
        MatrixThemeManager.applySubActivityTheme(binding.root, matrixEnabled, binding.toolbar)
        if (matrixEnabled) {
            binding.ivAboutBrandTitle.setColorFilter(MatrixThemeManager.ACCENT_CYAN)
        }

        binding.ivAboutLogo.setOnClickListener {
            HapticHelper.tick(it)
            if (isMatrixThemeUnlocked(this)) {
                Toast.makeText(this, "Matrix Mode 已解锁，可在设置中开启", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            logoTapCount++
            if (logoTapCount >= 5) {
                setMatrixThemeUnlocked(this, true)
                HapticHelper.confirm(it)
                Toast.makeText(this, "已解锁隐藏模式：Matrix Mode", Toast.LENGTH_LONG).show()
            }
        }
    }
}
