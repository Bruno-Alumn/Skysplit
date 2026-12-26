package io.github.brunoalumn.skysplit.data.work

import android.app.NotificationManager
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.widget.WidgetDeepLink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class NotificationAndQuietHoursTest {

    // 2026-06-15T12:00:00Z (Monday noon UTC)
    private val noonUtc = utcMillis(2026, Calendar.JUNE, 15, 12, 0)
    private val hourMs = ForecastAligner.HOUR_MILLIS

    private val lisbon = City(
        id = "pt:lisbon",
        name = "Lisbon",
        country = "Portugal",
        latitude = 38.7223,
        longitude = -9.1393,
        timeZoneId = "UTC",
    )

    private val tokyo = City(
        id = "jp:tokyo",
        name = "Tokyo",
        country = "Japan",
        latitude = 35.6762,
        longitude = 139.6503,
        timeZoneId = "Asia/Tokyo",
    )

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }.timeInMillis

    private fun localMillis(tz: TimeZone, year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(tz).apply {
            clear()
            set(year, month, day, hour, minute, 0)
        }.timeInMillis

    private fun buildModelForecast(
        model: WeatherModel,
        startMillis: Long = noonUtc,
        hours: Int = 24,
        tempAt: (Int) -> Double = { 20.0 },
        rainAt: (Int) -> Double = { 0.0 },
        gustAt: (Int) -> Double = { 4.0 },
    ): ModelForecast = ModelForecast(
        model = model,
        fetchedAtMillis = startMillis,
        points = (0 until hours).map { h ->
            ForecastPoint(
                epochMillis = startMillis + h * hourMs,
                temperatureC = tempAt(h),
                precipitationMm = rainAt(h),
                windSpeedMs = 3.0,
                windGustsMs = gustAt(h),
                cloudCoverPct = 25.0,
            )
        },
    )

    @Test
    fun `notification channels are distinct idempotent and severe uses high importance`() {
        val specs = SkysplitBackgroundWorker.CHANNEL_SPECS
        assertEquals(3, specs.size)
        assertEquals(specs.size, specs.map { it.id }.distinct().size)

        val severe = specs.first { it.id == SkysplitBackgroundWorker.CHANNEL_ID_SEVERE }
        val rain = specs.first { it.id == SkysplitBackgroundWorker.CHANNEL_ID_RAIN }
        val divergence = specs.first { it.id == SkysplitBackgroundWorker.CHANNEL_ID }

        assertEquals(NotificationManager.IMPORTANCE_HIGH, severe.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, rain.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, divergence.importance)

        for (spec in specs) {
            assertTrue(spec.name.isNotBlank())
            assertTrue(spec.description.isNotBlank())
        }

        // Shared deep-link extra contract matches widget contract identically.
        assertEquals(WidgetDeepLink.EXTRA_CITY_ID, SkysplitBackgroundWorker.EXTRA_CITY_ID)
        assertEquals(WidgetDeepLink.EXTRA_TARGET_TAB, SkysplitBackgroundWorker.EXTRA_TARGET_TAB)
        assertEquals(WidgetDeepLink.EXTRA_DEEP_LINK_SOURCE, SkysplitBackgroundWorker.EXTRA_DEEP_LINK_SOURCE)
    }

    @Test
    fun `notification IDs and deep-link routing stay collision-free across cities and alert kinds`() {
        val cities = listOf("pt:lisbon", "es:madrid", "jp:tokyo", "us:nyc", "no:oslo")
        val allIds = HashSet<Int>()
        for (cityId in cities) {
            for (kind in SkysplitAlertKind.entries) {
                val id = SkysplitBackgroundPolicy.notificationIdFor(cityId, kind)
                assertTrue(id > 0)
                // Deterministic across restarts
                assertEquals(id, SkysplitBackgroundPolicy.notificationIdFor(cityId, kind))
                assertTrue(allIds.add(id), "Collision detected for $cityId / $kind")
            }
        }

        assertEquals(SkysplitTab.RADAR, SkysplitAlertKind.RAIN_STARTING.targetTab)
        assertEquals(SkysplitTab.MODELS, SkysplitAlertKind.SEVERE_WEATHER.targetTab)
        assertEquals(SkysplitTab.MODELS, SkysplitAlertKind.DIVERGENCE.targetTab)

        val uriWithSpaces = SkysplitBackgroundPolicy.alertDeepLinkUri("São Paulo 1", SkysplitAlertKind.RAIN_STARTING)
        assertTrue(uriWithSpaces.startsWith("skysplit://alert/rain/"))
        assertFalse(uriWithSpaces.contains(" "))
        assertNotEquals(
            SkysplitBackgroundPolicy.alertDeepLinkUri("pt:lisbon", SkysplitAlertKind.SEVERE_WEATHER),
            SkysplitBackgroundPolicy.alertDeepLinkUri("pt:lisbon", SkysplitAlertKind.DIVERGENCE),
        )
    }

    @Test
    fun `divergence notifications honor precip wind temperature and 12h vs 24h unit preferences`() {
        // 1. Rain divergence: ECMWF sees 7.62 mm (0.30 in) over 3h at 14:00-16:00; GFS & ICON dry
        val rainForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                rainAt = { h -> if (h in 2..4) 2.54 else 0.0 },
            ),
            WeatherModel.GFS to buildModelForecast(model = WeatherModel.GFS, rainAt = { 0.0 }),
            WeatherModel.ICON to buildModelForecast(model = WeatherModel.ICON, rainAt = { 0.0 }),
        )
        val rainComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = rainForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            nowMillis = noonUtc,
        )

        val rainInches12h = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = rainComparison,
            settings = AppSettings(
                divergenceAlertsEnabled = true,
                precipUnit = PrecipUnit.INCHES,
                clockFormat = ClockFormat.H12,
            ),
            resolvedClock = ClockFormat.H12,
            locale = Locale.US,
        )
        assertNotNull(rainInches12h)
        assertTrue(rainInches12h!!.contains("0.30 in"), "Expected inches in: $rainInches12h")
        assertTrue(rainInches12h.contains("2 PM"), "Expected 12h time in: $rainInches12h")

        val rainMm24h = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = rainComparison,
            settings = AppSettings(
                divergenceAlertsEnabled = true,
                precipUnit = PrecipUnit.MM,
                clockFormat = ClockFormat.H24,
            ),
            resolvedClock = ClockFormat.H24,
            locale = Locale.US,
        )
        assertNotNull(rainMm24h)
        assertTrue(rainMm24h!!.contains("7.6 mm"), "Expected mm in: $rainMm24h")
        assertTrue(rainMm24h.contains("14:00"), "Expected 24h time in: $rainMm24h")

        // 2. Gust divergence: ECMWF sees 20 m/s (~72 km/h, ~45 mph, ~39 kt) at 15:00; GFS & ICON calm
        val gustForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                gustAt = { h -> if (h == 3) 20.0 else 4.0 },
            ),
            WeatherModel.GFS to buildModelForecast(model = WeatherModel.GFS, gustAt = { 4.0 }),
            WeatherModel.ICON to buildModelForecast(model = WeatherModel.ICON, gustAt = { 4.0 }),
        )
        val gustComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = gustForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            nowMillis = noonUtc,
        )

        val gustMph12h = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = gustComparison,
            settings = AppSettings(divergenceAlertsEnabled = true, windUnit = WindUnit.MPH),
            resolvedClock = ClockFormat.H12,
            locale = Locale.US,
        )
        assertNotNull(gustMph12h)
        assertTrue(gustMph12h!!.contains("45 mph"), "Expected mph in: $gustMph12h")
        assertTrue(gustMph12h.contains("3 PM"), "Expected 12h time in: $gustMph12h")

        val gustKnots = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = gustComparison,
            settings = AppSettings(divergenceAlertsEnabled = true, windUnit = WindUnit.KNOTS),
            resolvedClock = ClockFormat.H24,
            locale = Locale.US,
        )
        assertNotNull(gustKnots)
        assertTrue(gustKnots!!.contains("39 kt"), "Expected kt in: $gustKnots")
        assertTrue(gustKnots.contains("15:00"), "Expected 24h time in: $gustKnots")

        // 3. Daytime temperature divergence: 25°C (77°F) vs 15°C (59°F) at 16:00
        val tempForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                tempAt = { h -> if (h == 4) 25.0 else 18.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                tempAt = { h -> if (h == 4) 15.0 else 18.0 },
            ),
        )
        val tempComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = tempForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )

        val tempF12h = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = tempComparison,
            settings = AppSettings(divergenceAlertsEnabled = true, tempUnit = TempUnit.FAHRENHEIT),
            resolvedClock = ClockFormat.H12,
            locale = Locale.US,
        )
        assertNotNull(tempF12h)
        assertTrue(tempF12h!!.contains("77°F") && tempF12h.contains("59°F"), "Expected °F in: $tempF12h")
        assertTrue(tempF12h.contains("4 PM"), "Expected 12h time in: $tempF12h")

        val tempC24h = SkysplitAlertEvaluator.detectDivergenceAlertMessage(
            comparison = tempComparison,
            settings = AppSettings(divergenceAlertsEnabled = true, tempUnit = TempUnit.CELSIUS),
            resolvedClock = ClockFormat.H24,
            locale = Locale.US,
        )
        assertNotNull(tempC24h)
        assertTrue(tempC24h!!.contains("25°C") && tempC24h.contains("15°C"), "Expected °C in: $tempC24h")
        assertTrue(tempC24h.contains("16:00"), "Expected 24h time in: $tempC24h")
    }

    @Test
    fun `rain starting alert uses stable hour-bucket fingerprint across countdown changes and honors units`() {
        // Rain starts at 13:00 UTC (1 hour from noon) with 2.54 mm/h (0.10 in/h, Moderate)
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                rainAt = { h -> if (h == 1) 2.54 else 0.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                rainAt = { h -> if (h == 1) 2.54 else 0.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            rainStartingAlertsEnabled = true,
            severeWeatherAlertsEnabled = false,
            precipUnit = PrecipUnit.INCHES,
            clockFormat = ClockFormat.H12,
        )

        val run1 = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = comparison,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H12,
            nowMillis = noonUtc + 15L * 60_000L, // 45 min before rain
            locale = Locale.US,
        )
        val run2 = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = comparison,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H12,
            nowMillis = noonUtc + 25L * 60_000L, // 35 min before rain
            locale = Locale.US,
        )

        assertNotNull(run1)
        assertNotNull(run2)
        assertEquals(SkysplitAlertKind.RAIN_STARTING, run1!!.kind)
        assertTrue(run1.body.contains("1 PM"), "Expected 12h clock in: ${run1.body}")
        assertTrue(run1.body.contains("0.10 in/h"), "Expected inch rate in: ${run1.body}")
        assertNotEquals(run1.body, run2!!.body) // Countdown text changed (~45 min -> ~35 min)
        assertEquals(run1.fingerprint, run2.fingerprint) // Fingerprint stays STABLE!

        val historyAfterRun1 = AlertDedupeTracker.recordSent(
            fingerprint = run1.fingerprint,
            nowMillis = noonUtc + 15L * 60_000L,
            history = emptyMap(),
            severityRank = run1.severityRank,
        )
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = run2.fingerprint,
                cooldownMillis = run2.cooldownMillis,
                nowMillis = noonUtc + 25L * 60_000L,
                history = historyAfterRun1,
                severityRank = run2.severityRank,
            ),
        )
    }

    @Test
    fun `alert evaluator respects priority order and individual feature toggles`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                rainAt = { h -> if (h == 1) 5.0 else 0.0 },
                tempAt = { h -> if (h == 3) 38.0 else 20.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                rainAt = { h -> if (h == 1) 5.0 else 0.0 },
                tempAt = { h -> if (h == 3) 38.0 else 20.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val official = listOf(
            WeatherAdvisory(
                id = "nws:tornado:1",
                kind = WeatherAdvisoryKind.OFFICIAL,
                severity = WeatherAdvisorySeverity.EXTREME,
                title = "Tornado Warning",
                summary = "Take shelter immediately",
                source = "NOAA NWS",
                onsetMillis = noonUtc,
                expiresMillis = noonUtc + 2 * hourMs,
                isOfficial = true,
            ),
        )

        // Master toggle OFF -> returns null even with official extreme warning
        assertNull(
            SkysplitAlertEvaluator.evaluate(
                city = lisbon,
                comparison = comparison,
                officialWarnings = official,
                settings = AppSettings(divergenceAlertsEnabled = false),
                resolvedClock = ClockFormat.H24,
                nowMillis = noonUtc,
            ),
        )

        // Severe beats rain starting
        val severe = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = comparison,
            officialWarnings = official,
            settings = AppSettings(
                divergenceAlertsEnabled = true,
                severeWeatherAlertsEnabled = true,
                rainStartingAlertsEnabled = true,
            ),
            resolvedClock = ClockFormat.H24,
            nowMillis = noonUtc,
        )
        assertNotNull(severe)
        assertEquals(SkysplitAlertKind.SEVERE_WEATHER, severe!!.kind)
        assertEquals(WeatherAdvisorySeverity.EXTREME, severe.advisorySeverity)
        assertTrue(severe.isOfficialAdvisory)

        // Severe OFF -> falls through to Rain starting
        val rain = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = comparison,
            officialWarnings = official,
            settings = AppSettings(
                divergenceAlertsEnabled = true,
                severeWeatherAlertsEnabled = false,
                rainStartingAlertsEnabled = true,
            ),
            resolvedClock = ClockFormat.H24,
            nowMillis = noonUtc,
        )
        assertNotNull(rain)
        assertEquals(SkysplitAlertKind.RAIN_STARTING, rain!!.kind)
    }

    @Test
    fun `dedupe tracker persists across restarts supports multiple cities and bounds storage`() {
        val t0 = noonUtc
        var history = emptyMap<String, AlertDedupeEntry>()
        history = AlertDedupeTracker.recordSent("severe|pt:lisbon|w1|EXTREME", t0, history)
        history = AlertDedupeTracker.recordSent("rain|jp:tokyo|494000", t0 + 10L * 60_000L, history)

        // Simulate process restart via encode -> decode round-trip
        val encoded = AlertDedupeTracker.encode(history)
        val restored = AlertDedupeTracker.decode(encoded + "\nmalformed-line\nbad\tentry\n")
        assertEquals(2, restored.size)

        // Both Lisbon and Tokyo remain suppressed within their cooldowns
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "severe|pt:lisbon|w1",
                cooldownMillis = SkysplitAlertKind.SEVERE_WEATHER.cooldownMillis,
                nowMillis = t0 + 2L * hourMs,
                history = restored,
                severityRank = WeatherAdvisorySeverity.EXTREME.rank,
            ),
        )
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "rain|jp:tokyo|494000",
                cooldownMillis = SkysplitAlertKind.RAIN_STARTING.cooldownMillis,
                nowMillis = t0 + 1L * hourMs,
                history = restored,
            ),
        )

        // After 2h cooldown expires for Tokyo rain, it is allowed again
        assertFalse(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "rain|jp:tokyo|494000",
                cooldownMillis = SkysplitAlertKind.RAIN_STARTING.cooldownMillis,
                nowMillis = t0 + 10L * 60_000L + 2L * hourMs,
                history = restored,
            ),
        )

        // Minor backward NTP skew (-2 min) still suppresses; large backward jump (-2h) does not permanently lock out
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "severe|pt:lisbon|w1",
                cooldownMillis = 4L * hourMs,
                nowMillis = t0 - 2L * 60_000L,
                history = restored,
                severityRank = WeatherAdvisorySeverity.EXTREME.rank,
            ),
        )
        assertFalse(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "severe|pt:lisbon|w1",
                cooldownMillis = 4L * hourMs,
                nowMillis = t0 - 2L * hourMs,
                history = restored,
                severityRank = WeatherAdvisorySeverity.EXTREME.rank,
            ),
        )

        // Legacy upgrade compatibility
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "legacy-fp",
                cooldownMillis = 4L * hourMs,
                nowMillis = t0 + hourMs,
                history = emptyMap(),
                legacyFingerprint = "legacy-fp",
                legacySentMillis = t0,
            ),
        )

        // Bounded size cap & old-entry pruning
        var big = emptyMap<String, AlertDedupeEntry>()
        for (i in 0 until 90) {
            big = AlertDedupeTracker.recordSent("fp:$i", t0 + i * 60_000L, big)
        }
        assertEquals(AlertDedupeTracker.MAX_DEDUPE_ENTRIES, big.size)
        assertFalse("fp:0" in big)
        assertTrue("fp:89" in big)

        // Entries older than 48h are pruned automatically
        val afterThreeDays = AlertDedupeTracker.recordSent("fp:fresh", t0 + 72L * hourMs, big)
        assertEquals(1, afterThreeDays.size)
        assertTrue("fp:fresh" in afterThreeDays)
    }

    @Test
    fun `quiet hours handles wrap-around same-day equal bounds negative hours and half-hour timezones`() {
        val utc = TimeZone.getTimeZone("UTC")

        // Overnight wrap-around 22:00..07:00
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 21, 59), 22, 7, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 22, 0), 22, 7, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 23, 59), 22, 7, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 16, 0, 0), 22, 7, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 16, 6, 59), 22, 7, utc))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 16, 7, 0), 22, 7, utc))

        // Same-day window 13:00..15:00
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 12, 59), 13, 15, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 13, 0), 13, 15, utc))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 14, 59), 13, 15, utc))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 15, 0), 13, 15, utc))

        // Equal start == end (empty window -> never quiet)
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 22, 0), 22, 22, utc))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 0, 0), 0, 0, utc))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 0, 0), 24, 0, utc))

        // Out-of-range / negative hours (-2..31 normalizes to 22..7)
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 23, 0), -2, 31, utc))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 12, 0), -2, 31, utc))

        // Half-hour timezone (Asia/Kolkata UTC+05:30): 16:30 UTC == 22:00 IST, 01:30 UTC == 07:00 IST
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 16, 29), 22, 7, kolkata))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 15, 16, 30), 22, 7, kolkata))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 16, 1, 29), 22, 7, kolkata))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.JUNE, 16, 1, 30), 22, 7, kolkata))
    }

    @Test
    fun `quiet hours handles DST spring-forward and fall-back transitions cleanly`() {
        val ny = TimeZone.getTimeZone("America/New_York")

        // Spring forward: 2026-03-08 01:59 EST (06:59Z) -> 03:00 EDT (07:00Z); 02:xx does not exist.
        val beforeSpringGap = utcMillis(2026, Calendar.MARCH, 8, 6, 59) // 01:59 EST
        val afterSpringGap = utcMillis(2026, Calendar.MARCH, 8, 7, 0)   // 03:00 EDT
        val springMorningExit = utcMillis(2026, Calendar.MARCH, 8, 11, 0) // 07:00 EDT

        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(beforeSpringGap, 22, 7, ny))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(afterSpringGap, 22, 7, ny))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(springMorningExit, 22, 7, ny))

        // Window starting on skipped 02:00 hour (2..4)
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(beforeSpringGap, 2, 4, ny))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(afterSpringGap, 2, 4, ny))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(utcMillis(2026, Calendar.MARCH, 8, 8, 0), 2, 4, ny))

        // Fall back: 2026-11-01 01:30 EDT (05:30Z) -> 01:30 EST (06:30Z) repeated hour -> 02:00 EST (07:00Z)
        val first130 = utcMillis(2026, Calendar.NOVEMBER, 1, 5, 30)  // 01:30 EDT
        val second130 = utcMillis(2026, Calendar.NOVEMBER, 1, 6, 30) // 01:30 EST
        val twoAmEst = utcMillis(2026, Calendar.NOVEMBER, 1, 7, 0)   // 02:00 EST

        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(first130, 22, 7, ny))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(second130, 22, 7, ny))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(first130, 2, 7, ny))
        assertFalse(SkysplitBackgroundPolicy.isInQuietHours(second130, 2, 7, ny))
        assertTrue(SkysplitBackgroundPolicy.isInQuietHours(twoAmEst, 2, 7, ny))
    }

    @Test
    fun `quiet hours uses device local timezone rather than remote city timezone and applies severe bypass deterministically`() {
        val madridTz = TimeZone.getTimeZone("Europe/Madrid") // CEST = UTC+2 in June
        // 13:00 UTC -> 15:00 Madrid (daytime!), 22:00 Tokyo (Tokyo night!)
        val madridAfternoonTokyoNight = utcMillis(2026, Calendar.JUNE, 15, 13, 0)
        // 21:00 UTC -> 23:00 Madrid (Madrid quiet!), 06:00 Tokyo (still quiet) / 22:00 UTC -> 00:00 Madrid, 07:00 Tokyo (Tokyo day!)
        val madridNightTokyoMorning = utcMillis(2026, Calendar.JUNE, 15, 22, 0)

        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            severeWeatherAlertsEnabled = true,
            rainStartingAlertsEnabled = true,
            quietHoursEnabled = true,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
        )

        // Device in Madrid at 15:00 local -> NOT quiet even though remote city Tokyo is 22:00!
        assertTrue(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.RAIN_STARTING,
                settings = settings,
                nowMillis = madridAfternoonTokyoNight,
                deviceTimeZone = madridTz,
            ),
        )
        // Meanwhile rain notification text for Tokyo still formats in Tokyo's timezone (23:00 JST)
        val tokyoRainForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                startMillis = madridAfternoonTokyoNight,
                rainAt = { h -> if (h == 1) 2.0 else 0.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                startMillis = madridAfternoonTokyoNight,
                rainAt = { h -> if (h == 1) 2.0 else 0.0 },
            ),
        )
        val tokyoComparison = ConsensusEngine.compute(
            city = tokyo,
            modelForecasts = tokyoRainForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = madridAfternoonTokyoNight,
        )
        val tokyoAlert = SkysplitAlertEvaluator.evaluate(
            city = tokyo,
            comparison = tokyoComparison,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = madridAfternoonTokyoNight,
        )
        assertNotNull(tokyoAlert)
        assertTrue(tokyoAlert!!.body.contains("23:00"), "Expected Tokyo local time 23:00 in: ${tokyoAlert.body}")

        // Device in Madrid at 00:00 local -> quiet even though Tokyo is 07:00!
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.RAIN_STARTING,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
            ),
        )
        // Default policy silences severe alerts during quiet hours
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.SEVERE_WEATHER,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
                advisorySeverity = WeatherAdvisorySeverity.EXTREME,
                isOfficialAdvisory = true,
                allowExtremeOfficialBypass = false,
            ),
        )
        // Explicit extreme-official bypass allows ONLY official EXTREME warnings during quiet hours
        assertTrue(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.SEVERE_WEATHER,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
                advisorySeverity = WeatherAdvisorySeverity.EXTREME,
                isOfficialAdvisory = true,
                allowExtremeOfficialBypass = true,
            ),
        )
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.SEVERE_WEATHER,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
                advisorySeverity = WeatherAdvisorySeverity.EXTREME,
                isOfficialAdvisory = false,
                allowExtremeOfficialBypass = true,
            ),
        )
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.SEVERE_WEATHER,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
                advisorySeverity = WeatherAdvisorySeverity.SEVERE,
                isOfficialAdvisory = true,
                allowExtremeOfficialBypass = true,
            ),
        )
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.DIVERGENCE,
                settings = settings,
                nowMillis = madridNightTokyoMorning,
                deviceTimeZone = madridTz,
                allowExtremeOfficialBypass = true,
            ),
        )

        // Quiet hours disabled -> delivers at midnight local time
        assertTrue(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.DIVERGENCE,
                settings = settings.copy(quietHoursEnabled = false),
                nowMillis = localMillis(madridTz, 2026, Calendar.JUNE, 16, 0, 30),
                deviceTimeZone = madridTz,
            ),
        )
    }

    @Test
    fun `rain starting alert uses singular model label for single model and honors non-US locales`() {
        val singleModelForecast = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                rainAt = { h -> if (h == 1) 2.5 else 0.0 },
            ),
        )
        val singleComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = singleModelForecast,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = noonUtc,
        )
        val settings = AppSettings(
            enabledModels = setOf(WeatherModel.ECMWF),
            divergenceAlertsEnabled = true,
            rainStartingAlertsEnabled = true,
            severeWeatherAlertsEnabled = false,
            precipUnit = PrecipUnit.MM,
            clockFormat = ClockFormat.H24,
        )

        val enAlert = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = singleComparison,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = noonUtc + 15L * 60_000L,
            locale = Locale.US,
        )
        assertNotNull(enAlert)
        assertTrue(enAlert!!.body.contains("1 model"), "Expected singular '1 model' in: ${enAlert.body}")
        assertFalse(enAlert.body.contains("1/1 models"), "Must never emit '1/1 models': ${enAlert.body}")

        val deAlert = SkysplitAlertEvaluator.evaluate(
            city = lisbon,
            comparison = singleComparison,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = noonUtc + 15L * 60_000L,
            locale = Locale.GERMANY,
        )
        assertNotNull(deAlert)
        assertTrue(deAlert!!.body.contains("2,5 mm/h"), "Expected German decimal comma in: ${deAlert.body}")
    }

    @Test
    fun `fresh cache validation Doze offline retry widget fetch policy and WorkManager schedule stay resilient`() {
        val validEcmwf = buildModelForecast(WeatherModel.ECMWF)
        val validGfs = buildModelForecast(WeatherModel.GFS)
        val erroredEcmwf = ModelForecast(WeatherModel.ECMWF, noonUtc, points = emptyList(), error = "Offline")
        val emptyGfs = ModelForecast(WeatherModel.GFS, noonUtc, points = emptyList(), error = null)

        // All-errored or empty-points fresh cache must NOT be reused
        assertFalse(SkysplitBackgroundPolicy.hasUsableFreshForecasts(null, setOf(WeatherModel.ECMWF)))
        assertFalse(SkysplitBackgroundPolicy.hasUsableFreshForecasts(emptyList(), setOf(WeatherModel.ECMWF)))
        assertFalse(
            SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                forecasts = listOf(erroredEcmwf, emptyGfs),
                enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            ),
        )
        // Fresh cache missing newly enabled global model forces refresh
        assertFalse(
            SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                forecasts = listOf(validEcmwf),
                enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            ),
        )
        // Missing Spain-only AEMET on non-Spain city does NOT force unnecessary refetch
        assertTrue(
            SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                forecasts = listOf(validEcmwf, validGfs),
                enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.AEMET),
            ),
        )

        // Doze/offline retry triggers when fetch attempted and yielded 0 valid forecasts up to cap
        assertTrue(SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(attemptedFetch = true, validForecastCount = 0, runAttemptCount = 0))
        assertTrue(SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(attemptedFetch = true, validForecastCount = 0, runAttemptCount = 1))
        assertFalse(SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(attemptedFetch = true, validForecastCount = 0, runAttemptCount = 2))
        assertFalse(SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(attemptedFetch = true, validForecastCount = 1, runAttemptCount = 0))
        assertFalse(SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(attemptedFetch = false, validForecastCount = 0, runAttemptCount = 0))

        // Placed widgets still trigger active-city refresh even when alerts are off or in quiet hours
        assertTrue(SkysplitBackgroundPolicy.shouldFetchActiveCityForecast(shouldCheckAlerts = false, hasActiveCity = true, hasPlacedWidgets = true))
        assertTrue(SkysplitBackgroundPolicy.shouldFetchActiveCityForecast(shouldCheckAlerts = true, hasActiveCity = true, hasPlacedWidgets = false))
        assertFalse(SkysplitBackgroundPolicy.shouldFetchActiveCityForecast(shouldCheckAlerts = false, hasActiveCity = true, hasPlacedWidgets = false))
        assertFalse(SkysplitBackgroundPolicy.shouldFetchActiveCityForecast(shouldCheckAlerts = true, hasActiveCity = false, hasPlacedWidgets = true))

        // WorkManager scheduler uses UPDATE policy (updates constraints/backoff cleanly without duplicating work)
        assertEquals(ExistingPeriodicWorkPolicy.UPDATE, SkysplitWorkScheduler.WORK_POLICY)
        val workSpec = SkysplitWorkScheduler.buildPeriodicWorkRequest().workSpec
        assertEquals(NetworkType.CONNECTED, workSpec.constraints.requiredNetworkType)
        assertTrue(workSpec.constraints.requiresBatteryNotLow())
        assertEquals(BackoffPolicy.EXPONENTIAL, workSpec.backoffPolicy)
        assertEquals(6L * 3_600_000L, workSpec.intervalDuration)
        assertEquals(30L * 60_000L, workSpec.backoffDelayDuration)
    }

    @Test
    fun `mid-flight timezone change re-evaluates quiet hours at delivery time`() {
        // 2026-06-15 21:30 UTC: 17:30 EDT in New York (daytime), 23:30 CEST in Madrid (quiet hours!)
        val flightInstant = utcMillis(2026, Calendar.JUNE, 15, 21, 30)
        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            quietHoursEnabled = true,
            quietHoursStartHour = 22,
            quietHoursEndHour = 7,
        )
        assertTrue(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.DIVERGENCE,
                settings = settings,
                nowMillis = flightInstant,
                deviceTimeZone = TimeZone.getTimeZone("America/New_York"),
            ),
        )
        assertFalse(
            SkysplitBackgroundPolicy.shouldDeliverAlert(
                kind = SkysplitAlertKind.DIVERGENCE,
                settings = settings,
                nowMillis = flightInstant,
                deviceTimeZone = TimeZone.getTimeZone("Europe/Madrid"),
            ),
        )
    }

    @Test
    fun `stale forecasts and stale official warnings over 3h are strictly suppressed while fresh official warnings still alert`() {
        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            severeWeatherAlertsEnabled = true,
            rainStartingAlertsEnabled = true,
        )
        val stormyForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                startMillis = noonUtc,
                rainAt = { h -> if (h in 1..4) 10.0 else 0.0 },
                gustAt = { h -> if (h == 4) 27.0 else 4.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                startMillis = noonUtc,
                rainAt = { 0.0 },
                gustAt = { h -> if (h == 4) 26.0 else 4.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = stormyForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )

        // 2h59m after fetch -> still fresh and alerts normally
        val almostStale = noonUtc + 3L * hourMs - 60_000L
        assertTrue(SkysplitBackgroundPolicy.isComparisonFreshForAlerts(comparison, almostStale))
        assertTrue(
            SkysplitAlertEvaluator.evaluateCandidates(
                city = lisbon,
                comparison = comparison,
                officialWarnings = emptyList(),
                settings = settings,
                resolvedClock = ClockFormat.H24,
                nowMillis = almostStale,
            ).isNotEmpty(),
        )

        // Exactly 3h after fetch -> stale! Zero consensus severe, rain-starting, or divergence alerts may fire.
        val stale3h = noonUtc + SkysplitBackgroundPolicy.MAX_ALERT_FORECAST_AGE_MILLIS
        assertFalse(SkysplitBackgroundPolicy.isComparisonFreshForAlerts(comparison, stale3h))
        assertTrue(
            SkysplitAlertEvaluator.evaluateCandidates(
                city = lisbon,
                comparison = comparison,
                officialWarnings = emptyList(),
                settings = settings,
                resolvedClock = ClockFormat.H24,
                nowMillis = stale3h,
            ).isEmpty(),
        )

        // Future-poisoned (+10 min) forecast timestamp -> rejected for alerts
        val futurePoisoned = comparison.copy(lastUpdatedMillis = noonUtc + 10L * 60_000L)
        assertFalse(SkysplitBackgroundPolicy.isComparisonFreshForAlerts(futurePoisoned, noonUtc))
        assertTrue(
            SkysplitAlertEvaluator.evaluateCandidates(
                city = lisbon,
                comparison = futurePoisoned,
                officialWarnings = emptyList(),
                settings = settings,
                resolvedClock = ClockFormat.H24,
                nowMillis = noonUtc,
            ).isEmpty(),
        )

        // Stale 3h forecast + FRESH official warning (fetched 10m ago) -> official warning STILL fires, consensus does NOT
        val freshOfficial = WeatherAdvisory(
            id = "nws:storm-1",
            kind = WeatherAdvisoryKind.OFFICIAL,
            severity = WeatherAdvisorySeverity.EXTREME,
            title = "Severe Thunderstorm Warning",
            summary = "Damaging winds imminent",
            source = "NWS",
            onsetMillis = stale3h,
            expiresMillis = stale3h + 2L * hourMs,
            isOfficial = true,
        )
        val withFreshOfficial = SkysplitAlertEvaluator.evaluateCandidates(
            city = lisbon,
            comparison = comparison,
            officialWarnings = listOf(freshOfficial),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = stale3h,
            officialWarningsFetchedAtMillis = stale3h - 10L * 60_000L,
        )
        assertEquals(1, withFreshOfficial.size)
        assertTrue(withFreshOfficial[0].isOfficialAdvisory)

        // Stale official warnings cache (>= 3h old) -> suppressed even if expiresMillis is still in the future!
        val withStaleOfficial = SkysplitAlertEvaluator.evaluateCandidates(
            city = lisbon,
            comparison = comparison,
            officialWarnings = listOf(freshOfficial),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = stale3h,
            officialWarningsFetchedAtMillis = stale3h - SkysplitBackgroundPolicy.MAX_ALERT_OFFICIAL_WARNINGS_AGE_MILLIS,
        )
        assertTrue(withStaleOfficial.isEmpty())

        // Past-ended divergence peak (at h=0 = noonUtc) is skipped once nowMillis >= noonUtc + 1h
        val pastDivergenceForecasts = mapOf(
            WeatherModel.ECMWF to buildModelForecast(
                model = WeatherModel.ECMWF,
                startMillis = noonUtc,
                tempAt = { h -> if (h == 0) 30.0 else 18.0 },
            ),
            WeatherModel.GFS to buildModelForecast(
                model = WeatherModel.GFS,
                startMillis = noonUtc,
                tempAt = { h -> if (h == 0) 15.0 else 18.0 },
            ),
        )
        val pastDivComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = pastDivergenceForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        assertNotNull(
            SkysplitAlertEvaluator.detectDivergenceAlertMessage(
                comparison = pastDivComparison,
                settings = settings,
                resolvedClock = ClockFormat.H24,
                nowMillis = noonUtc + 30L * 60_000L,
            ),
        )
        assertNull(
            SkysplitAlertEvaluator.detectDivergenceAlertMessage(
                comparison = pastDivComparison,
                settings = settings,
                resolvedClock = ClockFormat.H24,
                nowMillis = noonUtc + hourMs,
            ),
        )

        // hasUsableFreshForecasts rejects stale individual model fetchedAtMillis even if list is non-empty
        val staleModel = buildModelForecast(WeatherModel.ECMWF, startMillis = noonUtc - hourMs)
        assertFalse(
            SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                forecasts = listOf(staleModel),
                enabledModels = setOf(WeatherModel.ECMWF),
                nowMillis = noonUtc,
                maxAgeMillis = 15L * 60_000L,
            ),
        )
    }

    @Test
    fun `severity escalation bypasses cooldown while same or lower severity and peak-hour shifts stay suppressed without shadowing other alerts`() {
        val t0 = noonUtc
        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            severeWeatherAlertsEnabled = true,
            rainStartingAlertsEnabled = true,
            quietHoursEnabled = false,
        )
        val utc = TimeZone.getTimeZone("UTC")

        // 1. Official warning MODERATE (1) -> same MODERATE suppressed -> escalates to SEVERE (2) bypasses ->
        //    de-escalates to MODERATE (1) suppressed -> escalates to EXTREME (3) bypasses ->
        //    de-escalates to SEVERE (2) suppressed -> after 4h cooldown expires, fires fresh!
        var history = emptyMap<String, AlertDedupeEntry>()
        val key = "severe|pt:lisbon|nws:wind-1"
        val cooldown = SkysplitAlertKind.SEVERE_WEATHER.cooldownMillis

        assertFalse(AlertDedupeTracker.shouldSuppress(key, cooldown, t0, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank))
        history = AlertDedupeTracker.recordSent(key, t0, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank)

        // Same severity within cooldown -> suppressed
        assertTrue(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 20L * 60_000L, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank))

        // Escalation MODERATE -> SEVERE bypasses cooldown
        assertFalse(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 30L * 60_000L, history, severityRank = WeatherAdvisorySeverity.SEVERE.rank))
        history = AlertDedupeTracker.recordSent(key, t0 + 30L * 60_000L, history, severityRank = WeatherAdvisorySeverity.SEVERE.rank)

        // De-escalation SEVERE -> MODERATE stays suppressed (no downgrade spam!)
        assertTrue(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 45L * 60_000L, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank))
        // Same SEVERE stays suppressed
        assertTrue(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 50L * 60_000L, history, severityRank = WeatherAdvisorySeverity.SEVERE.rank))

        // Escalation SEVERE -> EXTREME bypasses cooldown
        assertFalse(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 60L * 60_000L, history, severityRank = WeatherAdvisorySeverity.EXTREME.rank))
        history = AlertDedupeTracker.recordSent(key, t0 + 60L * 60_000L, history, severityRank = WeatherAdvisorySeverity.EXTREME.rank)

        // De-escalation EXTREME -> SEVERE / MODERATE stays suppressed
        assertTrue(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 90L * 60_000L, history, severityRank = WeatherAdvisorySeverity.SEVERE.rank))
        assertTrue(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 95L * 60_000L, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank))

        // After 4h cooldown expires from last send (t0 + 60m + 4h), resets cleanly
        assertFalse(AlertDedupeTracker.shouldSuppress(key, cooldown, t0 + 60L * 60_000L + cooldown, history, severityRank = WeatherAdvisorySeverity.MODERATE.rank))

        // 2. Legacy 2-column encoded entry ("ts\tsevere|city|id|MODERATE") decodes with rank=1:
        //    suppresses MODERATE, allows escalation to EXTREME!
        val legacyEncoded = "$t0\tsevere|pt:lisbon|nws:legacy-1|MODERATE\n"
        val legacyRestored = AlertDedupeTracker.decode(legacyEncoded, nowMillis = t0 + 15L * 60_000L)
        assertTrue(AlertDedupeTracker.shouldSuppress("severe|pt:lisbon|nws:legacy-1", cooldown, t0 + 15L * 60_000L, legacyRestored, severityRank = WeatherAdvisorySeverity.MODERATE.rank))
        assertFalse(AlertDedupeTracker.shouldSuppress("severe|pt:lisbon|nws:legacy-1", cooldown, t0 + 15L * 60_000L, legacyRestored, severityRank = WeatherAdvisorySeverity.EXTREME.rank))

        // 3. Consensus wind gusts shifting peak hour by +1h at same SEVERE severity stays suppressed (no spam!),
        //    while intensifying to EXTREME bypasses cooldown!
        val gustPeakH3 = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = t0, gustAt = { h -> if (h == 3) 21.0 else 4.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = t0, gustAt = { h -> if (h == 3) 21.0 else 4.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = t0,
        )
        val gustPeakH4Same = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = t0, gustAt = { h -> if (h == 4) 21.5 else 4.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = t0, gustAt = { h -> if (h == 4) 21.5 else 4.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = t0,
        )
        val gustPeakH4Extreme = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = t0, gustAt = { h -> if (h == 4) 27.0 else 4.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = t0, gustAt = { h -> if (h == 4) 27.0 else 4.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = t0,
        )
        val cand1 = SkysplitAlertEvaluator.evaluate(lisbon, gustPeakH3, emptyList(), settings, ClockFormat.H24, t0)!!
        val cand2 = SkysplitAlertEvaluator.evaluate(lisbon, gustPeakH4Same, emptyList(), settings, ClockFormat.H24, t0 + 30L * 60_000L)!!
        val cand3 = SkysplitAlertEvaluator.evaluate(lisbon, gustPeakH4Extreme, emptyList(), settings, ClockFormat.H24, t0 + 45L * 60_000L)!!
        assertEquals(cand1.fingerprint, cand2.fingerprint)
        assertEquals(cand1.fingerprint, cand3.fingerprint)
        val consensusHistory = AlertDedupeTracker.recordSent(cand1.fingerprint, t0, emptyMap(), cand1.severityRank)
        assertTrue(AlertDedupeTracker.shouldSuppress(cand2.fingerprint, cand2.cooldownMillis, t0 + 30L * 60_000L, consensusHistory, cand2.severityRank))
        assertFalse(AlertDedupeTracker.shouldSuppress(cand3.fingerprint, cand3.cooldownMillis, t0 + 45L * 60_000L, consensusHistory, cand3.severityRank))

        // 4. Non-shadowing: when severe alert is already in cooldown, unsuppressed rain-starting alert STILL delivers!
        val severeAndRainComp = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(
                    model = WeatherModel.ECMWF,
                    startMillis = t0,
                    rainAt = { h -> if (h == 1) 4.0 else 0.0 },
                    gustAt = { h -> if (h == 3) 22.0 else 4.0 },
                ),
                WeatherModel.GFS to buildModelForecast(
                    model = WeatherModel.GFS,
                    startMillis = t0,
                    rainAt = { h -> if (h == 1) 4.0 else 0.0 },
                    gustAt = { h -> if (h == 3) 22.0 else 4.0 },
                ),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = t0,
        )
        val allCandidates = SkysplitAlertEvaluator.evaluateCandidates(
            city = lisbon,
            comparison = severeAndRainComp,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = t0 + 10L * 60_000L,
        )
        assertTrue(allCandidates.any { it.kind == SkysplitAlertKind.SEVERE_WEATHER })
        assertTrue(allCandidates.any { it.kind == SkysplitAlertKind.RAIN_STARTING })
        // First delivery picks SEVERE_WEATHER
        val firstPick = SkysplitAlertEvaluator.selectDeliverableCandidate(
            candidates = allCandidates,
            settings = settings,
            nowMillis = t0 + 10L * 60_000L,
            deviceTimeZone = utc,
            dedupeHistory = emptyMap(),
        )
        assertEquals(SkysplitAlertKind.SEVERE_WEATHER, firstPick?.kind)
        // Next run while SEVERE_WEATHER is in cooldown picks RAIN_STARTING instead of being shadowed!
        val afterSevereSent = AlertDedupeTracker.recordSent(firstPick!!.fingerprint, t0 + 10L * 60_000L, emptyMap(), firstPick.severityRank)
        val secondPick = SkysplitAlertEvaluator.selectDeliverableCandidate(
            candidates = allCandidates,
            settings = settings,
            nowMillis = t0 + 20L * 60_000L,
            deviceTimeZone = utc,
            dedupeHistory = afterSevereSent,
        )
        assertEquals(SkysplitAlertKind.RAIN_STARTING, secondPick?.kind)

        // 5. Multi-city isolation: Lisbon in cooldown NEVER suppresses Tokyo's identical hazard!
        val tokyoGusts = ConsensusEngine.compute(
            city = tokyo,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = t0, gustAt = { h -> if (h == 3) 22.0 else 4.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = t0, gustAt = { h -> if (h == 3) 22.0 else 4.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = t0,
        )
        val tokyoCandidates = SkysplitAlertEvaluator.evaluateCandidates(
            city = tokyo,
            comparison = tokyoGusts,
            officialWarnings = emptyList(),
            settings = settings,
            resolvedClock = ClockFormat.H24,
            nowMillis = t0 + 20L * 60_000L,
        )
        val tokyoPick = SkysplitAlertEvaluator.selectDeliverableCandidate(
            candidates = tokyoCandidates,
            settings = settings,
            nowMillis = t0 + 20L * 60_000L,
            deviceTimeZone = utc,
            dedupeHistory = afterSevereSent,
        )
        assertNotNull(tokyoPick)
        assertEquals(tokyo.id, tokyoPick!!.cityId)
        assertEquals(SkysplitAlertKind.SEVERE_WEATHER, tokyoPick.kind)

        // 6. decode() caps oversized raw payloads and prunes expired/future-skewed entries on read
        val hugeRaw = buildString {
            for (i in 0 until 100) {
                append("${t0 + i * 1_000L}\t1\tsevere|city$i|w$i\n")
            }
            append("${t0 - 72L * hourMs}\t2\tsevere|old|expired\n")
            append("${t0 + 2L * hourMs}\t3\tsevere|future|poisoned\n")
        }
        val decodedPruned = AlertDedupeTracker.decode(hugeRaw, nowMillis = t0 + 120_000L)
        assertEquals(AlertDedupeTracker.MAX_DEDUPE_ENTRIES, decodedPruned.size)
        assertFalse("severe|old|expired" in decodedPruned)
        assertFalse("severe|future|poisoned" in decodedPruned)
    }

    @Test
    fun `MainActivity deep-link validation accepts internal notification and widget intents and rejects untrusted or malformed payloads`() {
        // 1. Valid notification extras + URI (including spaces / UTF-8)
        val rainUri = SkysplitBackgroundPolicy.alertDeepLinkUri("São Paulo 1", SkysplitAlertKind.RAIN_STARTING)
        val validNotif = MainActivity.parseValidatedDeepLink(
            rawCityId = "São Paulo 1",
            rawTargetTab = "RADAR",
            rawSource = "notif_rain",
            rawDataUri = rainUri,
        )
        assertNotNull(validNotif)
        assertEquals("São Paulo 1", validNotif!!.cityId)
        assertEquals(SkysplitTab.RADAR, validNotif.targetTab)
        assertEquals("notif_rain", validNotif.source)

        // 2. Valid skysplit://alert URI alone (without extras) recovers cityId, tab, and source cleanly
        val uriOnly = MainActivity.parseValidatedDeepLink(
            rawCityId = null,
            rawTargetTab = null,
            rawSource = null,
            rawDataUri = SkysplitBackgroundPolicy.alertDeepLinkUri("pt:lisbon", SkysplitAlertKind.SEVERE_WEATHER),
        )
        assertNotNull(uriOnly)
        assertEquals("pt:lisbon", uriOnly!!.cityId)
        assertEquals(SkysplitTab.MODELS, uriOnly.targetTab)
        assertEquals("notif_severe", uriOnly.source)

        // 3. Valid widget launch intent
        val validWidget = MainActivity.parseValidatedDeepLink(
            rawCityId = "es:madrid",
            rawTargetTab = "MODELS",
            rawSource = WidgetDeepLink.SOURCE_WIDGET_CONSENSUS,
            rawDataUri = WidgetDeepLink.launchUri(WidgetDeepLink.SOURCE_WIDGET_CONSENSUS, 42),
        )
        assertNotNull(validWidget)
        assertEquals("es:madrid", validWidget!!.cityId)
        assertEquals(WidgetDeepLink.SOURCE_WIDGET_CONSENSUS, validWidget.source)

        // 4. Untrusted external callers / malformed payloads are rejected
        assertNull(MainActivity.parseValidatedDeepLink("pt:lisbon", "RADAR", "evil_source", null))
        assertNull(MainActivity.parseValidatedDeepLink("pt:lisbon", "RADAR", null, null))
        assertNull(MainActivity.parseValidatedDeepLink("pt:lisbon", "RADAR", "notif_rain", "https://evil.example/alert"))
        assertNull(MainActivity.parseValidatedDeepLink("pt:lisbon", "RADAR", "notif_severe", rainUri)) // mismatched kind
        assertNull(MainActivity.parseValidatedDeepLink("../etc/passwd", "MODELS", "notif_severe", null))
        assertNull(MainActivity.parseValidatedDeepLink("city\r\nheader", "MODELS", "notif_severe", null))
        assertNull(MainActivity.parseValidatedDeepLink("x".repeat(200), "MODELS", "notif_severe", null))
        assertNull(MainActivity.parseValidatedDeepLink(null, null, null, "skysplit://alert/unknown/pt:lisbon"))
        assertNull(MainActivity.parseValidatedDeepLink(null, null, null, "skysplit://alert/rain/..%2Fsecret"))
    }

    @Test
    fun `divergence and rain-starting fingerprints stay stable across 1h shifts and dedupe guards control chars and signed overflow`() {
        val settings = AppSettings(
            divergenceAlertsEnabled = true,
            severeWeatherAlertsEnabled = false,
            rainStartingAlertsEnabled = true,
        )

        // 1. Rain onset shifting from h=1 (13:00) to h=2 (14:00) keeps stable fingerprint inside 2h cooldown
        val rainAtH1 = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = noonUtc, rainAt = { h -> if (h == 1) 2.5 else 0.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = noonUtc, rainAt = { h -> if (h == 1) 2.5 else 0.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val rainAtH2 = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = noonUtc, rainAt = { h -> if (h == 2) 2.5 else 0.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = noonUtc, rainAt = { h -> if (h == 2) 2.5 else 0.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val rainCand1 = SkysplitAlertEvaluator.evaluate(lisbon, rainAtH1, emptyList(), settings, ClockFormat.H24, noonUtc + 10L * 60_000L)!!
        val rainCand2 = SkysplitAlertEvaluator.evaluate(lisbon, rainAtH2, emptyList(), settings, ClockFormat.H24, noonUtc + 20L * 60_000L)!!
        assertEquals(rainCand1.fingerprint, rainCand2.fingerprint, "1-hour rain onset shift must not bypass 2h cooldown")

        // 2. Divergence peak shifting from h=3 to h=4 keeps stable category fingerprint inside 4h cooldown
        val divAtH3 = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = noonUtc, tempAt = { h -> if (h == 3) 28.0 else 18.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = noonUtc, tempAt = { h -> if (h == 3) 18.0 else 18.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val divAtH4 = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mapOf(
                WeatherModel.ECMWF to buildModelForecast(WeatherModel.ECMWF, startMillis = noonUtc, tempAt = { h -> if (h == 4) 28.0 else 18.0 }),
                WeatherModel.GFS to buildModelForecast(WeatherModel.GFS, startMillis = noonUtc, tempAt = { h -> if (h == 4) 18.0 else 18.0 }),
            ),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = noonUtc,
        )
        val divCand1 = SkysplitAlertEvaluator.evaluate(lisbon, divAtH3, emptyList(), settings.copy(rainStartingAlertsEnabled = false), ClockFormat.H24, noonUtc)!!
        val divCand2 = SkysplitAlertEvaluator.evaluate(lisbon, divAtH4, emptyList(), settings.copy(rainStartingAlertsEnabled = false), ClockFormat.H24, noonUtc + 30L * 60_000L)!!
        assertEquals(divCand1.fingerprint, divCand2.fingerprint, "1-hour divergence peak shift must not bypass 4h cooldown")

        // 3. Control characters in fingerprint survive encode/decode round-trip and still suppress repeats
        val dirtyFp = "severe|pt:lisbon|nws:id\twith\nbreak"
        val recorded = AlertDedupeTracker.recordSent(dirtyFp, noonUtc, emptyMap(), severityRank = 2)
        val roundTripped = AlertDedupeTracker.decode(AlertDedupeTracker.encode(recorded), nowMillis = noonUtc + 10L * 60_000L)
        assertTrue(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = dirtyFp,
                cooldownMillis = 4L * hourMs,
                nowMillis = noonUtc + 10L * 60_000L,
                history = roundTripped,
                severityRank = 2,
            ),
            "Dirty fingerprint with tab/newline must still match after encode/decode",
        )

        // 4. Signed Long.MIN_VALUE elapsed must NOT overflow negation to suppress alerts permanently
        val extremeHistory = mapOf("severe|pt:lisbon|x" to AlertDedupeEntry(sentAtMillis = Long.MAX_VALUE, severityRank = 2))
        assertFalse(
            AlertDedupeTracker.shouldSuppress(
                fingerprint = "severe|pt:lisbon|x",
                cooldownMillis = 4L * hourMs,
                nowMillis = -1L,
                history = extremeHistory,
                severityRank = 2,
            ),
        )

        // 5. Widget refresh policy triggers whenever placed widgets exist even if fresh cache was reused
        assertTrue(SkysplitBackgroundPolicy.shouldRequestWidgetUpdate(updatedForecastCache = false, hasPlacedWidgets = true))
        assertTrue(SkysplitBackgroundPolicy.shouldRequestWidgetUpdate(updatedForecastCache = true, hasPlacedWidgets = false))
        assertFalse(SkysplitBackgroundPolicy.shouldRequestWidgetUpdate(updatedForecastCache = false, hasPlacedWidgets = false))
    }
}
