package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

enum class AppLanguage(val tag: String?) {
    SYSTEM(null),
    ENGLISH("en"),
    RUSSIAN("ru");

    companion object {
        fun fromTag(tag: String?): AppLanguage = when {
            tag.isNullOrBlank() || tag == "system" -> SYSTEM
            tag.startsWith("ru", ignoreCase = true) -> RUSSIAN
            else -> ENGLISH
        }
    }
}

object AppLanguageManager {
    private const val PREFS_NAME = "app_locale_prefs"
    private const val KEY_LANGUAGE = "app_language"

    fun getCurrentLanguage(context: Context? = null): AppLanguage {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        if (!appLocales.isEmpty) {
            return AppLanguage.fromTag(appLocales[0]?.toLanguageTag())
        }
        // On Android 13+, AppCompatDelegate.getApplicationLocales() is always authoritative
        // (including when the user resets to System default from Android System Settings).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && context != null) {
            val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE, null)
            if (!stored.isNullOrBlank()) {
                return AppLanguage.fromTag(stored)
            }
        }
        return AppLanguage.SYSTEM
    }

    fun setLanguage(context: Context, language: AppLanguage) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANGUAGE, language.tag ?: "system")
            .apply()

        val locales = if (language.tag == null) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.tag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    fun syncFromAppCompat(context: Context) {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val tag = if (appLocales.isEmpty) {
            "system"
        } else {
            AppLanguage.fromTag(appLocales[0]?.toLanguageTag()).tag ?: "system"
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LANGUAGE, null) != tag) {
            prefs.edit().putString(KEY_LANGUAGE, tag).apply()
        }
    }

    /**
     * Resolves the effective locale:
     * - Explicit Russian -> ru
     * - Explicit English -> en
     * - System default -> ru if primary system language is Russian, otherwise en
     */
    fun effectiveLocale(context: Context? = null): Locale {
        return when (getCurrentLanguage(context)) {
            AppLanguage.RUSSIAN -> Locale("ru")
            AppLanguage.ENGLISH -> Locale.ENGLISH
            AppLanguage.SYSTEM -> {
                val sysLocales = Resources.getSystem().configuration.locales
                val primaryLang = if (!sysLocales.isEmpty) sysLocales[0]?.language else Locale.getDefault().language
                if (primaryLang.equals("ru", ignoreCase = true)) {
                    Locale("ru")
                } else {
                    Locale.ENGLISH
                }
            }
        }
    }

    /**
     * For MainActivity.attachBaseContext: only overrides multi-locale system lists
     * where primary != "ru" but "ru" is a secondary fallback locale, so non-Russian
     * systems always fall back to English when "System (default)" is selected.
     */
    fun wrapActivityBaseContext(base: Context): Context {
        if (getCurrentLanguage(base) != AppLanguage.SYSTEM) return base
        val sysLocales = Resources.getSystem().configuration.locales
        if (sysLocales.isEmpty) return base
        val primaryLang = sysLocales[0]?.language
        if (primaryLang.equals("ru", ignoreCase = true)) return base
        var hasSecondaryRussian = false
        for (i in 1 until sysLocales.size()) {
            if (sysLocales[i]?.language.equals("ru", ignoreCase = true)) {
                hasSecondaryRussian = true
                break
            }
        }
        if (!hasSecondaryRussian) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.ENGLISH)
        return base.createConfigurationContext(config)
    }

    /**
     * Returns a Context configured with the active app locale.
     * Useful in Services and applicationContext helpers on Android 12 and below,
     * where AppCompatDelegate only updates AppCompatActivity contexts automatically.
     */
    fun localizedContext(context: Context): Context {
        val targetLocale = effectiveLocale(context)
        val currentLocale = context.resources.configuration.locales[0]
        if (currentLocale?.language.equals(targetLocale.language, ignoreCase = true)) {
            return context
        }
        val config = Configuration(context.resources.configuration)
        config.setLocale(targetLocale)
        return context.createConfigurationContext(config)
    }

    fun getString(context: Context, @StringRes resId: Int, vararg formatArgs: Any): String {
        val ctx = localizedContext(context)
        return if (formatArgs.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *formatArgs)
    }

    fun getQuantityString(
        context: Context,
        @PluralsRes resId: Int,
        quantity: Int,
        vararg formatArgs: Any
    ): String {
        val ctx = localizedContext(context)
        return if (formatArgs.isEmpty()) {
            ctx.resources.getQuantityString(resId, quantity)
        } else {
            ctx.resources.getQuantityString(resId, quantity, *formatArgs)
        }
    }
}
