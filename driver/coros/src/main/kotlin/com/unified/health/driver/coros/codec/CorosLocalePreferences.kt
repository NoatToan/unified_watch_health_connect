package com.unified.health.driver.coros.codec

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Best-effort phone preferences for CONNECT_BOND's `time_format`/`metric_inch`/`language` fields
 * (task brief: "24h/metric from the device locale"). [com.unified.health.core.ble.driver.SessionContext]
 * does not carry this app's own `UserPreferences` (unit system, clock format) through to a driver,
 * so this reads the JVM locale's defaults instead — a reasonable fallback, not a claim that it
 * matches whatever the user picked in this app's own settings.
 *
 * TODO(coros-protocol): wire this app's own `UserPreferences.unitSystem`/time-format setting through
 * `SessionContext` if `core:ble` ever grows a slot for it; until then this is locale-only, and the
 * watch's displayed language/units can disagree with the phone app's.
 */
internal object CorosLocalePreferences {

    /** `DeviceLanguageType` (A2 §6): 0 Chinese, 1 English, 2 Italian, 3 French, 4 Spanish, 5 German,
     *  6 Indonesian. No Vietnamese value exists in the watch's firmware enum; falls back to English,
     *  also the vendor app's own default (`YfBtParamConfig.language = 1`). */
    const val ENGLISH = 1

    fun is24Hour(locale: Locale): Boolean {
        val pattern = runCatching {
            (DateFormat.getTimeInstance(DateFormat.SHORT, locale) as? SimpleDateFormat)?.toPattern()
        }.getOrNull()
        return pattern == null || !pattern.contains('a', ignoreCase = true)
    }

    /** [Ext]: A2 §6 gives no COROS-side country/unit table; this is the common "imperial-using country" list. */
    fun isMetric(locale: Locale): Boolean = locale.country.uppercase(Locale.ROOT) !in IMPERIAL_COUNTRIES

    fun languageCode(locale: Locale): Int = when (locale.language.lowercase(Locale.ROOT)) {
        "zh" -> 0
        "it" -> 2
        "fr" -> 3
        "es" -> 4
        "de" -> 5
        "in", "id" -> 6
        else -> ENGLISH
    }

    private val IMPERIAL_COUNTRIES = setOf("US", "LR", "MM")
}
