package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.CityGlance
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel

/**
 * Pure, cache-only multi-city glance summary and quick-switch ordering logic.
 * Computes current consensus temperature, agreement, weather glyph code, and 12-hour rain outlook
 * strictly from already-cached forecasts (zero extra network requests).
 */
object CityGlanceEngine {
    /** Glances older than 90 minutes are subtly marked stale while remaining useful offline. */
    const val STALE_GLANCE_MILLIS: Long = 90L * 60_000L

    /**
     * Computes a compact [CityGlance] for [city] aligned to the current hour at [nowMillis].
     * Returns null when no enabled model has usable forecast data covering the current hour.
     */
    fun computeGlance(
        city: City,
        forecasts: Collection<ModelForecast>,
        enabledModels: Set<WeatherModel> = WeatherModel.defaultEnabled,
        fetchedAtMillis: Long = 0L,
        nowMillis: Long = System.currentTimeMillis(),
    ): CityGlance? {
        if (forecasts.isEmpty()) return null
        val byModel = forecasts.associateBy { it.model }
        val activeModels = WeatherModel.entries.filter { model ->
            model in enabledModels && byModel[model]?.let { it.error == null && it.points.isNotEmpty() } == true
        }
        if (activeModels.isEmpty()) return null

        val lookaheadHours = ConsensusEngine.SUMMARY_RAIN_OUTLOOK_HOURS
        val grid = ForecastAligner.buildHourlyGrid(nowMillis, lookaheadHours)
        if (grid.isEmpty()) return null

        val aligned = HashMap<WeatherModel, Array<ForecastPoint?>>(activeModels.size)
        for (model in activeModels) {
            aligned[model] = ForecastAligner.align(byModel.getValue(model), grid)
        }

        // Current hour (index 0) consensus temperature, agreement, and dominant weather code
        val tempsNow = ArrayList<Double>(activeModels.size)
        val weatherCodes = ArrayList<Int>(activeModels.size)
        var currentRainy = 0
        var currentRainReporting = 0
        var newestForecast = 0L

        for (model in activeModels) {
            val mf = byModel.getValue(model)
            if (mf.fetchedAtMillis > newestForecast) newestForecast = mf.fetchedAtMillis

            val pt = aligned.getValue(model)[0] ?: continue
            pt.temperatureC?.takeIf { it.isFinite() }?.let { tempsNow.add(it) }
            pt.weatherCode?.let { weatherCodes.add(it) }
            val rainNow = pt.effectiveRainMm?.takeIf { it.isFinite() }
            if (rainNow != null) {
                currentRainReporting++
                if (ConsensusEngine.isRain(rainNow)) currentRainy++
            }
        }

        val tempEnvelope = ConsensusEngine.envelope(tempsNow)
        if (tempEnvelope == null && currentRainReporting == 0) return null

        val agreement = if ((tempEnvelope?.count ?: 0) >= 2 || currentRainReporting >= 2) {
            ConsensusEngine.agreementLevel(
                temperature = tempEnvelope,
                rainyModels = currentRainy,
                rainTotalModels = currentRainReporting,
            )
        } else {
            null
        }

        // 12-hour rain outlook (matches ConsensusHero and ConsensusWidgetFormatter)
        var outlookRainReporting = 0
        var outlookRainy = 0
        for (model in activeModels) {
            val series = aligned.getValue(model)
            var hasData = false
            var seesRain = false
            for (h in 0 until lookaheadHours) {
                val amount = series[h]?.effectiveRainMm?.takeIf { it.isFinite() } ?: continue
                hasData = true
                if (ConsensusEngine.isRain(amount)) {
                    seesRain = true
                    break
                }
            }
            if (hasData) {
                outlookRainReporting++
                if (seesRain) outlookRainy++
            }
        }

        val isRainExpected = outlookRainReporting > 0 && outlookRainy > 0 && outlookRainy * 2 >= outlookRainReporting

        var firstMajorityWetHour: Long? = null
        var firstAnyWetHour: Long? = null
        if (isRainExpected) {
            for (h in 0 until lookaheadHours) {
                var hReporting = 0
                var hRainy = 0
                for (model in activeModels) {
                    val amount = aligned.getValue(model)[h]?.effectiveRainMm?.takeIf { it.isFinite() } ?: continue
                    hReporting++
                    if (ConsensusEngine.isRain(amount)) hRainy++
                }
                if (hReporting > 0 && hRainy > 0) {
                    if (firstAnyWetHour == null) firstAnyWetHour = grid[h]
                    if (hRainy * 2 >= hReporting) {
                        firstMajorityWetHour = grid[h]
                        break
                    }
                }
            }
        }

        val rainStartMillis = firstMajorityWetHour ?: firstAnyWetHour
        val isRainNow = isRainExpected && rainStartMillis != null && rainStartMillis == grid[0]
        val isDaylight = SolarCalculator.isDaylight(nowMillis, city.latitude, city.longitude)
        val dominantCode = pickDominantWeatherCode(
            codes = weatherCodes,
            isRainNow = currentRainReporting > 0 && currentRainy * 2 >= currentRainReporting && currentRainy > 0,
            tempC = tempEnvelope?.median,
        )
        val isStale = (ConsensusEngine.updatedAt(fetchedAtMillis, newestForecast) ?: 0L) > 0L && (nowMillis - (ConsensusEngine.updatedAt(fetchedAtMillis, newestForecast) ?: 0L)) > STALE_GLANCE_MILLIS

        return CityGlance(
            cityId = city.id,
            temperatureC = tempEnvelope?.median,
            spreadC = tempEnvelope?.takeIf { it.count >= 2 }?.spread,
            agreement = agreement,
            rainyModelCount = outlookRainy,
            rainReportingModelCount = outlookRainReporting,
            isRainExpected = isRainExpected,
            rainStartMillis = rainStartMillis,
            isRainNow = isRainNow,
            weatherCode = dominantCode,
            isDaylight = isDaylight,
            fetchedAtMillis = (ConsensusEngine.updatedAt(fetchedAtMillis, newestForecast) ?: 0L),
            isStale = isStale,
        )
    }

    /**
     * Builds the deterministic quick-switch city order shown in the Android header dot indicator:
     * `[currentLocationCity (when known), ...savedCities]`, deduplicated by ID.
     * If [activeCity] is not yet in either list (e.g., initial timezone fallback), it is prepended.
     */
    fun switchableCities(
        currentLocationCity: City?,
        savedCities: List<City>,
        activeCity: City?,
    ): List<City> {
        val result = ArrayList<City>(savedCities.size + 2)
        val seenIds = HashSet<String>(savedCities.size + 2)

        fun addUnique(city: City?) {
            if (city != null && seenIds.add(city.id)) {
                result.add(city)
            }
        }

        addUnique(currentLocationCity)
        if (activeCity?.isCurrentLocation == true) {
            addUnique(activeCity)
        }
        for (saved in savedCities) {
            addUnique(saved)
        }
        if (activeCity != null && activeCity.id !in seenIds) {
            result.add(0, activeCity)
        }
        return result
    }

    /**
     * Returns the index of [activeCity] in [cities], or `-1` when not found.
     */
    fun activeCityIndex(cities: List<City>, activeCity: City?): Int {
        if (activeCity == null || cities.isEmpty()) return -1
        return cities.indexOfFirst { it.id == activeCity.id }
    }

    /**
     * Steps to the adjacent city by [delta] (`-1` previous, `+1` next), clamped to valid bounds.
     * Returns null when there are fewer than 2 cities or stepping past the ends.
     */
    fun stepCity(cities: List<City>, activeCity: City?, delta: Int): City? {
        if (cities.size < 2 || delta == 0) return null
        val currentIdx = activeCityIndex(cities, activeCity)
        if (currentIdx < 0) {
            return if (delta > 0) cities.first() else cities.last()
        }
        val targetIdx = currentIdx + delta
        return cities.getOrNull(targetIdx)
    }

    private fun pickDominantWeatherCode(
        codes: List<Int>,
        isRainNow: Boolean,
        tempC: Double?,
    ): Int? {
        if (codes.isNotEmpty()) {
            return codes.groupingBy { it }
                .eachCount()
                .maxWithOrNull(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
                ?.key
        }
        return when {
            isRainNow && (tempC ?: 10.0) <= 0.5 -> 71
            isRainNow -> 61
            else -> null
        }
    }
}
