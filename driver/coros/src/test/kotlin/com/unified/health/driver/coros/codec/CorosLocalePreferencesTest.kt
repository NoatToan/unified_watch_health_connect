package com.unified.health.driver.coros.codec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CorosLocalePreferencesTest {

    @Test
    fun `US locale is 12-hour and imperial`() {
        assertFalse(CorosLocalePreferences.is24Hour(Locale.US))
        assertFalse(CorosLocalePreferences.isMetric(Locale.US))
    }

    @Test
    fun `UK locale is 24-hour and metric`() {
        assertTrue(CorosLocalePreferences.is24Hour(Locale.UK))
        assertTrue(CorosLocalePreferences.isMetric(Locale.UK))
    }

    @Test
    fun `language codes match DeviceLanguageType (A2 section 6)`() {
        assertEquals(0, CorosLocalePreferences.languageCode(Locale.CHINESE))
        assertEquals(1, CorosLocalePreferences.languageCode(Locale.ENGLISH))
        assertEquals(2, CorosLocalePreferences.languageCode(Locale.ITALIAN))
        assertEquals(3, CorosLocalePreferences.languageCode(Locale.FRENCH))
        assertEquals(4, CorosLocalePreferences.languageCode(Locale.forLanguageTag("es")))
        assertEquals(5, CorosLocalePreferences.languageCode(Locale.GERMAN))
        assertEquals(6, CorosLocalePreferences.languageCode(Locale.forLanguageTag("id")))
    }

    @Test
    fun `vietnamese has no watch-side value and falls back to English`() {
        assertEquals(CorosLocalePreferences.ENGLISH, CorosLocalePreferences.languageCode(Locale.forLanguageTag("vi")))
    }
}
