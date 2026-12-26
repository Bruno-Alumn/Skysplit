package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.engine.Formatters.isNonZeroUnicodeDigit
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WindUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.TimeZone

class FormattersTest {
    @Test
    fun `unit conversions match exact SI factors`() {
        assertEquals(68.0, TempUnit.FAHRENHEIT.convert(20.0), 1e-6)
        assertEquals(9.0, TempUnit.FAHRENHEIT.convertDelta(5.0), 1e-6)
        assertEquals(36.0, WindUnit.KMH.convert(10.0), 1e-6)
        assertEquals(22.3693629, WindUnit.MPH.convert(10.0), 1e-4)
        assertEquals(19.4384449, WindUnit.KNOTS.convert(10.0), 1e-4)
        assertEquals(10.0, WindUnit.MS.convert(10.0), 1e-6)
        assertEquals(1.0, PrecipUnit.INCHES.convert(25.4), 1e-6)
    }

    @Test
    fun `formatNumber avoids negative zero and handles RTL and non-ASCII Unicode digits safely`() {
        assertEquals("0", Formatters.formatNumber(-0.3, 0, Locale.US))
        assertEquals("−1.5", Formatters.formatNumber(-1.5, 1, Locale.US))
        assertEquals("±0.8°", Formatters.formatHalfSpread(1.6, TempUnit.CELSIUS, Locale.US))

        // Non-ASCII digits: Arabic-Indic (٠١٢), Persian (۰۱۲), Bengali (০১২)
        assertFalse('٠'.isNonZeroUnicodeDigit())
        assertTrue('٥'.isNonZeroUnicodeDigit())
        assertFalse('۰'.isNonZeroUnicodeDigit())
        assertTrue('۳'.isNonZeroUnicodeDigit())
        assertFalse('০'.isNonZeroUnicodeDigit())
        assertTrue('৭'.isNonZeroUnicodeDigit())

        val arLocale = Locale.forLanguageTag("ar-EG")
        val arNegZero = Formatters.formatNumber(-0.3, 0, arLocale)
        assertFalse(arNegZero.contains('-') || arNegZero.contains('−'), "Negative zero leaked in Arabic: $arNegZero")

        val arNeg = Formatters.formatNumber(-2.5, 1, arLocale)
        // RTL negative value is BiDi-isolated with LRI..PDI so minus sign stays attached to the number
        assertTrue(arNeg.startsWith("\u2066") && arNeg.endsWith("\u2069"))

        val arSpread = Formatters.formatHalfSpread(1.6, TempUnit.CELSIUS, arLocale)
        assertTrue(arSpread.startsWith("\u2066±") && arSpread.endsWith("°\u2069"))

        val bnLocale = Locale.forLanguageTag("bn-BD")
        val bnNegZero = Formatters.formatNumber(-0.04, 1, bnLocale)
        assertFalse(bnNegZero.contains('-') || bnNegZero.contains('−'))
    }

    @Test
    fun `formats wind compass, precipitation, clock times, and relative updates`() {
        assertEquals("N", Formatters.compassDirection(355.0))
        assertEquals("NW", Formatters.compassDirection(315.0))
        assertEquals("14 km/h NW", Formatters.formatWind(14.0 / 3.6, 315.0, WindUnit.KMH, locale = Locale.US))

        assertEquals("0 mm", Formatters.formatPrecipitation(0.02, PrecipUnit.MM, compactZero = true, locale = Locale.US))
        assertEquals("1.2 mm", Formatters.formatPrecipitation(1.24, PrecipUnit.MM, locale = Locale.US))
        assertEquals("12 mm", Formatters.formatPrecipitation(12.3, PrecipUnit.MM, locale = Locale.US))
        assertEquals("0.10 in", Formatters.formatPrecipitation(2.54, PrecipUnit.INCHES, locale = Locale.US))

        val utc = TimeZone.getTimeZone("UTC")
        // 2026-12-22T15:00:00Z (Tuesday)
        val threePmUtc = 1_797_951_600_000L
        assertEquals("15:00", Formatters.formatClockTime(threePmUtc, utc, ClockFormat.H24, Locale.US))
        assertEquals("3 PM", Formatters.formatClockTime(threePmUtc, utc, ClockFormat.H12, Locale.US))
        assertEquals("15", Formatters.formatClockHour(threePmUtc, utc, ClockFormat.H24, Locale.US))
        assertEquals("3p", Formatters.formatClockHour(threePmUtc, utc, ClockFormat.H12, Locale.US))
        assertEquals("Today", Formatters.formatDayName(threePmUtc, utc, dayIndex = 0, locale = Locale.US))
        assertEquals("Tomorrow", Formatters.formatDayName(threePmUtc, utc, dayIndex = 1, locale = Locale.US))
        assertEquals("Tue", Formatters.formatDayName(threePmUtc, utc, dayIndex = 2, locale = Locale.US))

        assertEquals("Just now", Formatters.formatRelativeUpdateTime(1_000_000L, 1_030_000L, Locale.US))
        assertEquals("12 min ago", Formatters.formatRelativeUpdateTime(1_000_000L, 1_000_000L + 12 * 60_000L, Locale.US))
        assertEquals("3 h ago", Formatters.formatRelativeUpdateTime(1_000_000L, 1_000_000L + 3 * 3_600_000L, Locale.US))
        assertEquals("2 d ago", Formatters.formatRelativeUpdateTime(1_000_000L, 1_000_000L + 2 * 86_400_000L, Locale.US))
    }

    @Test
    fun `city disambiguation deduplicates near-hits and adds coordinates for same-label places`() {
        val lisbon1 = City(id = "1", name = "Lisbon", region = "Lisbon District", country = "Portugal", latitude = 38.725, longitude = -9.150)
        // Near-duplicate 2 km away -> dropped
        val lisbonDup = City(id = "2", name = "Lisbon", region = "Lisbon District", country = "Portugal", latitude = 38.740, longitude = -9.145)
        // Two distant Springfields with identical subtitle -> both kept with coordinate suffixes
        val springfield1 = City(id = "3", name = "Springfield", region = "Central", country = "US", latitude = 39.78, longitude = -89.65)
        val springfield2 = City(id = "4", name = "Springfield", region = "Central", country = "US", latitude = 37.21, longitude = -93.29)

        val result = listOf(lisbon1, lisbonDup, springfield1, springfield2).disambiguated()
        assertEquals(3, result.size)
        assertEquals("Lisbon District, Portugal", result[0].detail)
        assertEquals("Central, US · 39.8°N 89.7°W", result[1].detail)
        assertEquals("Central, US · 37.2°N 93.3°W", result[2].detail)
    }

    @Test
    fun `formatTimeRange distinguishes same-day midnight ends from overnight cross-midnight windows`() {
        val utc = TimeZone.getTimeZone("UTC")
        // 2026-12-23T00:00:00Z (Wednesday)
        val wedMidnight = 1_797_984_000_000L
        val hourMs = ForecastAligner.HOUR_MILLIS

        // Same day: Wed 10:00..16:00
        assertEquals(
            "Wed 10:00–16:00",
            Formatters.formatTimeRange(wedMidnight + 10 * hourMs, wedMidnight + 16 * hourMs, utc, ClockFormat.H24, Locale.US),
        )
        // Ends at exact midnight concluding Wed: Wed 21:00..00:00
        assertEquals(
            "Wed 21:00–00:00",
            Formatters.formatTimeRange(wedMidnight + 21 * hourMs, wedMidnight + 24 * hourMs, utc, ClockFormat.H24, Locale.US),
        )
        // Crosses midnight into Thu (e.g. Stargazing): Wed 22:00 – Thu 02:00
        assertEquals(
            "Wed 22:00 – Thu 02:00",
            Formatters.formatTimeRange(wedMidnight + 22 * hourMs, wedMidnight + 26 * hourMs, utc, ClockFormat.H24, Locale.US),
        )
        // DST 23h spring-forward full day Sun 00:00 -> Mon 00:00 shows both days
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val sunStart = 1_772_946_000_000L // 2026-03-08 00:00 EST
        assertEquals(
            "Sun 00:00 – Mon 00:00",
            Formatters.formatTimeRange(sunStart, sunStart + 23 * hourMs, nyTz, ClockFormat.H24, Locale.US),
        )
    }

    @Test
    fun `formatNumber and disambiguateCities handle huge overflow and non-finite coordinates gracefully`() {
        assertEquals("--", Formatters.formatNumber(1e307, 2, Locale.US))
        assertEquals("--", Formatters.formatNumber(Double.NaN, 1, Locale.US))
        assertEquals("--", Formatters.formatNumber(Double.POSITIVE_INFINITY, 0, Locale.US))

        val bad1 = City(id = "a", name = "Nowhere", country = "X", latitude = Double.NaN, longitude = 0.0)
        val bad2 = City(id = "b", name = "Nowhere", country = "X", latitude = Double.POSITIVE_INFINITY, longitude = 0.0)
        val disambiguated = listOf(bad1, bad2).disambiguated()
        assertEquals(2, disambiguated.size)
        assertFalse(disambiguated[0].detail.contains("NaN"))
        assertFalse(disambiguated[1].detail.contains("Infinity"))
    }
}
