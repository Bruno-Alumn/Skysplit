package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CityGlanceEngineTest {

    private val lisbon = City(
        id = "2267057",
        name = "Lisbon",
        country = "Portugal",
        latitude = 38.72,
        longitude = -9.14,
        timeZoneId = "Europe/Lisbon",
    )

    private val london = City(
        id = "2643743",
        name = "London",
        country = "United Kingdom",
        latitude = 51.51,
        longitude = -0.13,
        timeZoneId = "Europe/London",
    )

    private val tokyo = City(
        id = "1850147",
        name = "Tokyo",
        country = "Japan",
        latitude = 35.69,
        longitude = 139.69,
        timeZoneId = "Asia/Tokyo",
    )

    private val currentLoc = City(
        id = "current_38.72_-9.14",
        name = "Lisbon",
        country = "Portugal",
        latitude = 38.72,
        longitude = -9.14,
        timeZoneId = "Europe/Lisbon",
        isCurrentLocation = true,
    )

    @Test
    fun computeGlanceAlignsToCurrentHourAndExtractsMedianTempAndSpread() {
        val baseHour = 1_760_000_000_000L.floorDiv(3_600_000L) * 3_600_000L
        val nowMillis = baseHour + 20 * 60_000L // 20 min past baseHour

        val ecmwf = buildForecast(WeatherModel.ECMWF, baseHour, tempC = 18.0, rainAtHour = null, fetchedAt = baseHour)
        val gfs = buildForecast(WeatherModel.GFS, baseHour, tempC = 20.0, rainAtHour = null, fetchedAt = baseHour)
        val icon = buildForecast(WeatherModel.ICON, baseHour, tempC = 19.0, rainAtHour = null, fetchedAt = baseHour)

        val glance = CityGlanceEngine.computeGlance(
            city = lisbon,
            forecasts = listOf(ecmwf, gfs, icon),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            fetchedAtMillis = baseHour,
            nowMillis = nowMillis,
        )

        assertNotNull(glance)
        assertEquals("2267057", glance!!.cityId)
        assertEquals(19.0, glance.temperatureC!!, 0.01)
        assertEquals(2.0, glance.spreadC!!, 0.01)
        assertEquals(AgreementLevel.HIGH, glance.agreement)
        assertFalse(glance.isRainExpected)
        assertEquals(0, glance.rainyModelCount)
        assertEquals(3, glance.rainReportingModelCount)
        assertFalse(glance.isStale)
    }

    @Test
    fun computeGlanceDetectsMajorityRainWithin12HoursAndStartTime() {
        val baseHour = 1_760_000_000_000L.floorDiv(3_600_000L) * 3_600_000L

        val ecmwf = buildForecast(WeatherModel.ECMWF, baseHour, tempC = 14.0, rainAtHour = 3, fetchedAt = baseHour)
        val gfs = buildForecast(WeatherModel.GFS, baseHour, tempC = 15.0, rainAtHour = 3, fetchedAt = baseHour)
        val icon = buildForecast(WeatherModel.ICON, baseHour, tempC = 14.5, rainAtHour = null, fetchedAt = baseHour)

        val glance = CityGlanceEngine.computeGlance(
            city = london,
            forecasts = listOf(ecmwf, gfs, icon),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON),
            fetchedAtMillis = baseHour,
            nowMillis = baseHour,
        )

        assertNotNull(glance)
        assertTrue(glance!!.isRainExpected)
        assertEquals(2, glance.rainyModelCount)
        assertEquals(3, glance.rainReportingModelCount)
        assertEquals(baseHour + 3 * 3_600_000L, glance.rainStartMillis)
        assertFalse(glance.isRainNow)
    }

    @Test
    fun computeGlanceFlagsStaleCachesBeyond90Minutes() {
        val baseHour = 1_760_000_000_000L.floorDiv(3_600_000L) * 3_600_000L
        val fetchedAt = baseHour - 2 * 3_600_000L // 2 hours old

        val ecmwf = buildForecast(WeatherModel.ECMWF, fetchedAt, tempC = 21.0, rainAtHour = null, fetchedAt = fetchedAt)
        val glance = CityGlanceEngine.computeGlance(
            city = lisbon,
            forecasts = listOf(ecmwf),
            enabledModels = setOf(WeatherModel.ECMWF),
            fetchedAtMillis = fetchedAt,
            nowMillis = baseHour,
        )

        assertNotNull(glance)
        assertTrue(glance!!.isStale)
        assertNull(glance.spreadC) // Single model has no spread
        assertNull(glance.agreement) // Single model has no multi-model agreement
    }

    @Test
    fun computeGlanceReturnsNullWhenNoEnabledModelsHavePoints() {
        val baseHour = 1_760_000_000_000L.floorDiv(3_600_000L) * 3_600_000L
        val failed = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = baseHour,
            points = emptyList(),
            error = "offline",
        )
        val glance = CityGlanceEngine.computeGlance(
            city = lisbon,
            forecasts = listOf(failed),
            enabledModels = setOf(WeatherModel.ECMWF),
            nowMillis = baseHour,
        )
        assertNull(glance)
    }

    @Test
    fun switchableCitiesOrdersCurrentLocationFirstThenSavedDeduplicated() {
        val list = CityGlanceEngine.switchableCities(
            currentLocationCity = currentLoc,
            savedCities = listOf(lisbon, london, lisbon),
            activeCity = london,
        )
        assertEquals(listOf(currentLoc, lisbon, london), list)
        assertEquals(2, CityGlanceEngine.activeCityIndex(list, london))
    }

    @Test
    fun stepCityClampsAtEdgesAndSwitchesCleanly() {
        val cities = listOf(lisbon, london, tokyo)

        assertNull(CityGlanceEngine.stepCity(cities, lisbon, -1))
        assertEquals(london, CityGlanceEngine.stepCity(cities, lisbon, +1))
        assertEquals(lisbon, CityGlanceEngine.stepCity(cities, london, -1))
        assertEquals(tokyo, CityGlanceEngine.stepCity(cities, london, +1))
        assertNull(CityGlanceEngine.stepCity(cities, tokyo, +1))
        assertNull(CityGlanceEngine.stepCity(listOf(lisbon), lisbon, +1))
    }

    @Test
    fun computeGlanceIgnoresNonFiniteTemperatureAndRainWithoutPoisoningConsensus() {
        val baseHour = 1_760_000_000_000L.floorDiv(3_600_000L) * 3_600_000L
        val healthy = buildForecast(WeatherModel.ECMWF, baseHour, tempC = 19.0, rainAtHour = null, fetchedAt = baseHour)
        val corrupt = ModelForecast(
            model = WeatherModel.GFS,
            fetchedAtMillis = baseHour,
            points = (0 until 12).map { h ->
                ForecastPoint(
                    epochMillis = baseHour + h * 3_600_000L,
                    temperatureC = Double.NaN,
                    precipitationMm = Double.POSITIVE_INFINITY,
                )
            },
        )
        val glance = CityGlanceEngine.computeGlance(
            city = lisbon,
            forecasts = listOf(healthy, corrupt),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            fetchedAtMillis = baseHour,
            nowMillis = baseHour,
        )
        assertNotNull(glance)
        assertEquals(19.0, glance!!.temperatureC!!, 1e-6)
        assertFalse(glance.isRainExpected)
        assertEquals(1, glance.rainReportingModelCount)
    }

    @Test
    fun computeGlancePreservesExactRainStartAndDaylightAcrossDstTransition() {
        // Europe/Madrid 2026-10-25 fall-back (02:00 CEST -> 02:00 CET): rain starts 3 UTC hours after 00:00 CEST (= 02:00 CET)
        val madridTz = java.util.TimeZone.getTimeZone("Europe/Madrid")
        val madrid = City(
            id = "madrid",
            name = "Madrid",
            country = "Spain",
            countryCode = "ES",
            latitude = 40.42,
            longitude = -3.70,
            timeZoneId = "Europe/Madrid",
        )
        val madridFallStart = java.util.Calendar.getInstance(madridTz).apply {
            clear()
            set(2026, 9, 25, 0, 0, 0)
        }.timeInMillis
        val ecmwf = buildForecast(WeatherModel.ECMWF, madridFallStart, tempC = 12.0, rainAtHour = 3, fetchedAt = madridFallStart)
        val gfs = buildForecast(WeatherModel.GFS, madridFallStart, tempC = 13.0, rainAtHour = 3, fetchedAt = madridFallStart)
        val glance = CityGlanceEngine.computeGlance(
            city = madrid,
            forecasts = listOf(ecmwf, gfs),
            enabledModels = setOf(WeatherModel.ECMWF, WeatherModel.GFS),
            fetchedAtMillis = madridFallStart,
            nowMillis = madridFallStart + 10 * 60_000L,
        )
        assertNotNull(glance)
        assertTrue(glance!!.isRainExpected)
        assertEquals(madridFallStart + 3 * ForecastAligner.HOUR_MILLIS, glance.rainStartMillis)
        assertFalse(glance.isDaylight)
        assertFalse(glance.isStale)
    }

    private fun buildForecast(
        model: WeatherModel,
        startHourMillis: Long,
        tempC: Double,
        rainAtHour: Int?,
        fetchedAt: Long,
    ): ModelForecast {
        val points = (0 until 24).map { h ->
            ForecastPoint(
                epochMillis = startHourMillis + h * 3_600_000L,
                temperatureC = tempC,
                precipitationMm = if (rainAtHour == h) 1.6 else 0.0,
                weatherCode = if (rainAtHour == h) 61 else 1,
            )
        }
        return ModelForecast(
            model = model,
            fetchedAtMillis = fetchedAt,
            points = points,
        )
    }
}
