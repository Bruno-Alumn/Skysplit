package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.engine.Formatters.isNonZeroUnicodeDigit
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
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

    @Test
    fun `pressure unit conversions and formatting respect hPa inHg and mmHg`() {
        assertEquals(1013.25, PressureUnit.HPA.convert(1013.25), 1e-6)
        assertEquals(29.921255, PressureUnit.INHG.convert(1013.25), 1e-4)
        assertEquals(760.0, PressureUnit.MMHG.convert(1013.25), 0.05)

        assertEquals("1013 hPa", Formatters.formatPressure(1013.25, PressureUnit.HPA, locale = Locale.US))
        assertEquals("29.92 inHg", Formatters.formatPressure(1013.25, PressureUnit.INHG, locale = Locale.US))
        assertEquals("760 mmHg", Formatters.formatPressure(1013.25, PressureUnit.MMHG, locale = Locale.US))
        assertEquals("-- inHg", Formatters.formatPressure(Double.NaN, PressureUnit.INHG, locale = Locale.US))

        assertEquals("+2.4", Formatters.formatPressureDelta(2.4, PressureUnit.HPA, locale = Locale.US))
        assertEquals("−0.12 inHg", Formatters.formatPressureDelta(-4.0, PressureUnit.INHG, includeUnit = true, locale = Locale.US))
        assertEquals("−3.0 mmHg", Formatters.formatPressureDelta(-4.0, PressureUnit.MMHG, includeUnit = true, locale = Locale.US))
        assertEquals("0.00", Formatters.formatPressureDelta(-0.001, PressureUnit.INHG, locale = Locale.US))
        assertEquals("-- hPa", Formatters.formatPressureDelta(Double.POSITIVE_INFINITY, PressureUnit.HPA, includeUnit = true, locale = Locale.US))
    }

    @Test
    fun `diacritic folding, saved city deduplication, antimeridian distance, and coordKey normalization`() {
        assertEquals("sao paulo", Formatters.foldForComparison("  São   Paulo "))
        assertEquals("malaga", Formatters.foldForComparison("Ma\u0301laga"))
        assertEquals("zurich", Formatters.foldForComparison("Zürich"))
        assertEquals("東京", Formatters.foldForComparison("東京"))
        assertEquals("القاهرة", Formatters.foldForComparison("القاهرة"))

        val malagaAscii = City(id = "om:1", name = "Malaga", region = "Andalusia", country = "Spain", countryCode = "ES", latitude = 36.72, longitude = -4.42)
        val malagaAccented = City(id = "om:2", name = "Málaga", region = "Andalucía", country = "Spain", countryCode = "ES", latitude = 36.721, longitude = -4.421)
        val malagaSync = City(id = "sync:36.7200,-4.4200", name = "Malaga", country = "Spain", latitude = 36.72, longitude = -4.42)
        assertTrue(Formatters.isSameCity(malagaAscii, malagaAccented))
        assertTrue(Formatters.isSameCity(malagaAscii, malagaSync))

        // Diacritic near-duplicates collapse in disambiguateCities
        val zurich1 = City(id = "om:10", name = "Zurich", region = "Zurich", country = "Switzerland", latitude = 47.3769, longitude = 8.5417)
        val zurich2 = City(id = "om:11", name = "Zürich", region = "Zürich", country = "Switzerland", latitude = 47.3770, longitude = 8.5420)
        assertEquals(1, listOf(zurich1, zurich2).disambiguated().size)

        // Antimeridian proximity (~2.2 km across ±180° longitude at equator)
        val westSide = City(id = "a", name = "Taveuni", country = "Fiji", latitude = -16.8, longitude = 179.99)
        val eastSide = City(id = "b", name = "Taveuni", country = "Fiji", latitude = -16.8, longitude = -179.99)
        assertTrue(Formatters.distanceMeters(westSide.latitude, westSide.longitude, eastSide.latitude, eastSide.longitude) < 3_000.0)
        assertTrue(Formatters.isSameCity(westSide, eastSide))

        // Negative zero normalization & out-of-range coordinate safety in City.coordKey
        val negZeroCity = City(id = "nz", name = "Null Island", latitude = -0.001, longitude = -0.001)
        assertEquals("0.00,0.00", negZeroCity.coordKey)
        val invalidLatCity = City(id = "bad", name = "Bad", latitude = 95.0, longitude = 0.0)
        assertEquals("0.00,0.00", invalidLatCity.coordKey)
    }

    @Test
    fun `formatTimeRange handles DST fall-back repeated hours and 25h full days across NY, Madrid, Sydney, and Auckland`() {
        val hourMs = ForecastAligner.HOUR_MILLIS

        // America/New_York 2026-11-01 fall-back (25h day, 01:00 EDT repeats as 01:00 EST)
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val nyStart = 1_793_505_600_000L // 2026-11-01T04:00:00Z = Sun 00:00 EDT
        // 1-hour repeated-hour span Sun 01:00 EDT -> Sun 01:00 EST stays single-day (NOT "Sun 01:00 – Sun 01:00")
        assertEquals(
            "Sun 01:00–01:00",
            Formatters.formatTimeRange(nyStart + 1 * hourMs, nyStart + 2 * hourMs, nyTz, ClockFormat.H24, Locale.US),
        )
        // Full 25h fall-back day Sun 00:00 EDT -> Mon 00:00 EST shows both days
        assertEquals(
            "Sun 00:00 – Mon 00:00",
            Formatters.formatTimeRange(nyStart, nyStart + 25 * hourMs, nyTz, ClockFormat.H24, Locale.US),
        )
        // Evening to midnight on 25h day: Sun 21:00 EST -> Mon 00:00 EST
        assertEquals(
            "Sun 21:00–00:00",
            Formatters.formatTimeRange(nyStart + 22 * hourMs, nyStart + 25 * hourMs, nyTz, ClockFormat.H24, Locale.US),
        )

        // Europe/Madrid 2026-10-25 fall-back (25h day, 02:00 CEST -> 02:00 CET)
        val madridTz = TimeZone.getTimeZone("Europe/Madrid")
        val madridStart = java.util.Calendar.getInstance(madridTz).apply {
            clear()
            set(2026, 9, 25, 0, 0, 0)
        }.timeInMillis
        assertEquals(
            "Sun 02:00–02:00",
            Formatters.formatTimeRange(madridStart + 2 * hourMs, madridStart + 3 * hourMs, madridTz, ClockFormat.H24, Locale.US),
        )
        assertEquals(
            "Sun 00:00 – Mon 00:00",
            Formatters.formatTimeRange(madridStart, madridStart + 25 * hourMs, madridTz, ClockFormat.H24, Locale.US),
        )

        // Australia/Sydney & Pacific/Auckland 2026-04-05 fall-back (25h day, 02:00 DST -> 02:00 Std)
        for (tzId in listOf("Australia/Sydney", "Pacific/Auckland")) {
            val tz = TimeZone.getTimeZone(tzId)
            val start = java.util.Calendar.getInstance(tz).apply {
                clear()
                set(2026, 3, 5, 0, 0, 0)
            }.timeInMillis
            assertEquals(
                "Sun 02:00–02:00",
                Formatters.formatTimeRange(start + 2 * hourMs, start + 3 * hourMs, tz, ClockFormat.H24, Locale.US),
                "Failed repeated-hour format for $tzId",
            )
            assertEquals(
                "Sun 00:00 – Mon 00:00",
                Formatters.formatTimeRange(start, start + 25 * hourMs, tz, ClockFormat.H24, Locale.US),
                "Failed 25h full-day format for $tzId",
            )
        }
    }

    @Test
    fun `pluralization helpers and pole antimeridian coordKey normalization work cleanly`() {
        assertEquals("model", Formatters.pluralize(1, "model"))
        assertEquals("models", Formatters.pluralize(0, "model"))
        assertEquals("models", Formatters.pluralize(6, "model"))
        assertEquals("city", Formatters.pluralize(1, "city", "cities"))
        assertEquals("cities", Formatters.pluralize(3, "city", "cities"))

        assertEquals("1 model", Formatters.formatCount(1, "model", locale = Locale.US))
        assertEquals("6 models", Formatters.formatCount(6, "model", locale = Locale.US))
        assertEquals("1 hour", Formatters.formatCount(1, "hour", locale = Locale.US))
        assertEquals("2 hours", Formatters.formatCount(2, "hour", locale = Locale.US))
        assertEquals("1 check", Formatters.formatCount(1, "check", locale = Locale.US))
        assertEquals("6 checks", Formatters.formatCount(6, "check", locale = Locale.US))
        assertEquals("1 city", Formatters.formatCount(1, "city", "cities", Locale.US))
        assertEquals("3 cities", Formatters.formatCount(3, "city", "cities", Locale.US))

        assertEquals("1/1 model sees rain now", Formatters.formatModelRainRatio(1, 1, "rain now"))
        assertEquals("0/1 model sees rain", Formatters.formatModelRainRatio(0, 1, "rain"))
        assertEquals("3/6 models see rain from 15:00", Formatters.formatModelRainRatio(3, 6, "rain from 15:00"))

        // Antimeridian ±180° and polar ±90° coordKey normalization
        val eastAntimeridian = City("e", "East", latitude = 0.0, longitude = 179.999)
        val westAntimeridian = City("w", "West", latitude = 0.0, longitude = -179.999)
        assertEquals("0.00,180.00", eastAntimeridian.coordKey)
        assertEquals("0.00,180.00", westAntimeridian.coordKey)

        val northPoleA = City("np1", "North Pole", latitude = 90.0, longitude = 45.0)
        val northPoleB = City("np2", "North Pole", latitude = 90.0, longitude = -120.0)
        assertEquals("90.00,0.00", northPoleA.coordKey)
        assertEquals("90.00,0.00", northPoleB.coordKey)
        assertEquals(0.0, Formatters.distanceMeters(90.0, 45.0, 90.0, -120.0), 1e-6)
    }

    @Test
    fun `half-away-from-zero rounding parity, signed-zero prevention, RTL BiDi pressure delta, and delta vs absolute temperature conversions`() {
        // 1. Half-away-from-zero (HALF_UP) rounding parity with Swift Double.rounded()
        assertEquals("0.1", Formatters.formatNumber(0.05, 1, Locale.US))
        assertEquals("−0.1", Formatters.formatNumber(-0.05, 1, Locale.US))
        assertEquals("0.0", Formatters.formatNumber(-0.04, 1, Locale.US))
        assertEquals("3", Formatters.formatNumber(2.5, 0, Locale.US))
        assertEquals("−3", Formatters.formatNumber(-2.5, 0, Locale.US))

        // 2. formatPressureDelta never emits "+0.0" or "−0.0" at half-step boundaries
        assertEquals("+0.1", Formatters.formatPressureDelta(0.05, PressureUnit.HPA, locale = Locale.US))
        assertEquals("−0.1", Formatters.formatPressureDelta(-0.05, PressureUnit.HPA, locale = Locale.US))
        assertEquals("0.0", Formatters.formatPressureDelta(0.04, PressureUnit.HPA, locale = Locale.US))
        assertEquals("0.0", Formatters.formatPressureDelta(-0.04, PressureUnit.HPA, locale = Locale.US))
        assertEquals("+0.01 inHg", Formatters.formatPressureDelta(0.005 / 0.029529983071445, PressureUnit.INHG, includeUnit = true, locale = Locale.US))
        assertEquals("−0.01 inHg", Formatters.formatPressureDelta(-0.005 / 0.029529983071445, PressureUnit.INHG, includeUnit = true, locale = Locale.US))

        // 3. formatPressureDelta wraps signed values in BiDi LTR isolate (LRI..PDI) for RTL locales
        val arLocale = Locale.forLanguageTag("ar-EG")
        val arNegDelta = Formatters.formatPressureDelta(-2.4, PressureUnit.HPA, locale = arLocale)
        assertTrue(arNegDelta.startsWith("\u2066") && arNegDelta.endsWith("\u2069"), "RTL negative pressure delta missing LRI..PDI: $arNegDelta")
        val arPosDelta = Formatters.formatPressureDelta(2.4, PressureUnit.HPA, locale = arLocale)
        assertTrue(arPosDelta.startsWith("\u2066") && arPosDelta.endsWith("\u2069"), "RTL positive pressure delta missing LRI..PDI: $arPosDelta")

        // 4. formatPrecipitation compactZero boundary at 0.05 mm never emits "0.0 mm"
        assertEquals("0 mm", Formatters.formatPrecipitation(0.049, PrecipUnit.MM, compactZero = true, locale = Locale.US))
        assertEquals("0.1 mm", Formatters.formatPrecipitation(0.05, PrecipUnit.MM, compactZero = true, locale = Locale.US))
        assertEquals("0 in", Formatters.formatPrecipitation(0.004 * 25.4, PrecipUnit.INCHES, compactZero = true, locale = Locale.US))
        assertEquals("0.01 in", Formatters.formatPrecipitation(0.005 * 25.4, PrecipUnit.INCHES, compactZero = true, locale = Locale.US))

        // 5. Delta vs absolute temperature conversion parity (°F delta = ΔC * 9/5, NOT + 32)
        assertEquals("32°F", Formatters.formatTemperature(0.0, TempUnit.FAHRENHEIT, includeUnitSymbol = true, locale = Locale.US))
        assertEquals("±4.5°", Formatters.formatHalfSpread(5.0, TempUnit.FAHRENHEIT, locale = Locale.US))
        assertEquals("9.0°", Formatters.formatDelta(5.0, io.github.brunoalumn.skysplit.core.model.MetricKind.TEMP, tempUnit = TempUnit.FAHRENHEIT, locale = Locale.US))
    }

    @Test
    fun `temperatureRange prevents double-minus on negative bounds and uses en-dash when non-negative`() {
        // Both negative -> " to " with true minus signs (never "−14.2°−−9.2°" or "−14.2°–−9.2°")
        assertEquals(
            "−14.2° to −9.2°",
            Formatters.temperatureRange(-14.2, -9.2, TempUnit.CELSIUS, decimals = 1, locale = Locale.US),
        )
        // Negative to positive -> " to "
        assertEquals(
            "−4° to 6°",
            Formatters.temperatureRange(-4.0, 6.0, TempUnit.CELSIUS, decimals = 0, locale = Locale.US),
        )
        // Positive to negative (defensive) -> " to "
        assertEquals(
            "2° to −3°",
            Formatters.temperatureRange(2.0, -3.0, TempUnit.CELSIUS, decimals = 0, locale = Locale.US),
        )
        // Both non-negative -> crisp en-dash
        assertEquals(
            "5.8°–8.4°",
            Formatters.temperatureRange(5.8, 8.4, TempUnit.CELSIUS, decimals = 1, locale = Locale.US),
        )
        assertEquals(
            "16°–20°",
            Formatters.temperatureRange(16.0, 20.0, TempUnit.CELSIUS, decimals = 0, locale = Locale.US),
        )
        // Negative zero rounds to 0° (non-negative) -> en-dash
        assertEquals(
            "0°–5°",
            Formatters.temperatureRange(-0.2, 5.0, TempUnit.CELSIUS, decimals = 0, locale = Locale.US),
        )
        // Fahrenheit conversion: -14.2°C..−9.2°C = 6.4°F..15.4°F (both positive -> en-dash)
        assertEquals(
            "6.4°–15.4°",
            Formatters.temperatureRange(-14.2, -9.2, TempUnit.FAHRENHEIT, decimals = 1, locale = Locale.US),
        )
        // Fahrenheit negative bound: -25°C..-18°C = −13°F..0°F -> " to "
        assertEquals(
            "−13° to 0°",
            Formatters.temperatureRange(-25.0, -18.0, TempUnit.FAHRENHEIT, decimals = 0, locale = Locale.US),
        )
        // Non-finite inputs degrade safely without throwing or emitting " to " spuriously
        assertEquals(
            "--°–5°",
            Formatters.temperatureRange(Double.NaN, 5.0, TempUnit.CELSIUS, decimals = 0, locale = Locale.US),
        )
    }
}
