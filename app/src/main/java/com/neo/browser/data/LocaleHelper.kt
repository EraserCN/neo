package com.neo.browser.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import java.util.Locale

object LocaleHelper {

    fun applyAppLanguage(languageCode: String) {
        val locales = when (languageCode) {
            "en" -> LocaleListCompat.forLanguageTags("en")
            "zh" -> LocaleListCompat.forLanguageTags("zh-CN")
            else -> LocaleListCompat.getEmptyLocaleList()
        }
        if (AppCompatDelegate.getApplicationLocales() != locales) {
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }

    fun isEnglish(context: Context): Boolean {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val activeLocale: Locale? = if (!appLocales.isEmpty) {
            appLocales[0]
        } else {
            ConfigurationCompat.getLocales(context.resources.configuration)[0]
        }
        return activeLocale?.language?.equals("en", ignoreCase = true) == true
    }
}
