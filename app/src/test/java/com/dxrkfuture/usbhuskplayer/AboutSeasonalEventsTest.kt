package com.dxrkfuture.usbhuskplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AboutSeasonalEventsTest {

    @Test
    fun regularDay_hasNoEvents() {
        val events = resolveAboutSeasonalEvents(LocalDate.of(2026, 12, 16))
        assertNull(events.playerBirthdayYears)
        assertNull(events.developerBirthdayYears)
        assertFalse(events.isNewYearEve)
    }

    @Test
    fun developerBirthday_returnsAgeYears() {
        val events = resolveAboutSeasonalEvents(LocalDate.of(2026, 12, 18))
        assertNull(events.playerBirthdayYears)
        assertEquals(21, events.developerBirthdayYears)
        assertFalse(events.isNewYearEve)
    }

    @Test
    fun playerBirthday_from2025_returnsAgeYears() {
        val beforeFirstBirthday = resolveAboutSeasonalEvents(LocalDate.of(2025, 7, 1))
        assertNull(beforeFirstBirthday.playerBirthdayYears)

        val firstBirthday = resolveAboutSeasonalEvents(LocalDate.of(2026, 7, 1))
        assertEquals(1, firstBirthday.playerBirthdayYears)
        assertNull(firstBirthday.developerBirthdayYears)
        assertFalse(firstBirthday.isNewYearEve)

        val fifthBirthday = resolveAboutSeasonalEvents(LocalDate.of(2030, 7, 1))
        assertEquals(5, fifthBirthday.playerBirthdayYears)
    }

    @Test
    fun newYearEve_lastDayOfYear_isActive() {
        val regularYearEnd = resolveAboutSeasonalEvents(LocalDate.of(2026, 12, 31))
        assertTrue(regularYearEnd.isNewYearEve)
        assertNull(regularYearEnd.playerBirthdayYears)
        assertNull(regularYearEnd.developerBirthdayYears)

        val leapYearEnd = resolveAboutSeasonalEvents(LocalDate.of(2028, 12, 31))
        assertTrue(leapYearEnd.isNewYearEve)
    }
}
