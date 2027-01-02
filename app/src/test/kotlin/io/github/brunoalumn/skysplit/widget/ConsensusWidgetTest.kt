package io.github.brunoalumn.skysplit.widget

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.HourlyConsensus
import io.github.brunoalumn.skysplit.core.model.MetricEnvelope
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

class ConsensusWidgetTest {

    // 2026-06-21T00:00:00Z — start of UTC day so today has full 24h coverage for High/Low.
    private val dayStartUtc = 1_782_000_000_000L
    private val hourMs = ForecastAligner.HOUR_MILLIS

    private val lisbon = City(
        id = "lisbon",
        name = "Lisbon",
        country = "Portugal",
        latitude = 38.72,
        longitude = -9.15,
        timeZoneId = "UTC",
    )

    private fun buildForecast(
        model: WeatherModel,
        hours: Int = 24,
        fetchedAtMillis: Long = dayStartUtc,
        tempAt: (Int) -> Double,
        rainAt: (Int) -> Double = { 0.0 },
    ): ModelForecast = ModelForecast(
        model = model,
        fetchedAtMillis = fetchedAtMillis,
        points = (0 until hours).map { h ->
            ForecastPoint(
                epochMillis = dayStartUtc + h * hourMs,
                temperatureC = tempAt(h),
                precipitationMm = rainAt(h),
                windSpeedMs = 3.0,
                cloudCoverPct = 20.0,
            )
        },
    )

    private val fiveGlobalModels: Set<WeatherModel> = setOf(
        WeatherModel.ECMWF,
        WeatherModel.GFS,
        WeatherModel.ICON,
        WeatherModel.METEO_FRANCE,
        WeatherModel.MET_NORWAY,
    )

    @Test
    fun `populated dry consensus formats temp spread high agreement dry outlook and H L`() {
        val fetchedAt = dayStartUtc
        val now = dayStartUtc + 5L * 60_000L
        val models = fiveGlobalModels.toList()
        // Current hour (h=0) temps: 13.2, 13.6, 14.0, 14.4, 14.8 -> median 14.0, spread 1.6 (±0.8°)
        // Daily range across 24h: min 3.0 (h=6), max 14.0 (h=0)
        val offsets = listOf(-0.8, -0.4, 0.0, 0.4, 0.8)
        val forecasts = models.mapIndexed { idx, model ->
            val offset = offsets[idx]
            model to buildForecast(
                model = model,
                fetchedAtMillis = fetchedAt,
                tempAt = { h ->
                    val base = when (h) {
                        0 -> 14.0
                        6 -> 3.0
                        else -> 10.0
                    }
                    base + offset
                },
                rainAt = { 0.0 },
            )
        }.toMap()

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = fiveGlobalModels,
            nowMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(tempUnit = TempUnit.CELSIUS),
            nowMillis = now,
            locale = Locale.US,
        )

        assertFalse(display.isPlaceholder)
        assertEquals("Lisbon", display.cityName)
        assertEquals("14°", display.temperatureText)
        assertEquals("±0.8°", display.spreadText)
        assertEquals(AgreementLevel.HIGH, display.agreementLevel)
        assertEquals(WidgetAgreementTone.HIGH, display.agreementTone)
        assertEquals("High", display.agreementText)
        assertEquals("±0.8° · High", display.badgeText)
        assertEquals("Dry · 12 h", display.rainOutlookText)
        assertFalse(display.isRainLikely)
        assertEquals("H 14° · L 3°", display.highLowText)
        assertEquals("5 min ago", display.updatedText)
        assertEquals("5 models", display.modelCountText)
        assertTrue(display.contentDescription.contains("Lisbon 14°"))
    }

    @Test
    fun `late in the evening the high and low are those of tomorrow`() {
        fun displayAt(hour: Int): WidgetDisplayModel {
            val now = dayStartUtc + hour * 3_600_000L
            val forecasts = fiveGlobalModels.associateWith { model ->
                buildForecast(
                    model = model,
                    hours = 72,
                    fetchedAtMillis = now,
                    tempAt = { h -> if (h < 24) 12.0 else if (h == 30) 3.0 else if (h == 38) 17.0 else 10.0 },
                    rainAt = { 0.0 },
                )
            }
            val comparison = ConsensusEngine.compute(lisbon, forecasts, enabledModels = fiveGlobalModels, nowMillis = now)
            return ConsensusWidgetFormatter.format(lisbon, comparison, AppSettings(tempUnit = TempUnit.CELSIUS), now, Locale.US)
        }
        assertEquals("H 12° · L 12°", displayAt(16).highLowText)
        val evening = displayAt(17)
        assertEquals("Tomorrow 17°\u00A0/\u00A03°", evening.highLowText)
        assertTrue(evening.contentDescription.contains("Tomorrow high 17°C, low 3°C"), evening.contentDescription)
    }

    @Test
    fun `populated rainy consensus highlights 4 of 5 rain outlook over next 12 hours`() {
        val models = fiveGlobalModels.toList()
        val forecasts = models.mapIndexed { idx, model ->
            model to buildForecast(
                model = model,
                fetchedAtMillis = dayStartUtc,
                tempAt = { 16.0 + idx * 0.2 },
                // 4 of 5 models see rain at hour 4; 5th model stays dry within 12h (rain only at hour 18)
                rainAt = { h ->
                    when {
                        idx < 4 && h == 4 -> 1.8
                        idx == 4 && h == 18 -> 2.5
                        else -> 0.0
                    }
                },
            )
        }.toMap()

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = fiveGlobalModels,
            nowMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(tempUnit = TempUnit.CELSIUS),
            nowMillis = dayStartUtc + 30_000L,
            locale = Locale.US,
        )

        assertEquals("4/5 rain · 12 h", display.rainOutlookText)
        assertTrue(display.isRainLikely)
        assertEquals("Just now", display.updatedText)
    }

    @Test
    fun `minority rain outlook reports fraction without marking rain as likely`() {
        val models = fiveGlobalModels.toList()
        val forecasts = models.mapIndexed { idx, model ->
            model to buildForecast(
                model = model,
                fetchedAtMillis = dayStartUtc,
                tempAt = { 18.0 },
                rainAt = { h -> if (idx == 0 && h == 3) 0.5 else 0.0 },
            )
        }.toMap()

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = fiveGlobalModels,
            nowMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )

        assertEquals("1/5 rain · 12 h", display.rainOutlookText)
        assertFalse(display.isRainLikely)
    }

    @Test
    fun `fahrenheit conversion converts temperature half-spread and daily high low accurately`() {
        // 0°C -> 32°F, 20°C -> 68°F, 10°C -> 50°F
        // Spread at h=0: 11.0°C - 9.0°C = 2.0°C -> half-spread = 1.0°C = 1.8°F
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                tempAt = { h ->
                    when (h) {
                        0 -> 9.0
                        4 -> 0.0
                        14 -> 20.0
                        else -> 10.0
                    }
                },
            ),
            WeatherModel.GFS to buildForecast(
                model = WeatherModel.GFS,
                tempAt = { h ->
                    when (h) {
                        0 -> 11.0
                        4 -> 0.0
                        14 -> 20.0
                        else -> 10.0
                    }
                },
            ),
        )

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(tempUnit = TempUnit.FAHRENHEIT),
            nowMillis = dayStartUtc + 2L * 3_600_000L,
            locale = Locale.US,
        )

        assertEquals("50°", display.temperatureText)
        assertEquals("±1.8°", display.spreadText)
        assertEquals("H 68° · L 32°", display.highLowText)
        assertEquals("2 h ago", display.updatedText)
    }

    @Test
    fun `single active model omits spread and uses neutral tone with model short name`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                tempAt = { 19.2 },
                rainAt = { 0.0 },
            ),
        )

        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(enabledModels = setOf(WeatherModel.ECMWF)),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )

        assertFalse(display.isPlaceholder)
        assertEquals("19°", display.temperatureText)
        assertNull(display.spreadText)
        assertNull(display.agreementLevel)
        assertEquals(WidgetAgreementTone.NEUTRAL, display.agreementTone)
        assertEquals("ECMWF", display.agreementText)
        assertEquals("ECMWF", display.badgeText)
        assertEquals("1 model", display.modelCountText)
        assertEquals("Dry · 12 h", display.rainOutlookText)
    }

    @Test
    fun `medium and low agreement levels map to matching labels and tones`() {
        // Spread = 4.4°C -> MEDIUM (3.0 < 4.4 <= 6.0)
        val mediumForecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, tempAt = { 12.0 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, tempAt = { 16.4 }),
        )
        val mediumComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = mediumForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )
        val mediumDisplay = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = mediumComparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertEquals(AgreementLevel.MEDIUM, mediumDisplay.agreementLevel)
        assertEquals(WidgetAgreementTone.MEDIUM, mediumDisplay.agreementTone)
        assertEquals("Medium", mediumDisplay.agreementText)
        assertEquals("±2.2°", mediumDisplay.spreadText)

        // Spread = 8.0°C -> LOW (> 6.0)
        val lowForecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, tempAt = { 10.0 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, tempAt = { 18.0 }),
        )
        val lowComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = lowForecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )
        val lowDisplay = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = lowComparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertEquals(AgreementLevel.LOW, lowDisplay.agreementLevel)
        assertEquals(WidgetAgreementTone.LOW, lowDisplay.agreementTone)
        assertEquals("Low", lowDisplay.agreementText)
        assertEquals("±4.0°", lowDisplay.spreadText)
    }

    @Test
    fun `empty cache produces graceful placeholder state with and without city`() {
        val noCity = ConsensusWidgetFormatter.format(
            city = null,
            comparison = null,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertTrue(noCity.isPlaceholder)
        assertEquals("Skysplit", noCity.cityName)
        assertEquals("--°", noCity.temperatureText)
        assertNull(noCity.spreadText)
        assertNull(noCity.agreementLevel)
        assertEquals(WidgetAgreementTone.NEUTRAL, noCity.agreementTone)
        assertEquals("Tap to load", noCity.badgeText)
        assertNull(noCity.rainOutlookText)
        assertNull(noCity.highLowText)
        assertEquals("No cached forecast", noCity.updatedText)

        val withCityEmptyComparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = emptyMap(),
            nowMillis = dayStartUtc,
        )
        val withCity = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = withCityEmptyComparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertTrue(withCity.isPlaceholder)
        assertEquals("Lisbon", withCity.cityName)
        assertEquals("--°", withCity.temperatureText)
        assertNull(withCity.spreadText)
        assertEquals("No cached forecast", withCity.updatedText)
    }

    @Test
    fun `resolveActiveCity respects current location active id and fallback order`() {
        val porto = lisbon.copy(id = "porto", name = "Porto")
        val gpsCity = lisbon.copy(id = "gps", name = "Faro", isCurrentLocation = true)

        assertEquals(
            gpsCity,
            ConsensusWidgetProvider.resolveActiveCity(
                PersistedAppState(
                    savedCities = listOf(lisbon, porto),
                    activeCityId = "porto",
                    currentLocationCity = gpsCity,
                    isUsingCurrentLocation = true,
                ),
            ),
        )
        assertEquals(
            porto,
            ConsensusWidgetProvider.resolveActiveCity(
                PersistedAppState(
                    savedCities = listOf(lisbon, porto),
                    activeCityId = "porto",
                    currentLocationCity = gpsCity,
                    isUsingCurrentLocation = false,
                ),
            ),
        )
        assertEquals(
            lisbon,
            ConsensusWidgetProvider.resolveActiveCity(
                PersistedAppState(
                    savedCities = listOf(lisbon, porto),
                    activeCityId = "missing",
                    currentLocationCity = null,
                    isUsingCurrentLocation = false,
                ),
            ),
        )
        assertNull(ConsensusWidgetProvider.resolveActiveCity(PersistedAppState()))
    }

    @Test
    fun `sparkline widget formatter builds 12h and 48h series with spread bounds rain and ticks`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                hours = 48,
                tempAt = { h -> 12.0 + (h % 24) * 0.4 },
                rainAt = { h -> if (h == 5) 2.4 else 0.0 },
            ),
            WeatherModel.GFS to buildForecast(
                model = WeatherModel.GFS,
                hours = 48,
                tempAt = { h -> 14.0 + (h % 24) * 0.4 },
                rainAt = { h -> if (h == 5) 1.6 else 0.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )

        val h12 = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(tempUnit = TempUnit.CELSIUS),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
            systemIs24Hour = true,
        )
        assertTrue(h12.hasSparkline)
        assertEquals(WidgetHorizon.H12, h12.horizon)
        assertEquals("12 h", h12.horizon.badgeLabel)
        assertEquals(12, h12.samples.size)
        assertEquals(2, h12.modelSeries.size)
        assertEquals("13°", h12.lowTempLabel)
        assertEquals("17°", h12.highTempLabel)
        assertTrue(h12.peakRainMm >= 1.9)
        assertEquals(3, h12.axisTicks.size)
        assertEquals("Now", h12.axisTicks.first().label)
        assertEquals(0f, h12.axisTicks.first().fraction)
        assertEquals(1f, h12.axisTicks.last().fraction)
        assertTrue(h12.contentDescription.contains("Next 12 hours"))

        val h48 = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(tempUnit = TempUnit.FAHRENHEIT),
            horizon = WidgetHorizon.H48,
            nowMillis = dayStartUtc,
            locale = Locale.US,
            systemIs24Hour = false,
        )
        assertTrue(h48.hasSparkline)
        assertEquals(48, h48.samples.size)
        assertEquals("48 h", h48.horizon.badgeLabel)
        assertEquals(4, h48.axisTicks.size)
        assertEquals("Now", h48.axisTicks.first().label)
        // 13°C -> 55°F
        assertEquals("55°", h48.lowTempLabel)
        assertTrue(h48.maxBound - h48.minBound >= 7.2)
    }

    @Test
    fun `sparkline widget formatter handles flat temperatures minimum span and empty cache`() {
        val flatForecast = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                hours = 12,
                tempAt = { 15.0 },
                rainAt = { 0.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = flatForecast,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = dayStartUtc,
        )

        val flatModel = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(enabledModels = setOf(WeatherModel.ECMWF)),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertTrue(flatModel.hasSparkline)
        assertEquals(4.0, flatModel.maxBound - flatModel.minBound, 0.001)
        assertEquals(0.0, flatModel.peakRainMm, 0.001)

        val empty = SparklineWidgetFormatter.format(
            city = null,
            comparison = null,
            settings = AppSettings(),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertFalse(empty.hasSparkline)
        assertTrue(empty.base.isPlaceholder)
        assertTrue(empty.samples.isEmpty())
        assertEquals(WidgetHorizon.H48, WidgetHorizon.H12.toggled())
        assertEquals(WidgetHorizon.H12, WidgetHorizon.H48.toggled())
        assertEquals(WidgetHorizon.H48, WidgetHorizon.fromStored("H48"))
        assertEquals(WidgetHorizon.H12, WidgetHorizon.fromStored("unknown"))
    }

    @Test
    fun `stale cache flags isStale and keeps updated header visible even on narrow widths`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, fetchedAtMillis = dayStartUtc, tempAt = { 17.0 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, fetchedAtMillis = dayStartUtc, tempAt = { 18.0 }),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )

        val fresh = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc + 30L * 60_000L,
            locale = Locale.US,
        )
        assertFalse(fresh.isStale)
        val freshNarrowSpec = ConsensusWidgetFormatter.computeLayoutSpec(
            minWidthDp = 150,
            minHeightDp = 70,
            fontScale = 1.0f,
            model = fresh,
        )
        assertFalse(freshNarrowSpec.showUpdatedInHeader)
        assertFalse(freshNarrowSpec.showFooter)

        val stale = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc + 3L * 3_600_000L,
            locale = Locale.US,
        )
        assertTrue(stale.isStale)
        assertTrue(stale.contentDescription.contains("Cached forecast"))

        val staleNarrowSpec = ConsensusWidgetFormatter.computeLayoutSpec(
            minWidthDp = 130,
            minHeightDp = 64,
            fontScale = 2.0f,
            model = stale,
        )
        assertTrue(staleNarrowSpec.showUpdatedInHeader)
        assertTrue(staleNarrowSpec.tempTextSizeSp < 20f)
        assertTrue(staleNarrowSpec.badgeTextSizeSp < 10f)
        assertTrue(staleNarrowSpec.headerTextSizeSp < 10f)
        assertTrue(staleNarrowSpec.updatedTextSizeSp < 10f)
        assertTrue(staleNarrowSpec.footerTextSizeSp < 10f)
        assertFalse(staleNarrowSpec.showRainOutlook)
        assertTrue(staleNarrowSpec.useCompactStaleBadge)
        assertEquals("Cached", stale.headerUpdatedText(compact = true))
        assertEquals("Cached · 3 h ago", stale.headerUpdatedText(compact = false))
        assertEquals("30 min ago", fresh.headerUpdatedText(compact = false))
    }

    @Test
    fun `contentDescription includes explicit temperature and precipitation units`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                hours = 12,
                tempAt = { 10.0 + it * 0.5 },
                rainAt = { if (it == 3) 2.54 else 0.0 },
            ),
            WeatherModel.GFS to buildForecast(
                model = WeatherModel.GFS,
                hours = 12,
                tempAt = { 10.0 + it * 0.5 },
                rainAt = { if (it == 3) 2.54 else 0.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )

        val imperial = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(
                tempUnit = TempUnit.FAHRENHEIT,
                precipUnit = PrecipUnit.INCHES,
                clockFormat = ClockFormat.H12,
            ),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertEquals("lisbon", imperial.base.cityId)
        assertTrue(imperial.base.contentDescription.contains("50°F"))
        assertTrue(imperial.contentDescription.contains("°F"))
        assertTrue(imperial.contentDescription.contains("0.10 in/h"))

        val metric = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(
                tempUnit = TempUnit.CELSIUS,
                precipUnit = PrecipUnit.MM,
                clockFormat = ClockFormat.H24,
            ),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertTrue(metric.base.contentDescription.contains("10°C"))
        assertTrue(metric.contentDescription.contains("2.5 mm/h"))
    }

    @Test
    fun `sparkline axis ticks honor 12h 24h and system clock preferences`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, hours = 12, tempAt = { 14.0 + it }),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = dayStartUtc,
        )

        val h12Clock = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(clockFormat = ClockFormat.H12),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
            systemIs24Hour = true,
        )
        assertEquals("5a", h12Clock.axisTicks[1].label)
        assertEquals("11a", h12Clock.axisTicks[2].label)

        val h24Clock = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(clockFormat = ClockFormat.H24),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
            systemIs24Hour = false,
        )
        assertEquals("05", h24Clock.axisTicks[1].label)
        assertEquals("11", h24Clock.axisTicks[2].label)

        val sys12 = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(clockFormat = ClockFormat.SYSTEM),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
            systemIs24Hour = false,
        )
        assertEquals("5a", sys12.axisTicks[1].label)
    }

    @Test
    fun `formatters guard non-finite NaN and Infinity values without crashing`() {
        val corruptedHourly = listOf(
            HourlyConsensus(
                epochMillis = dayStartUtc,
                temperatureC = MetricEnvelope(
                    median = Double.NaN,
                    min = Double.NEGATIVE_INFINITY,
                    max = Double.POSITIVE_INFINITY,
                    spread = Double.NaN,
                    count = 2,
                ),
                precipitationMm = MetricEnvelope(
                    median = Double.NaN,
                    min = 0.0,
                    max = Double.NaN,
                    spread = Double.NaN,
                    count = 2,
                ),
                modelValues = mapOf(
                    WeatherModel.ECMWF to ForecastPoint(dayStartUtc, temperatureC = Double.NaN, precipitationMm = Double.NaN),
                ),
            ),
            HourlyConsensus(
                epochMillis = dayStartUtc + hourMs,
                temperatureC = MetricEnvelope(
                    median = 15.0,
                    min = 14.0,
                    max = 16.0,
                    spread = 2.0,
                    count = 2,
                ),
            ),
        )
        val corrupted = ComparisonData(
            city = lisbon,
            models = listOf(WeatherModel.ECMWF, WeatherModel.GFS),
            forecasts = emptyMap(),
            hourly = corruptedHourly,
            days = emptyList(),
            rainTimeline = null,
            biggestSplit = null,
            outdoorWindow = null,
            summaryHeadline = "",
            lastUpdatedMillis = dayStartUtc,
        )

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = corrupted,
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertEquals("--°", display.temperatureText)
        assertNull(display.spreadText)

        // Only 1 finite hour -> sparkline gracefully disables instead of rendering NaN paths.
        val sparkline = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = corrupted,
            settings = AppSettings(),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertFalse(sparkline.hasSparkline)
        assertTrue(sparkline.minBound.isFinite())
        assertTrue(sparkline.maxBound.isFinite())
        assertTrue(sparkline.peakRainMm.isFinite())
    }

    @Test
    fun `sparkline layout spec dampens all text under 2x font and hides chart when height is too tight`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, hours = 12, tempAt = { 15.0 + it * 0.2 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, hours = 12, tempAt = { 16.0 + it * 0.2 }),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )
        val model = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )

        val compact2x = ConsensusWidgetFormatter.computeSparklineLayoutSpec(
            widthDp = 180,
            heightDp = 96,
            fontScale = 2.0f,
            model = model,
        )
        assertTrue(compact2x.isCompactWidth)
        assertFalse(compact2x.showChart)
        assertTrue(compact2x.cityTextSizeSp < 9f)
        assertTrue(compact2x.horizonTextSizeSp < 8f)
        assertTrue(compact2x.tempTextSizeSp < 18f)

        val wideTablet = ConsensusWidgetFormatter.computeSparklineLayoutSpec(
            widthDp = 440,
            heightDp = 200,
            fontScale = 1.0f,
            model = model,
        )
        assertFalse(wideTablet.isCompactWidth)
        assertTrue(wideTablet.showChart)
        assertTrue(wideTablet.chartWidthDp >= 380)
        assertTrue(wideTablet.chartHeightDp >= 90)
    }

    @Test
    fun `sparkline bitmap geometry preserves aspect ratio and enforces strict Binder byte budget`() {
        assertNull(SparklineBitmapRenderer.computeRenderGeometry(widthDp = 100, heightDp = 60, density = 2f))
        assertNull(SparklineBitmapRenderer.computeRenderGeometry(widthDp = 240, heightDp = 30, density = 2f))

        val medium = SparklineBitmapRenderer.computeRenderGeometry(widthDp = 250, heightDp = 70, density = 2.5f)
        assertNotNull(medium)
        assertTrue(medium!!.estimatedBytes <= SparklineBitmapRenderer.MAX_BITMAP_BYTES)
        val expectedAspect = 250.0 / 70.0
        val actualAspect = medium.widthPx.toDouble() / medium.heightPx.toDouble()
        assertTrue(abs(actualAspect - expectedAspect) / expectedAspect < 0.04)

        val largeTabletHighDpi = SparklineBitmapRenderer.computeRenderGeometry(
            widthDp = 480,
            heightDp = 220,
            density = 3.0f,
        )
        assertNotNull(largeTabletHighDpi)
        assertTrue(largeTabletHighDpi!!.estimatedBytes <= SparklineBitmapRenderer.MAX_BITMAP_BYTES)
        assertTrue(largeTabletHighDpi.widthPx <= SparklineBitmapRenderer.MAX_WIDTH_PX)
        assertTrue(largeTabletHighDpi.heightPx <= SparklineBitmapRenderer.MAX_HEIGHT_PX)
        val tabletExpectedAspect = 480.0 / 220.0
        val tabletActualAspect = largeTabletHighDpi.widthPx.toDouble() / largeTabletHighDpi.heightPx.toDouble()
        assertTrue(abs(tabletActualAspect - tabletExpectedAspect) / tabletExpectedAspect < 0.04)

        val nanDensity = SparklineBitmapRenderer.computeRenderGeometry(widthDp = 260, heightDp = 80, density = Float.NaN)
        assertNotNull(nanDensity)
        assertTrue(nanDensity!!.scale.isFinite() && nanDensity.scale > 0f)
    }

    @Test
    fun `widget palettes pass WCAG contrast ratios in light and dark modes`() {
        for (palette in listOf(WidgetThemePalettes.LIGHT, WidgetThemePalettes.DARK)) {
            assertTrue(WidgetThemePalettes.contrastRatio(palette.ink, palette.paper) >= 7.0)
            assertTrue(WidgetThemePalettes.contrastRatio(palette.softInk, palette.paper) >= 4.5)
            assertTrue(WidgetThemePalettes.contrastRatio(palette.rain, palette.paper) >= 4.5)
            for (tone in WidgetAgreementTone.entries) {
                assertTrue(
                    WidgetThemePalettes.contrastRatio(palette.dotColor(tone), palette.paper) >= 3.0,
                    "Expected >= 3.0:1 contrast for $tone",
                )
            }
        }
    }

    @Test
    fun `widget deep-link request codes URIs and orientation size resolver are collision-free`() {
        val c1 = WidgetDeepLink.consensusLaunchRequestCode(1)
        val c2 = WidgetDeepLink.consensusLaunchRequestCode(2)
        val s1 = WidgetDeepLink.sparklineLaunchRequestCode(1)
        val t1 = WidgetDeepLink.sparklineToggleRequestCode(1)
        assertNotEquals(c1, c2)
        assertNotEquals(c1, s1)
        assertNotEquals(s1, t1)
        assertNotEquals(c1, t1)

        assertNotEquals(
            WidgetDeepLink.launchUri(WidgetDeepLink.SOURCE_WIDGET_CONSENSUS, 1),
            WidgetDeepLink.launchUri(WidgetDeepLink.SOURCE_WIDGET_CONSENSUS, 2),
        )
        assertNotEquals(
            WidgetDeepLink.launchUri(WidgetDeepLink.SOURCE_WIDGET_SPARKLINE, 1),
            WidgetDeepLink.toggleUri(1),
        )

        val portrait = WidgetDeepLink.resolveWidgetSizeDp(
            minWidthDp = 200,
            maxWidthDp = 320,
            minHeightDp = 90,
            maxHeightDp = 150,
            isLandscape = false,
            defaultWidthDp = 250,
            defaultHeightDp = 110,
        )
        assertEquals(200 to 150, portrait)

        val landscape = WidgetDeepLink.resolveWidgetSizeDp(
            minWidthDp = 200,
            maxWidthDp = 320,
            minHeightDp = 90,
            maxHeightDp = 150,
            isLandscape = true,
            defaultWidthDp = 250,
            defaultHeightDp = 110,
        )
        assertEquals(320 to 90, landscape)

        val fallback = WidgetDeepLink.resolveWidgetSizeDp(
            minWidthDp = 0,
            maxWidthDp = 0,
            minHeightDp = 0,
            maxHeightDp = 0,
            isLandscape = false,
            defaultWidthDp = 276,
            defaultHeightDp = 140,
        )
        assertEquals(276 to 140, fallback)
    }

    @Test
    fun `system refresh broadcast filter handles timezone clock locale and package replace actions`() {
        assertTrue(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_TIMEZONE_CHANGED))
        assertTrue(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_TIME_CHANGED))
        assertTrue(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_LOCALE_CHANGED))
        assertTrue(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(ConsensusWidgetProvider.isSystemRefreshAction(null))
        assertFalse(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_VIEW))
        assertFalse(ConsensusWidgetProvider.isSystemRefreshAction(android.content.Intent.ACTION_BATTERY_LOW))
    }

    @Test
    fun `clock rollback future timestamps and zero lastUpdated flag stale without negative age`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, fetchedAtMillis = dayStartUtc, tempAt = { 18.0 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, fetchedAtMillis = dayStartUtc, tempAt = { 19.0 }),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )

        // Minor 2-minute NTP backward drift stays fresh ("Just now")
        val minorDrift = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc - 2L * 60_000L,
            locale = Locale.US,
        )
        assertFalse(minorDrift.isStale)
        assertEquals("Just now", minorDrift.updatedText)

        // Major 2-hour clock rollback marks cached/stale rather than fabricating "Just now" or negative age
        val rolledBack = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc - 2L * 3_600_000L,
            locale = Locale.US,
        )
        assertTrue(rolledBack.isStale)
        assertEquals("", rolledBack.updatedText)
        assertEquals("Cached", rolledBack.headerUpdatedText(compact = false))
        assertEquals("Cached", rolledBack.headerUpdatedText(compact = true))
        assertTrue(rolledBack.contentDescription.contains("Cached forecast"))

        // Missing/zero lastUpdatedMillis also marks stale safely
        val zeroUpdated = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison.copy(lastUpdatedMillis = 0L),
            settings = AppSettings(),
            nowMillis = dayStartUtc,
            locale = Locale.US,
        )
        assertTrue(zeroUpdated.isStale)
        assertEquals("Cached", zeroUpdated.headerUpdatedText(compact = false))
    }

    @Test
    fun `sparkline axis ticks track DST spring-forward fall-back and non-US locale formatting`() {
        val nyCity = lisbon.copy(id = "us:nyc", name = "New York", timeZoneId = "America/New_York")
        val utc = TimeZone.getTimeZone("UTC")
        // Spring forward: 2026-03-08 05:00 UTC == 00:00 EST; +6h == 11:00 UTC == 07:00 EDT (02:00 skipped)
        val springStartUtc = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.MARCH, 8, 5, 0, 0)
        }.timeInMillis
        val springForecast = mapOf(
            WeatherModel.ECMWF to ModelForecast(
                model = WeatherModel.ECMWF,
                fetchedAtMillis = springStartUtc,
                points = (0 until 12).map { h ->
                    ForecastPoint(epochMillis = springStartUtc + h * hourMs, temperatureC = 5.0 + h * 0.5)
                },
            ),
            WeatherModel.GFS to ModelForecast(
                model = WeatherModel.GFS,
                fetchedAtMillis = springStartUtc,
                points = (0 until 12).map { h ->
                    ForecastPoint(epochMillis = springStartUtc + h * hourMs, temperatureC = 6.0 + h * 0.5)
                },
            ),
        )
        val springComparison = ConsensusEngine.compute(
            city = nyCity,
            modelForecasts = springForecast,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = springStartUtc,
        )
        val spring24 = SparklineWidgetFormatter.format(
            city = nyCity,
            comparison = springComparison,
            settings = AppSettings(clockFormat = ClockFormat.H24),
            horizon = WidgetHorizon.H12,
            nowMillis = springStartUtc,
            locale = Locale.US,
        )
        // Indices are 0, 5, 11 -> 00:00 EST (Now), +5h = 10:00 UTC = 06:00 EDT, +11h = 16:00 UTC = 12:00 EDT
        assertEquals("Now", spring24.axisTicks[0].label)
        assertEquals("06", spring24.axisTicks[1].label)
        assertEquals("12", spring24.axisTicks[2].label)

        // Fall back: 2026-11-01 04:00 UTC == 00:00 EDT; +5h = 09:00 UTC = 04:00 EST (01:00 repeated)
        val fallStartUtc = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.NOVEMBER, 1, 4, 0, 0)
        }.timeInMillis
        val fallForecast = mapOf(
            WeatherModel.ECMWF to ModelForecast(
                model = WeatherModel.ECMWF,
                fetchedAtMillis = fallStartUtc,
                points = (0 until 12).map { h ->
                    ForecastPoint(epochMillis = fallStartUtc + h * hourMs, temperatureC = 10.0 + h * 0.3)
                },
            ),
            WeatherModel.GFS to ModelForecast(
                model = WeatherModel.GFS,
                fetchedAtMillis = fallStartUtc,
                points = (0 until 12).map { h ->
                    ForecastPoint(epochMillis = fallStartUtc + h * hourMs, temperatureC = 11.6 + h * 0.3)
                },
            ),
        )
        val fallComparison = ConsensusEngine.compute(
            city = nyCity,
            modelForecasts = fallForecast,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = fallStartUtc,
        )
        val fall12 = SparklineWidgetFormatter.format(
            city = nyCity,
            comparison = fallComparison,
            settings = AppSettings(clockFormat = ClockFormat.H12),
            horizon = WidgetHorizon.H12,
            nowMillis = fallStartUtc,
            locale = Locale.GERMANY,
        )
        assertEquals("Now", fall12.axisTicks[0].label)
        assertEquals("4a", fall12.axisTicks[1].label)
        assertEquals("10a", fall12.axisTicks[2].label)
        // German locale formats spread with decimal comma
        assertEquals("±0,8°", fall12.base.spreadText)
    }

    @Test
    fun `sparkline renderer keeps finite sample indices aligned and bounds dual light-dark bitmap budget`() {
        val samples = listOf(
            SparklineSample(dayStartUtc, 10.0, 11.0, 12.0, 0.0),
            SparklineSample(dayStartUtc + hourMs, Double.NaN, 12.0, 13.0, 0.0),
            SparklineSample(dayStartUtc + 2 * hourMs, 12.0, 13.0, 14.0, 0.0),
            SparklineSample(dayStartUtc + 3 * hourMs, 13.0, Double.POSITIVE_INFINITY, 15.0, 0.0),
            SparklineSample(dayStartUtc + 4 * hourMs, 14.0, 15.0, 16.0, 0.0),
        )
        val alignedIndices = SparklineBitmapRenderer.alignFiniteSampleIndices(samples)
        assertEquals(listOf(0, 2, 4), alignedIndices)

        val dualGeom = SparklineBitmapRenderer.computeRenderGeometry(
            widthDp = 480,
            heightDp = 220,
            density = 3.0f,
            maxBitmapBytes = SparklineBitmapRenderer.MAX_DUAL_BITMAP_BYTES,
        )
        assertNotNull(dualGeom)
        assertTrue(dualGeom!!.estimatedBytes <= SparklineBitmapRenderer.MAX_DUAL_BITMAP_BYTES)
        assertTrue(dualGeom.estimatedBytes * 2L <= 400_000L)
        val expectedAspect = 480.0 / 220.0
        val actualAspect = dualGeom.widthPx.toDouble() / dualGeom.heightPx.toDouble()
        assertTrue(abs(actualAspect - expectedAspect) / expectedAspect < 0.04)
    }

    @Test
    fun `sparkline orphan preference key detector flags deleted and malformed widget ids only`() {
        val stored = setOf("horizon_10", "horizon_11", "horizon_bad", "horizon_", "other_pref")
        val orphans = SparklineWidgetProvider.findOrphanHorizonKeys(stored, activeWidgetIds = setOf(10, 42))
        assertEquals(setOf("horizon_11", "horizon_bad", "horizon_"), orphans)
    }

    @Test
    fun `widget shows the starter city of the time zone until one is chosen`(@TempDir tempDir: File) = runTest {
        val store = AppStore(File(tempDir, "starter_store"))
        val starter = io.github.brunoalumn.skysplit.data.location.LocationProvider.defaultCityForTimeZone()
        store.writeForecastCache(
            cityId = starter.id,
            forecasts = listOf(buildForecast(WeatherModel.GFS, fetchedAtMillis = dayStartUtc, tempAt = { 22.0 })),
            fetchedAtMillis = dayStartUtc,
        )
        val data = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = dayStartUtc + 60_000L)
        assertEquals(starter, data.city)
        assertNotNull(data.comparison)
        // A guess is not a choice: it isn't saved, or synced to other devices.
        assertTrue(store.readSettings().savedCities.isEmpty())
    }

    @Test
    fun `loadCachedWidgetData recovers from deleted city corrupt cache all-errored models zero fetchedAt and stale 24h snapshots`(
        @TempDir tempDir: File,
    ) = runTest {
        val store = AppStore(File(tempDir, "widget_store"))
        val madrid = lisbon.copy(id = "es:madrid", name = "Madrid", timeZoneId = "Europe/Madrid")
        store.writeSettings(
            PersistedAppState(
                savedCities = listOf(madrid),
                activeCityId = "deleted_city_id",
                isUsingCurrentLocation = false,
            ),
        )

        // 1. Corrupt forecast JSON self-heals to graceful placeholder without crashing
        val madridCacheFile = store.forecastCacheFile(madrid.id)
        madridCacheFile.parentFile?.mkdirs()
        madridCacheFile.writeText("{corrupt", Charsets.UTF_8)
        val fromCorrupt = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = dayStartUtc)
        assertEquals(madrid, fromCorrupt.city)
        assertNull(fromCorrupt.comparison)
        assertFalse(madridCacheFile.exists())

        // 2. All-errored / empty-point cached models skip consensus compute and return null comparison
        store.writeForecastCache(
            cityId = madrid.id,
            forecasts = listOf(
                ModelForecast(WeatherModel.ECMWF, fetchedAtMillis = dayStartUtc, points = emptyList(), error = "Offline"),
                ModelForecast(WeatherModel.GFS, fetchedAtMillis = dayStartUtc, points = emptyList(), error = null),
            ),
            fetchedAtMillis = dayStartUtc,
        )
        val fromErrored = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = dayStartUtc + 60_000L)
        assertNull(fromErrored.comparison)

        // 3. Cached ModelForecast with fetchedAtMillis=0L inherits envelope timestamp so staleness stays accurate
        val threeHoursAgo = dayStartUtc
        val nowThreeHoursLater = dayStartUtc + 3L * 3_600_000L
        store.writeForecastCache(
            cityId = madrid.id,
            forecasts = listOf(
                buildForecast(WeatherModel.ECMWF, fetchedAtMillis = 0L, tempAt = { 21.0 }),
                buildForecast(WeatherModel.GFS, fetchedAtMillis = 0L, tempAt = { 22.0 }),
            ),
            fetchedAtMillis = threeHoursAgo,
        )
        val inherited = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = nowThreeHoursLater)
        assertNotNull(inherited.comparison)
        assertEquals(threeHoursAgo, inherited.comparison!!.lastUpdatedMillis)
        val formatted = ConsensusWidgetFormatter.format(
            city = inherited.city,
            comparison = inherited.comparison,
            settings = inherited.settings,
            nowMillis = nowThreeHoursLater,
            locale = Locale.US,
        )
        assertTrue(formatted.isStale)
        assertEquals("Cached · 3 h ago", formatted.headerUpdatedText(compact = false))

        // 4. >24h stale snapshot after Doze returns placeholder and self-prunes dead snapshot file
        val afterDoze = dayStartUtc + ConsensusWidgetProvider.WIDGET_MAX_CACHE_AGE_MILLIS + 60_000L
        val staleAfterDoze = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = afterDoze)
        assertNull(staleAfterDoze.comparison)
        assertFalse(store.forecastCacheFile(madrid.id).exists())
    }

    @Test
    fun `expired all-past hourly comparison is marked stale even when lastUpdatedMillis looks recent`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(WeatherModel.ECMWF, hours = 3, fetchedAtMillis = dayStartUtc, tempAt = { 18.0 }),
            WeatherModel.GFS to buildForecast(WeatherModel.GFS, hours = 3, fetchedAtMillis = dayStartUtc, tempAt = { 19.0 }),
        )
        // Forecast covers hours 0, 1, 2 (ends at dayStartUtc + 3h), but metadata was stamped at dayStartUtc + 4h
        val nowAfterExpiry = dayStartUtc + 4L * hourMs
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        ).copy(lastUpdatedMillis = nowAfterExpiry - 10L * 60_000L)

        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = nowAfterExpiry,
            locale = Locale.US,
        )
        assertTrue(display.isStale, "Comparison whose forecast hours have all ended must be flagged stale")
    }

    @Test
    fun `WidgetRefreshCoordinator prevents stale out-of-order overwrites, serializes concurrent horizon toggles, and cancels deleted widgets`() = runTest {
        val coordinator = WidgetRefreshCoordinator()
        val pushed = java.util.concurrent.CopyOnWriteArrayList<String>()

        // 1. Overlapping onUpdate (gen1, slow) vs toggleHorizon/onAppWidgetOptionsChanged (gen2, fast)
        val gen1 = coordinator.beginBatch(intArrayOf(7)).getValue(7)
        val gen2 = coordinator.beginBatch(intArrayOf(7)).getValue(7)
        assertFalse(coordinator.isLatest(7, gen1))
        assertTrue(coordinator.isLatest(7, gen2))

        // Newer gen2 commits cleanly
        assertTrue(coordinator.commitIfLatest(7, gen2) { pushed.add("gen2_H48") })
        // Slower older gen1 arrives later and MUST be dropped rather than reverting UI to H12!
        assertFalse(coordinator.commitIfLatest(7, gen1) { pushed.add("gen1_stale_H12") })
        assertEquals(listOf("gen2_H48"), pushed)

        // 2. Widget deletion invalidates any in-flight refresh
        val gen3 = coordinator.beginBatch(intArrayOf(7)).getValue(7)
        coordinator.invalidate(intArrayOf(7))
        assertFalse(coordinator.commitIfLatest(7, gen3) { pushed.add("gen3_after_delete") })
        assertEquals(listOf("gen2_H48"), pushed)

        // 3. Concurrent state-locked horizon toggles never lose a tap (21 rapid toggles -> H48)
        var horizon = WidgetHorizon.H12
        coroutineScope {
            val taps = (0 until 21).map {
                async(Dispatchers.Default) {
                    coordinator.withStateLock {
                        val current = horizon
                        yield()
                        horizon = current.toggled()
                    }
                }
            }
            taps.forEach { it.await() }
        }
        assertEquals(WidgetHorizon.H48, horizon)
    }

    @Test
    fun `loadCachedWidgetData ignores accuracy buckets older than 30 days when weighting consensus`(
        @TempDir tempDir: File,
    ) = runTest {
        val store = AppStore(File(tempDir, "widget_stale_accuracy"))
        store.writeSettings(
            PersistedAppState(
                settings = AppSettings(
                    enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
                    weightConsensusByAccuracy = true,
                ),
                savedCities = listOf(lisbon),
                activeCityId = lisbon.id,
                isUsingCurrentLocation = false,
            ),
        )
        store.writeForecastCache(
            cityId = lisbon.id,
            forecasts = listOf(
                buildForecast(WeatherModel.ECMWF, fetchedAtMillis = dayStartUtc, tempAt = { 20.0 }),
                buildForecast(WeatherModel.GFS, fetchedAtMillis = dayStartUtc, tempAt = { 10.0 }),
            ),
            fetchedAtMillis = dayStartUtc,
        )
        // Write 45-day-old accuracy buckets heavily favoring ECMWF; must be excluded from 30-day rolling window!
        val staleDay = io.github.brunoalumn.skysplit.core.engine.AccuracyEngine.utcDay(dayStartUtc) - 45
        store.writeAccuracyHistory(
            io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile(
                cityId = lisbon.id,
                buckets = listOf(
                    io.github.brunoalumn.skysplit.core.engine.AccuracyBucket(
                        modelWireId = WeatherModel.ECMWF.wireId,
                        utcDay = staleDay,
                        leadHours = 6,
                        sampleCount = 20,
                        temperatureCount = 20,
                        temperatureErrorSum = 0.0,
                    ),
                    io.github.brunoalumn.skysplit.core.engine.AccuracyBucket(
                        modelWireId = WeatherModel.GFS.wireId,
                        utcDay = staleDay,
                        leadHours = 6,
                        sampleCount = 20,
                        temperatureCount = 20,
                        temperatureErrorSum = 80.0,
                    ),
                ),
            ),
        )
        val loaded = ConsensusWidgetProvider.loadCachedWidgetData(store, nowMillis = dayStartUtc)
        val comparison = loaded.comparison
        assertNotNull(comparison)
        assertFalse(comparison!!.isAccuracyWeighted, "Stale >30d accuracy buckets must not weight widget consensus")
        assertEquals(15.0, comparison.current?.temperatureC?.median!!, 1e-6)
    }

    @Test
    fun `widget palettes enforce exact canonical Confidence colors and SparklineBitmapRenderer uses monotone splines`() {
        // Canonical Confidence tokens in Light & Dark
        assertEquals(0xFF0B7A34.toInt(), WidgetThemePalettes.LIGHT.agreementHigh)
        assertEquals(0xFF9A6200.toInt(), WidgetThemePalettes.LIGHT.agreementMedium)
        assertEquals(0xFFC62828.toInt(), WidgetThemePalettes.LIGHT.agreementLow)
        assertEquals(0xFF3DBE6C.toInt(), WidgetThemePalettes.DARK.agreementHigh)
        assertEquals(0xFFF2B33D.toInt(), WidgetThemePalettes.DARK.agreementMedium)
        assertEquals(0xFFFF7B72.toInt(), WidgetThemePalettes.DARK.agreementLow)
        assertEquals(0xFF000000.toInt(), WidgetThemePalettes.DARK.paper)
        assertEquals(0xFFFFFFFF.toInt(), WidgetThemePalettes.LIGHT.paper)

        // Monotone Hermite spline segments stay strictly bounded inside plot range
        val xs = floatArrayOf(10f, 50f, 90f, 130f, 170f)
        val ys = floatArrayOf(80f, 75f, 20f, 20f, 65f)
        val segs = SparklineBitmapRenderer.computeSplineSegments(xs, ys, minY = 10f, maxY = 90f)
        assertEquals(4, segs.size)
        for (seg in segs) {
            assertTrue(seg.c1y in 10f..90f && seg.c2y in 10f..90f)
            val lo = minOf(seg.startY, seg.endY)
            val hi = maxOf(seg.startY, seg.endY)
            assertTrue(seg.c1y in (lo - 1e-3f)..(hi + 1e-3f), "Overshoot in sparkline c1y: $seg")
            assertTrue(seg.c2y in (lo - 1e-3f)..(hi + 1e-3f), "Overshoot in sparkline c2y: $seg")
        }
    }

    @Test
    fun `tight 2x2 and 4x2 widget cells at 2x font scale select stacked compact hero and preserve sparkline chart`() {
        val forecasts = mapOf(
            WeatherModel.ECMWF to buildForecast(
                model = WeatherModel.ECMWF,
                hours = 24,
                tempAt = { h -> 8.0 + (h % 12) * 0.5 },
                rainAt = { 0.0 },
            ),
            WeatherModel.GFS to buildForecast(
                model = WeatherModel.GFS,
                hours = 24,
                tempAt = { h -> 11.4 + (h % 12) * 0.5 },
                rainAt = { 0.0 },
            ),
        )
        val comparison = ConsensusEngine.compute(
            city = lisbon,
            modelForecasts = forecasts,
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            nowMillis = dayStartUtc,
        )
        val display = ConsensusWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            nowMillis = dayStartUtc + 5L * 60_000L,
            locale = Locale.US,
        )
        val sparkline = SparklineWidgetFormatter.format(
            city = lisbon,
            comparison = comparison,
            settings = AppSettings(),
            horizon = WidgetHorizon.H12,
            nowMillis = dayStartUtc + 5L * 60_000L,
            locale = Locale.US,
            systemIs24Hour = true,
        )

        // 1. Tight 2x2 (140x120dp) Consensus at 2.0x font uses stacked compact hero + compact padding
        val consensus2x2 = ConsensusWidgetFormatter.computeLayoutSpec(
            minWidthDp = 140,
            minHeightDp = 120,
            fontScale = 2.0f,
            model = display,
        )
        assertTrue(consensus2x2.useStackedCompactHero)
        assertEquals(12, consensus2x2.paddingHorizontalDp)
        assertEquals(10, consensus2x2.paddingVerticalDp)
        assertTrue(consensus2x2.showFooter)
        assertFalse(consensus2x2.showModelCount)
        // Dampened effective sizes keep 140x120dp unclipped at 2x font
        assertTrue(consensus2x2.headerTextSizeSp * 2.0f <= 13f)
        assertTrue(consensus2x2.tempTextSizeSp * 2.0f <= 27f)
        assertTrue(consensus2x2.badgeTextSizeSp * 2.0f <= 12f)

        // 2. Tight 4x2 (280x120dp) Consensus at 2.0x font keeps wide hero, high/low & model count
        val consensus4x2 = ConsensusWidgetFormatter.computeLayoutSpec(
            minWidthDp = 280,
            minHeightDp = 120,
            fontScale = 2.0f,
            model = display,
        )
        assertFalse(consensus4x2.useStackedCompactHero)
        assertTrue(consensus4x2.showUpdatedInHeader)
        assertTrue(consensus4x2.showFooter)
        assertTrue(consensus4x2.showModelCount)
        assertTrue(consensus4x2.tempTextSizeSp * 2.0f <= 36f)

        // 3. Tight 4x2 (280x120dp) Sparkline at 2.0x font preserves visible chart (>= 40dp) & rain outlook
        val sparkline4x2 = ConsensusWidgetFormatter.computeSparklineLayoutSpec(
            widthDp = 280,
            heightDp = 120,
            fontScale = 2.0f,
            model = sparkline,
        )
        assertFalse(sparkline4x2.useStackedCompactHero)
        assertTrue(sparkline4x2.showChart, "4x2 (280x120dp) sparkline must remain visible at 2x font")
        assertTrue(sparkline4x2.showRainLine)
        assertTrue(sparkline4x2.chartHeightDp >= ConsensusWidgetFormatter.MIN_SPARKLINE_CHART_HEIGHT_DP)
        assertEquals(256, sparkline4x2.chartWidthDp)

        // 4. Tight 2x2 (140x120dp) Sparkline at 2.0x font uses stacked compact hero & renders crisp mini sparkline
        val sparkline2x2 = ConsensusWidgetFormatter.computeSparklineLayoutSpec(
            widthDp = 140,
            heightDp = 120,
            fontScale = 2.0f,
            model = sparkline,
        )
        assertTrue(sparkline2x2.useStackedCompactHero)
        assertTrue(sparkline2x2.showChart, "2x2 (140x120dp) sparkline should render with compact stacked hero")
        assertEquals(118, sparkline2x2.chartWidthDp)
        assertNotNull(
            SparklineBitmapRenderer.computeRenderGeometry(
                widthDp = sparkline2x2.chartWidthDp,
                heightDp = sparkline2x2.chartHeightDp,
                density = 2.625f,
            ),
        )
    }

    @Test
    fun `SkysplitSettingsPolicy widget refresh covers all 6 widget-visible settings and the sparkline header fits its height budget`() {
        val base = AppSettings()
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(tempUnit = TempUnit.FAHRENHEIT)))
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(themeMode = io.github.brunoalumn.skysplit.core.model.ThemeMode.DARK)))
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(enabledModels = setOf(WeatherModel.ECMWF))))
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(clockFormat = ClockFormat.H12)))
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(precipUnit = io.github.brunoalumn.skysplit.core.model.PrecipUnit.INCHES)))
        assertTrue(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(weightConsensusByAccuracy = !base.weightConsensusByAccuracy)))
        assertFalse(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(windUnit = io.github.brunoalumn.skysplit.core.model.WindUnit.MPH)))
        assertFalse(io.github.brunoalumn.skysplit.data.SkysplitSettingsPolicy.shouldRefreshWidgets(base, base.copy(pressureUnit = io.github.brunoalumn.skysplit.core.model.PressureUnit.INHG)))

        // The layout spec counts 18dp for the header row. A taller switch would take that from the chart.
        val xmlFile = java.io.File("src/main/res/layout/widget_sparkline.xml").takeIf { it.exists() }
            ?: java.io.File("app/src/main/res/layout/widget_sparkline.xml")
        assertTrue(xmlFile.exists(), "widget_sparkline.xml must exist")
        val horizonBlock = xmlFile.readText().substringAfter("widget_sparkline_horizon").substringBefore("/>")
        val minH = Regex("""android:minHeight="(\d+)dp"""").find(horizonBlock)!!.groupValues[1].toInt()
        assertTrue(minH <= 18, "The 12 h / 48 h switch is ${minH}dp high, but the chart leaves it 18dp")
    }
}
