package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.engine.AccuracyBucket
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class DebugDemoLaunchConfig(
    val seedAccuracy: Boolean = false,
    val accuracyScrubIndex: Int? = null,
    val scrubHourIndex: Int? = null,
    val stressHero: Boolean = false,
    val expandPressure: Boolean = false,
    val seedTailscale: Boolean = false,
    val targetTab: SkysplitTab? = null,
    val targetSheet: String? = null,
    val themeMode: ThemeMode? = null,
    val cityPreset: String? = null,
    val aemetInvalidKey: Boolean = false,
    val renderShareCards: Boolean = false,
    val renderWidgets: Boolean = false,
    val offlineError: Boolean = false,
    val offlineCached: Boolean = false,
    val emptyState: Boolean = false,
    val cityQuery: String? = null,
)

/**
 * Debug-only organic synoptic accuracy fixture builder used strictly behind `BuildConfig.DEBUG`
 * so populated multi-model Accuracy trends and scrubbed tooltip cards can be visually verified
 * without affecting release APKs.
 */
internal object DebugDemoSeeding {

    val MADRID: City = City(
        id = "es-madrid-demo",
        name = "Madrid",
        region = "Madrid",
        country = "Spain",
        countryCode = "ES",
        latitude = 40.4168,
        longitude = -3.7038,
        timeZoneId = "Europe/Madrid",
    )

    val LONDON: City = City(
        id = "gb-london-demo",
        name = "London",
        region = "England",
        country = "United Kingdom",
        countryCode = "GB",
        latitude = 51.5074,
        longitude = -0.1278,
        timeZoneId = "Europe/London",
    )

    val TOKYO: City = City(
        id = "jp-tokyo-demo",
        name = "Tokyo",
        region = "Tokyo",
        country = "Japan",
        countryCode = "JP",
        latitude = 35.6762,
        longitude = 139.6503,
        timeZoneId = "Asia/Tokyo",
    )

    val SAN_SEBASTIAN_DE_LOS_REYES: City = City(
        id = "es-ss-reyes-stress",
        name = "San Sebastián de los Reyes",
        region = "Madrid",
        country = "Spain",
        countryCode = "ES",
        latitude = 40.5556,
        longitude = -3.6273,
        timeZoneId = "Europe/Madrid",
    )

    /**
     * Builds a deterministic 7-day multi-model stress comparison for `"San Sebastián de los Reyes"`
     * spanning `-12°` to `+14°` (with `−14.2°` model reading at hour 0), active 12h/24h rain across
     * 5/6 models, and a wide frontal temperature split for verifying Share Card print craft and
     * lower Models sections (Rain Timeline, Days Ahead, Hourly Matrix) without network flake.
     */
    fun buildStressComparison(nowMillis: Long): ComparisonData {
        val hourMs = ForecastAligner.HOUR_MILLIS
        val startEpoch = (nowMillis / hourMs) * hourMs
        val models = listOf(
            WeatherModel.ECMWF,
            WeatherModel.GFS,
            WeatherModel.ICON,
            WeatherModel.METEO_FRANCE,
            WeatherModel.MET_NORWAY,
            WeatherModel.GEM,
        )
        // Hour-0 offsets around -12.0°C median so ECMWF reads −14.2° and models spread cleanly
        val baseOffsets = mapOf(
            WeatherModel.ECMWF to -2.2,
            WeatherModel.ICON to -1.1,
            WeatherModel.MET_NORWAY to -0.3,
            WeatherModel.METEO_FRANCE to 0.3,
            WeatherModel.GEM to 1.4,
            WeatherModel.GFS to 2.8,
        )
        val splitWeights = mapOf(
            WeatherModel.ECMWF to -5.8,
            WeatherModel.ICON to -3.6,
            WeatherModel.MET_NORWAY to -1.2,
            WeatherModel.METEO_FRANCE to 1.8,
            WeatherModel.GEM to 4.1,
            WeatherModel.GFS to 6.4,
        )
        val rainScales = mapOf(
            WeatherModel.ECMWF to 1.35,
            WeatherModel.GFS to 0.95,
            WeatherModel.ICON to 1.15,
            WeatherModel.METEO_FRANCE to 0.75,
            WeatherModel.MET_NORWAY to 1.05,
            WeatherModel.GEM to 0.0, // 5/6 models see rain
        )

        val forecasts = LinkedHashMap<WeatherModel, ModelForecast>(models.size)
        for (model in models) {
            val offset = baseOffsets[model] ?: 0.0
            val splitW = splitWeights[model] ?: 0.0
            val rainScale = rainScales[model] ?: 1.0
            val points = ArrayList<ForecastPoint>(168)
            for (h in 0 until 168) {
                val ep = startEpoch + h * hourMs
                // Smooth warm-up from -12°C at h=0 across a winter cold front to +14°C on day 2
                val warmingTrend = -12.0 + 21.0 * (1.0 - kotlin.math.exp(-h / 26.0))
                val diurnal = 4.2 * sin(2.0 * PI * (h - 6.0) / 24.0)
                // Frontal split peaking around hour 38 (~12.2° model spread)
                val splitEnvelope = kotlin.math.exp(-((h - 38.0) * (h - 38.0)) / 36.0)
                val baseTemp = if (h == 0) {
                    -12.0 + offset
                } else {
                    (warmingTrend + diurnal + offset * 0.55 + splitW * splitEnvelope).coerceIn(-16.0, 16.0)
                }

                // Active frontal rain band starting at h=1 (within 2h nowcast lookahead; dry at h=0)
                // plus secondary showers days 2-4
                val primaryRain = if (h in 1..14) {
                    val peak = kotlin.math.exp(-((h - 6.5) * (h - 6.5)) / 14.0)
                    (3.8 * peak * rainScale).takeIf { it >= 0.12 } ?: 0.0
                } else if (h in 52..62 || h in 102..110) {
                    (1.9 * rainScale).takeIf { it >= 0.12 } ?: 0.0
                } else {
                    0.0
                }
                val windMs = (5.5 + 8.5 * kotlin.math.exp(-((h - 9.0) * (h - 9.0)) / 32.0) + 1.4 * cos(h / 4.0) + offset * 0.35)
                    .coerceIn(1.5, 22.0)
                // Frontal gust peak reaches ~22.5 m/s (~81 km/h) at h=9 so Wind Advisory coexists with Cold Advisory
                val gustMultiplier = if (h in 6..12) 1.62 else 1.45
                val windDir = ((235.0 + h * 4.5 + offset * 8.0) % 360.0 + 360.0) % 360.0
                val clouds = if (primaryRain > 0.1) 88.0 else (35.0 + 30.0 * sin(h / 6.0)).coerceIn(10.0, 95.0)
                val humidity = if (primaryRain > 0.1) 86.0 else (58.0 + 16.0 * cos(h / 7.0)).coerceIn(32.0, 96.0)
                val pressureHpa = 1018.0 - 11.0 * kotlin.math.exp(-((h - 10.0) * (h - 10.0)) / 48.0) + 0.04 * h
                val code = when {
                    primaryRain >= 2.0 && baseTemp <= 0.5 -> 73
                    primaryRain >= 2.0 -> 63
                    primaryRain >= 0.1 -> 61
                    clouds >= 75.0 -> 3
                    else -> 2
                }
                points.add(
                    ForecastPoint(
                        epochMillis = ep,
                        temperatureC = baseTemp,
                        apparentTemperatureC = baseTemp - 2.4,
                        dewPointC = baseTemp - 3.0,
                        precipitationMm = primaryRain,
                        windSpeedMs = windMs,
                        windGustsMs = windMs * gustMultiplier,
                        windDirectionDeg = windDir,
                        cloudCoverPct = clouds,
                        humidityPct = humidity,
                        pressureHpa = pressureHpa,
                        uvIndex = if (h % 24 in 10..16) 3.4 else 0.0,
                        weatherCode = code,
                    ),
                )
            }
            forecasts[model] = ModelForecast(
                model = model,
                fetchedAtMillis = startEpoch,
                points = points,
            )
        }

        return ConsensusEngine.compute(
            city = SAN_SEBASTIAN_DE_LOS_REYES,
            modelForecasts = forecasts,
            enabledModels = models.toSet(),
            nowMillis = startEpoch,
        )
    }

    private data class ModelProfile(
        val model: WeatherModel,
        val baseTempMae: Double,
        val baseWindMae: Double,
        val baseRainHitRate: Double,
        val tempBias: Double,
        val windBias: Double,
        val phaseOffset: Double,
        val frontalSensitivity: Double,
        val waveAmp: Double,
    )

    /**
     * Generates an organic 14-day multi-model [AccuracyHistoryFile] modeled on a realistic
     * synoptic weather sequence (calm ridge -> Atlantic cold front -> breezy recovery -> coastal trough)
     * with smooth multi-day autocorrelation and zero mechanical sawtooth oscillation.
     */
    fun buildOrganicAccuracyHistory(
        cityId: String,
        nowMillis: Long,
        includeAemet: Boolean = false,
    ): AccuracyHistoryFile {
        val today = AccuracyEngine.utcDay(nowMillis)
        val totalDays = 14
        val startDay = today - (totalDays - 1)

        val profiles = buildList {
            add(
                ModelProfile(
                    model = WeatherModel.ECMWF,
                    baseTempMae = 0.58,
                    baseWindMae = 0.72,
                    baseRainHitRate = 0.92,
                    tempBias = -0.12,
                    windBias = -0.15,
                    phaseOffset = 0.25,
                    frontalSensitivity = 0.30,
                    waveAmp = 0.16,
                ),
            )
            add(
                ModelProfile(
                    model = WeatherModel.ICON,
                    baseTempMae = 0.82,
                    baseWindMae = 0.94,
                    baseRainHitRate = 0.87,
                    tempBias = 0.18,
                    windBias = 0.22,
                    phaseOffset = 1.10,
                    frontalSensitivity = 0.44,
                    waveAmp = 0.21,
                ),
            )
            if (includeAemet) {
                add(
                    ModelProfile(
                        model = WeatherModel.AEMET,
                        baseTempMae = 0.74,
                        baseWindMae = 0.86,
                        baseRainHitRate = 0.89,
                        tempBias = 0.08,
                        windBias = 0.10,
                        phaseOffset = 0.65,
                        frontalSensitivity = 0.36,
                        waveAmp = 0.18,
                    ),
                )
            }
            add(
                ModelProfile(
                    model = WeatherModel.MET_NORWAY,
                    baseTempMae = 1.02,
                    baseWindMae = 1.08,
                    baseRainHitRate = 0.83,
                    tempBias = -0.35,
                    windBias = 0.18,
                    phaseOffset = 1.95,
                    frontalSensitivity = 0.54,
                    waveAmp = 0.24,
                ),
            )
            add(
                ModelProfile(
                    model = WeatherModel.METEO_FRANCE,
                    baseTempMae = 1.18,
                    baseWindMae = 1.24,
                    baseRainHitRate = 0.78,
                    tempBias = 0.58,
                    windBias = -0.25,
                    phaseOffset = 2.65,
                    frontalSensitivity = 0.68,
                    waveAmp = 0.26,
                ),
            )
            add(
                ModelProfile(
                    model = WeatherModel.GFS,
                    baseTempMae = 1.44,
                    baseWindMae = 1.48,
                    baseRainHitRate = 0.72,
                    tempBias = 0.76,
                    windBias = 0.92,
                    phaseOffset = 3.30,
                    frontalSensitivity = 0.84,
                    waveAmp = 0.28,
                ),
            )
        }

        // Smooth synoptic regime envelope across 14 days (values in 0..1; peak around day 5 and gentle trough day 11)
        val synopticStress = DoubleArray(totalDays) { dayIdx ->
            val d = dayIdx.toDouble()
            val front1 = kotlin.math.exp(-((d - 5.2) * (d - 5.2)) / 6.5)
            val front2 = 0.62 * kotlin.math.exp(-((d - 11.0) * (d - 11.0)) / 5.2)
            val slowDrift = 0.12 * sin(2.0 * PI * d / 13.0)
            (0.18 + 0.75 * front1 + 0.45 * front2 + slowDrift).coerceIn(0.05, 1.15)
        }

        val buckets = ArrayList<AccuracyBucket>(totalDays * profiles.size * 3 + 2)
        val leads = intArrayOf(6, 12, 24)

        for (dayOffset in 0 until totalDays) {
            val utcDay = startDay + dayOffset
            val stress = synopticStress[dayOffset]
            val t = dayOffset.toDouble() / (totalDays - 1).toDouble()

            for (profile in profiles) {
                val slowWave = profile.waveAmp * sin(2.0 * PI * t * 1.35 + profile.phaseOffset) +
                    (profile.waveAmp * 0.45) * cos(2.0 * PI * t * 0.7 + profile.phaseOffset * 0.6)
                val dayTempMae = (profile.baseTempMae + stress * profile.frontalSensitivity * 0.62 + slowWave)
                    .coerceIn(0.28, 3.4)
                val dayWindMae = (profile.baseWindMae + stress * profile.frontalSensitivity * 0.58 + slowWave * 0.85)
                    .coerceIn(0.32, 3.6)
                val dayRainRate = (profile.baseRainHitRate - stress * profile.frontalSensitivity * 0.16 - slowWave * 0.10)
                    .coerceIn(0.42, 0.98)

                for (lead in leads) {
                    val leadScale = when (lead) {
                        6 -> 0.88
                        12 -> 1.00
                        else -> 1.14
                    }
                    val count = 6
                    val tempErr = (dayTempMae * leadScale).coerceIn(0.20, 4.2)
                    val windErr = (dayWindMae * leadScale).coerceIn(0.25, 4.4)
                    val rainHits = (dayRainRate * count).roundToInt().coerceIn(0, count)
                    val rainMisses = (count - rainHits).coerceAtLeast(0)
                    val falseAlarms = if (profile.model == WeatherModel.GFS && rainMisses > 0) rainMisses else 0
                    val hourMask = when (lead) {
                        6 -> 0x0000_003F
                        12 -> 0x0000_0FC0
                        else -> 0x0003_F000
                    }
                    buckets.add(
                        AccuracyBucket(
                            modelWireId = profile.model.wireId,
                            utcDay = utcDay,
                            leadHours = lead,
                            sampleCount = count,
                            temperatureCount = count,
                            temperatureErrorSum = tempErr * count,
                            windCount = count,
                            windErrorSum = windErr * count,
                            rainCount = count,
                            rainHits = rainHits,
                            temperatureBiasSum = profile.tempBias * count,
                            windBiasSum = profile.windBias * count,
                            rainFalseAlarms = falseAlarms,
                            verifiedHoursMask = hourMask,
                        ),
                    )
                }
            }
        }

        // One warming model (3/6 checks) so preliminary row formatting is also exercised cleanly.
        buckets.add(
            AccuracyBucket(
                modelWireId = WeatherModel.GEM.wireId,
                utcDay = today,
                leadHours = 6,
                sampleCount = 3,
                temperatureCount = 3,
                temperatureErrorSum = 3.4,
                windCount = 3,
                windErrorSum = 3.1,
                rainCount = 3,
                rainHits = 2,
                verifiedHoursMask = (1 shl 6) or (1 shl 12) or (1 shl 18),
            ),
        )

        return AccuracyHistoryFile(
            version = AccuracyHistoryFile.CURRENT_VERSION,
            cityId = cityId,
            pending = emptyList(),
            buckets = buckets,
        )
    }
}
