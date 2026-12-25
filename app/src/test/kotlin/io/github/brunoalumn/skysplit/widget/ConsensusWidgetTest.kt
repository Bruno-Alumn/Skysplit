package io.github.brunoalumn.skysplit.widget

import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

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
    }
}
