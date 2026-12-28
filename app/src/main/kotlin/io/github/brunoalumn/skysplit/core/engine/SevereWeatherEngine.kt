package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisoryKind
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WindUnit
import java.util.Locale
import java.util.TimeZone

/**
 * Pure severe-weather advisory engine combining:
 * 1. Official meteorological warnings (NOAA NWS, MET Norway MetAlerts, Bright Sky DWD), and
 * 2. Universal 24-hour multi-model consensus extreme thresholds (wind gusts, heavy precipitation,
 *    thunderstorms/hail, extreme heat, extreme cold, and freezing rain) requiring zero extra network calls.
 *
 * Parity-aligned with `mac-companion/Sources/Core/SevereWeather.swift`.
 */
object SevereWeatherEngine {
    const val LOOKAHEAD_HOURS = 24
    const val PRECIP_ROLLING_WINDOW_HOURS = 6
    /** Open-ended official warnings (no expiry timestamp) older than 24 h past onset are suppressed as stale. */
    const val MAX_OPEN_ENDED_WARNING_AGE_MILLIS: Long = 24L * ForecastAligner.HOUR_MILLIS

    // Canonical SI thresholds
    const val SEVERE_GUST_MS = 70.0 / 3.6       // 70 km/h (~43 mph)
    const val EXTREME_GUST_MS = 90.0 / 3.6      // 90 km/h (~56 mph)
    const val SEVERE_HOURLY_RAIN_MM = 8.0
    const val EXTREME_HOURLY_RAIN_MM = 15.0
    const val SEVERE_6H_RAIN_MM = 25.0
    const val EXTREME_6H_RAIN_MM = 40.0
    const val SEVERE_HEAT_C = 36.0
    const val EXTREME_HEAT_C = 40.0
    const val SEVERE_COLD_C = -12.0
    const val EXTREME_COLD_C = -20.0

    private const val EPSILON = 1e-6

    // Word-boundary regexes prevent short tokens ("ice", "is", "lyn", "rain", "wind", etc.) from
    // false-matching unrelated words like "advisory", "service", "risk", "notice", or "localized".
    private val WIND_WORD_REGEX = Regex("""\b(wind|winds|gale|gales)\b""")
    private val RAIN_WORD_REGEX = Regex("""\b(rain|rainfall|downpour)\b""")
    private val THUNDER_WORD_REGEX = Regex("""\blyn\b""")
    private val HEAT_WORD_REGEX = Regex("""\b(heat|heatwave)\b""")
    private val COLD_WORD_REGEX = Regex("""\b(cold|freeze|freezing|frost)\b""")
    private val ICE_WORD_REGEX = Regex("""\b(ice|icy|freezing|sleet|glaze|is)\b""")

    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Evaluates active severe-weather advisories for [comparison] combined with [officialWarnings],
     * filtering out expired or malformed warnings, deduplicating by both ID and semantic key
     * (`source|title|onset|expires`, preferring higher severity, later expiry, and richer description)
     * and suppressing consensus hazards already covered by an official warning, sorted by severity
     * (Extreme → Severe → Moderate, official warnings first).
     */
    fun evaluate(
        comparison: ComparisonData?,
        officialWarnings: List<WeatherAdvisory> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
        tempUnit: TempUnit = TempUnit.CELSIUS,
        windUnit: WindUnit = WindUnit.KMH,
        precipUnit: PrecipUnit = PrecipUnit.MM,
        clockFormat: ClockFormat = ClockFormat.H24,
        locale: Locale = Locale.US,
    ): List<WeatherAdvisory> {
        val bestByKey = LinkedHashMap<String, WeatherAdvisory>(officialWarnings.size)
        val idToKey = HashMap<String, String>(officialWarnings.size)
        for (w in officialWarnings) {
            if (w.title.isBlank()) continue
            if (w.expiresMillis != null && w.expiresMillis <= nowMillis) continue
            if (w.onsetMillis != null && w.expiresMillis != null && w.expiresMillis <= w.onsetMillis) continue
            if (w.expiresMillis == null && !isWithinOpenEndedAge(nowMillis, w.onsetMillis)) continue

            val cleanId = w.id.trim()
            val semanticKey = officialSemanticKey(w)
            val key = if (cleanId.isNotEmpty()) idToKey[cleanId] ?: semanticKey else semanticKey
            val existing = bestByKey[key]
            if (existing == null || isPreferredOfficial(candidate = w, existing = existing)) {
                bestByKey[key] = w
            }
            if (cleanId.isNotEmpty()) {
                idToKey[cleanId] = key
            }
        }
        val activeOfficial = bestByKey.values.toList()

        val consensusAdvisories = if (comparison != null) {
            detectConsensusAdvisories(
                comparison = comparison,
                tempUnit = tempUnit,
                windUnit = windUnit,
                precipUnit = precipUnit,
                clockFormat = clockFormat,
                locale = locale,
                nowMillis = nowMillis,
            ).filter { it.expiresMillis == null || it.expiresMillis > nowMillis }
        } else {
            emptyList()
        }

        // Avoid cluttering the strip by suppressing a consensus advisory when an official warning
        // already covers the same meteorological hazard category.
        val filteredConsensus = consensusAdvisories.filter { consensus ->
            activeOfficial.none { official -> officialCoversKind(official, consensus.kind) }
        }

        return (activeOfficial + filteredConsensus).sortedWith(
            compareByDescending<WeatherAdvisory> { it.severity.rank }
                .thenByDescending { it.isOfficial }
                .thenBy { it.onsetMillis ?: Long.MAX_VALUE },
        )
    }

    /**
     * Scans the next 24 hours of [comparison] for extreme multi-model consensus conditions.
     * When [nowMillis] is provided, already-ended past hours (`epochMillis + 1h <= nowMillis`)
     * are skipped so cached forecasts never surface historical peaks as active alerts.
     */
    fun detectConsensusAdvisories(
        comparison: ComparisonData,
        tempUnit: TempUnit = TempUnit.CELSIUS,
        windUnit: WindUnit = WindUnit.KMH,
        precipUnit: PrecipUnit = PrecipUnit.MM,
        clockFormat: ClockFormat = ClockFormat.H24,
        locale: Locale = Locale.US,
        nowMillis: Long? = null,
    ): List<WeatherAdvisory> {
        val hourly = comparison.hourly
        if (hourly.isEmpty()) return emptyList()
        val startIdx = if (nowMillis != null) {
            hourly.indexOfFirst { it.epochMillis + ForecastAligner.HOUR_MILLIS > nowMillis }
                .takeIf { it >= 0 } ?: return emptyList()
        } else {
            0
        }
        val limit = minOf(hourly.size, startIdx + LOOKAHEAD_HOURS)
        val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
        val advisories = ArrayList<WeatherAdvisory>(4)

        // 1. Extreme / Severe Wind Gusts
        var peakGustMs = -1.0
        var peakGustIdx = -1
        var gustSupportingModels = 0
        var gustTotalModels = 0
        for (i in startIdx until limit) {
            val h = hourly[i]
            val medianGust = h.windGustsMs?.median?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
            if (medianGust > peakGustMs) {
                peakGustMs = medianGust
                peakGustIdx = i
                var support = 0
                var total = 0
                for (pt in h.modelValues.values) {
                    val g = pt.windGustsMs?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                    total++
                    if (g >= SEVERE_GUST_MS - EPSILON) support++
                }
                gustSupportingModels = support
                gustTotalModels = total
            }
        }
        if (peakGustIdx >= 0 && peakGustMs >= SEVERE_GUST_MS - EPSILON) {
            val isExtreme = peakGustMs >= EXTREME_GUST_MS - EPSILON
            val peakHour = hourly[peakGustIdx]
            val clock = Formatters.formatClockTime(peakHour.epochMillis, timeZone, clockFormat, locale)
            val gustText = Formatters.formatWindSpeed(peakGustMs, windUnit, locale = locale)
            val modelSuffix = if (gustTotalModels >= 2) " · $gustSupportingModels/$gustTotalModels models" else ""
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:wind:${peakHour.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.WIND_GUSTS,
                    severity = if (isExtreme) WeatherAdvisorySeverity.EXTREME else WeatherAdvisorySeverity.SEVERE,
                    title = if (isExtreme) "Extreme wind gusts" else "Strong wind gusts",
                    summary = "Gusts up to $gustText around $clock$modelSuffix",
                    description = "Multi-model consensus forecasts wind gusts peaking at $gustText near $clock. Secure loose items and expect difficult travel or outdoor conditions.",
                    source = "Consensus",
                    onsetMillis = peakHour.epochMillis,
                    expiresMillis = peakHour.epochMillis + 3L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = peakGustIdx,
                    isOfficial = false,
                ),
            )
        }

        // 2. Heavy / Extreme Precipitation (hourly spike OR 6-hour cumulative accumulation)
        var peakHourlyRainMm = -1.0
        var peakHourlyRainIdx = -1
        for (i in startIdx until limit) {
            val medianMm = hourly[i].precipitationMm?.median?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
            if (medianMm > peakHourlyRainMm) {
                peakHourlyRainMm = medianMm
                peakHourlyRainIdx = i
            }
        }
        var peak6hRainMm = -1.0
        var peak6hStartIdx = -1
        if (limit - startIdx >= PRECIP_ROLLING_WINDOW_HOURS) {
            for (start in startIdx..(limit - PRECIP_ROLLING_WINDOW_HOURS)) {
                var sum = 0.0
                var hasAny = false
                for (h in start until start + PRECIP_ROLLING_WINDOW_HOURS) {
                    val v = hourly[h].precipitationMm?.median?.takeIf { it.isFinite() && it >= 0.0 }
                    if (v != null) {
                        sum += v
                        hasAny = true
                    }
                }
                if (hasAny && sum.isFinite() && sum > peak6hRainMm) {
                    peak6hRainMm = sum
                    peak6hStartIdx = start
                }
            }
        }
        val hourlyTrigger = peakHourlyRainIdx >= 0 && peakHourlyRainMm >= SEVERE_HOURLY_RAIN_MM - EPSILON
        val rollingTrigger = peak6hStartIdx >= 0 && peak6hRainMm >= SEVERE_6H_RAIN_MM - EPSILON
        if (hourlyTrigger || rollingTrigger) {
            val hourlyExtreme = hourlyTrigger && peakHourlyRainMm >= EXTREME_HOURLY_RAIN_MM - EPSILON
            val rollingExtreme = rollingTrigger && peak6hRainMm >= EXTREME_6H_RAIN_MM - EPSILON
            val isExtreme = hourlyExtreme || rollingExtreme
            val useHourly = hourlyTrigger && (hourlyExtreme || !rollingExtreme)
            val idx = if (useHourly) peakHourlyRainIdx else peak6hStartIdx
            val peakHour = hourly[idx]
            val clock = Formatters.formatClockTime(peakHour.epochMillis, timeZone, clockFormat, locale)
            val detail = if (useHourly) {
                val rateText = Formatters.formatPrecipitation(peakHourlyRainMm, precipUnit, locale = locale)
                "Up to $rateText/h around $clock"
            } else {
                val sumText = Formatters.formatPrecipitation(peak6hRainMm, precipUnit, locale = locale)
                "$sumText over 6 h from $clock"
            }
            val rainModels = if (useHourly) {
                if (peakHour.rainReportingModelCount >= 2) {
                    " · ${peakHour.rainyModelCount}/${peakHour.rainReportingModelCount} models"
                } else {
                    ""
                }
            } else {
                var reportingInWindow = 0
                var rainyInWindow = 0
                val winEnd = minOf(peak6hStartIdx + PRECIP_ROLLING_WINDOW_HOURS, limit)
                for (model in comparison.models) {
                    var modelReported = false
                    var modelRainy = false
                    for (h in peak6hStartIdx until winEnd) {
                        val amt = hourly[h].modelValues[model]?.effectiveRainMm?.takeIf { it.isFinite() } ?: continue
                        modelReported = true
                        if (ConsensusEngine.isRain(amt)) {
                            modelRainy = true
                            break
                        }
                    }
                    if (modelReported) {
                        reportingInWindow++
                        if (modelRainy) rainyInWindow++
                    }
                }
                if (reportingInWindow >= 2) " · $rainyInWindow/$reportingInWindow models" else ""
            }
            val inlineDetail = detail.replaceFirstChar { it.lowercase(locale) }
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:rain:${peakHour.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.HEAVY_RAIN,
                    severity = if (isExtreme) WeatherAdvisorySeverity.EXTREME else WeatherAdvisorySeverity.SEVERE,
                    title = if (isExtreme) "Extreme rainfall" else "Heavy precipitation",
                    summary = "$detail$rainModels",
                    description = "Multi-model consensus indicates intense precipitation ($inlineDetail). Watch for localized flooding and reduced visibility.",
                    source = "Consensus",
                    onsetMillis = peakHour.epochMillis,
                    expiresMillis = peakHour.epochMillis + 6L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = idx,
                    isOfficial = false,
                ),
            )
        }

        // 3. Thunderstorms / Hail (majority of code-reporting models show WMO 95/96/99)
        var thunderIdx = -1
        var thunderHasHail = false
        var thunderCount = 0
        var thunderReporting = 0
        for (i in startIdx until limit) {
            val h = hourly[i]
            var tCount = 0
            var hailCount = 0
            var reporting = 0
            for (pt in h.modelValues.values) {
                val code = pt.weatherCode ?: continue
                reporting++
                if (code in 95..99) {
                    tCount++
                    if (code == 96 || code == 99) hailCount++
                }
            }
            if (reporting > 0 && tCount * 2 >= reporting) {
                if (thunderIdx < 0 || (hailCount > 0 && !thunderHasHail)) {
                    thunderIdx = i
                    thunderHasHail = hailCount > 0
                    thunderCount = tCount
                    thunderReporting = reporting
                }
            }
        }
        if (thunderIdx >= 0) {
            val h = hourly[thunderIdx]
            val clock = Formatters.formatClockTime(h.epochMillis, timeZone, clockFormat, locale)
            val modelSuffix = if (thunderReporting >= 2) " · $thunderCount/$thunderReporting models" else ""
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:thunder:${h.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.THUNDERSTORM,
                    severity = if (thunderHasHail) WeatherAdvisorySeverity.EXTREME else WeatherAdvisorySeverity.SEVERE,
                    title = if (thunderHasHail) "Severe thunderstorm & hail" else "Thunderstorms expected",
                    summary = "Convective activity near $clock$modelSuffix",
                    description = "Weather models indicate thunderstorm risk around $clock. Expect lightning, sudden wind gusts, and brief downpours.",
                    source = "Consensus",
                    onsetMillis = h.epochMillis,
                    expiresMillis = h.epochMillis + 3L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = thunderIdx,
                    isOfficial = false,
                ),
            )
        }

        // 4. Freezing Rain / Ice (majority of code-reporting models show WMO 56/57/66/67)
        var iceIdx = -1
        var iceCount = 0
        var iceReporting = 0
        for (i in startIdx until limit) {
            val h = hourly[i]
            var fCount = 0
            var reporting = 0
            for (pt in h.modelValues.values) {
                val code = pt.weatherCode ?: continue
                reporting++
                if (code == 56 || code == 57 || code == 66 || code == 67) fCount++
            }
            if (reporting > 0 && fCount * 2 >= reporting) {
                iceIdx = i
                iceCount = fCount
                iceReporting = reporting
                break
            }
        }
        if (iceIdx >= 0) {
            val h = hourly[iceIdx]
            val clock = Formatters.formatClockTime(h.epochMillis, timeZone, clockFormat, locale)
            val modelSuffix = if (iceReporting >= 2) " · $iceCount/$iceReporting models" else ""
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:ice:${h.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.FREEZING_RAIN,
                    severity = WeatherAdvisorySeverity.SEVERE,
                    title = "Freezing rain risk",
                    summary = "Icy precipitation around $clock$modelSuffix",
                    description = "Models forecast freezing rain or drizzle near $clock. Roads and sidewalks may become slick rapidly.",
                    source = "Consensus",
                    onsetMillis = h.epochMillis,
                    expiresMillis = h.epochMillis + 3L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = iceIdx,
                    isOfficial = false,
                ),
            )
        }

        // 5. Extreme Heat / Extreme Cold (apparent temperature with actual temperature fallback)
        var maxHeatC = Double.NEGATIVE_INFINITY
        var maxHeatIdx = -1
        var minColdC = Double.POSITIVE_INFINITY
        var minColdIdx = -1
        for (i in startIdx until limit) {
            val h = hourly[i]
            val effectiveTemp = h.apparentTemperatureC?.takeIf { it.isFinite() }
                ?: h.temperatureC?.median?.takeIf { it.isFinite() }
                ?: continue
            if (effectiveTemp > maxHeatC) {
                maxHeatC = effectiveTemp
                maxHeatIdx = i
            }
            if (effectiveTemp < minColdC) {
                minColdC = effectiveTemp
                minColdIdx = i
            }
        }
        if (maxHeatIdx >= 0 && maxHeatC >= SEVERE_HEAT_C - EPSILON) {
            val isExtreme = maxHeatC >= EXTREME_HEAT_C - EPSILON
            val h = hourly[maxHeatIdx]
            val clock = Formatters.formatClockTime(h.epochMillis, timeZone, clockFormat, locale)
            val tempText = Formatters.formatTemperature(maxHeatC, tempUnit, locale = locale)
            val usedApparent = h.apparentTemperatureC?.isFinite() == true
            val prefix = if (usedApparent) "Feels like $tempText" else "Peaks at $tempText"
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:heat:${h.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.EXTREME_HEAT,
                    severity = if (isExtreme) WeatherAdvisorySeverity.EXTREME else WeatherAdvisorySeverity.SEVERE,
                    title = if (isExtreme) "Extreme heat" else "Heat advisory",
                    summary = "$prefix around $clock",
                    description = "Consensus heat peaks near $tempText around $clock. Stay hydrated and limit strenuous midday exposure.",
                    source = "Consensus",
                    onsetMillis = h.epochMillis,
                    expiresMillis = h.epochMillis + 4L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = maxHeatIdx,
                    isOfficial = false,
                ),
            )
        }
        if (minColdIdx >= 0 && minColdC <= SEVERE_COLD_C + EPSILON) {
            val isExtreme = minColdC <= EXTREME_COLD_C + EPSILON
            val h = hourly[minColdIdx]
            val clock = Formatters.formatClockTime(h.epochMillis, timeZone, clockFormat, locale)
            val tempText = Formatters.formatTemperature(minColdC, tempUnit, locale = locale)
            val usedApparent = h.apparentTemperatureC?.isFinite() == true
            val prefix = if (usedApparent) "Wind chill $tempText" else "Drops to $tempText"
            advisories.add(
                WeatherAdvisory(
                    id = "consensus:cold:${h.epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)}",
                    kind = WeatherAdvisoryKind.EXTREME_COLD,
                    severity = if (isExtreme) WeatherAdvisorySeverity.EXTREME else WeatherAdvisorySeverity.SEVERE,
                    title = if (isExtreme) "Extreme cold" else "Cold advisory",
                    summary = "$prefix around $clock",
                    description = "Consensus cold dips to $tempText around $clock. Dress in insulated layers and protect exposed skin.",
                    source = "Consensus",
                    onsetMillis = h.epochMillis,
                    expiresMillis = h.epochMillis + 4L * ForecastAligner.HOUR_MILLIS,
                    peakHourIndex = minColdIdx,
                    isOfficial = false,
                ),
            )
        }

        return advisories
    }

    /**
     * Canonical per-`(cityId, hazard)` deduplication key for severe weather notifications.
     * Official warnings key on their official ID so upgrades/downgrades track the exact warning;
     * consensus advisories key on their hazard category so 1-hour peak shifts never spam at the
     * same severity while genuine severity escalation (`SEVERE` -> `EXTREME`) bypasses cooldown cleanly.
     */
    fun conditionDedupeKey(cityId: String, advisory: WeatherAdvisory): String {
        val cleanCity = sanitizeDedupeSegment(cityId)
        val subject = if (advisory.isOfficial) {
            sanitizeDedupeSegment(advisory.id).ifEmpty {
                "${sanitizeDedupeSegment(advisory.source)}|${sanitizeDedupeSegment(advisory.title)}"
            }
        } else {
            "consensus:${advisory.kind.name}"
        }
        return "severe|$cleanCity|$subject"
    }

    private fun officialSemanticKey(warning: WeatherAdvisory): String {
        val normSource = warning.source.trim().lowercase(Locale.ROOT)
        val normTitle = WHITESPACE_REGEX.replace(warning.title.trim(), " ").lowercase(Locale.ROOT)
        val onsetSec = warning.onsetMillis?.let { kotlin.math.round(it / 1000.0).toLong() } ?: Long.MIN_VALUE
        val expiresSec = warning.expiresMillis?.let { kotlin.math.round(it / 1000.0).toLong() } ?: Long.MAX_VALUE
        return "$normSource|$normTitle|$onsetSec|$expiresSec"
    }

    private fun isPreferredOfficial(candidate: WeatherAdvisory, existing: WeatherAdvisory): Boolean {
        if (candidate.severity.rank != existing.severity.rank) {
            return candidate.severity.rank > existing.severity.rank
        }
        val candExp = candidate.expiresMillis ?: Long.MIN_VALUE
        val existExp = existing.expiresMillis ?: Long.MIN_VALUE
        if (candExp != existExp) {
            return candExp > existExp
        }
        val candDescLen = candidate.description?.trim()?.length ?: 0
        val existDescLen = existing.description?.trim()?.length ?: 0
        return candDescLen > existDescLen
    }

    private fun sanitizeDedupeSegment(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim()

    private fun isWithinOpenEndedAge(nowMillis: Long, onsetMillis: Long?): Boolean {
        if (onsetMillis == null) return true
        if (nowMillis < onsetMillis) return true
        val elapsed = nowMillis - onsetMillis
        if (elapsed < 0L) return false // signed Long overflow on corrupt extreme onsetMillis
        return elapsed <= MAX_OPEN_ENDED_WARNING_AGE_MILLIS
    }

    /**
     * Produces a concise background notification payload (`title`, `body`, `fingerprint`) when an
     * active severe/official advisory warrants alerting the user.
     */
    fun detectSevereWeatherAlert(
        cityName: String,
        cityId: String,
        advisories: List<WeatherAdvisory>,
    ): Triple<String, String, String>? {
        val top = advisories.firstOrNull { it.isOfficial || it.severity.rank >= WeatherAdvisorySeverity.SEVERE.rank }
            ?: return null
        val badge = if (top.isOfficial) top.source else top.severity.label
        val title = "$cityName · ${top.title}"
        val body = if (top.summary.isNotBlank()) "$badge · ${top.summary}" else badge
        val fingerprint = conditionDedupeKey(cityId, top)
        return Triple(title, body, fingerprint)
    }

    internal fun officialCoversKind(official: WeatherAdvisory, kind: WeatherAdvisoryKind): Boolean {
        if (kind == WeatherAdvisoryKind.OFFICIAL) return false
        if (official.kind == kind) return true
        val text = "${official.title} ${official.summary}".lowercase(Locale.ROOT)
        return when (kind) {
            WeatherAdvisoryKind.WIND_GUSTS ->
                WIND_WORD_REGEX.containsMatchIn(text) || "storm" in text || "böen" in text || "vind" in text || "kuling" in text
            WeatherAdvisoryKind.HEAVY_RAIN ->
                RAIN_WORD_REGEX.containsMatchIn(text) || "flood" in text || "regen" in text || "nedbør" in text
            WeatherAdvisoryKind.THUNDERSTORM ->
                "thunder" in text || "gewitter" in text || "torden" in text || THUNDER_WORD_REGEX.containsMatchIn(text)
            WeatherAdvisoryKind.EXTREME_HEAT ->
                HEAT_WORD_REGEX.containsMatchIn(text) || "hitze" in text
            WeatherAdvisoryKind.EXTREME_COLD ->
                COLD_WORD_REGEX.containsMatchIn(text) || "kälte" in text
            WeatherAdvisoryKind.FREEZING_RAIN ->
                ICE_WORD_REGEX.containsMatchIn(text) || "glätte" in text || "glattis" in text || "isdekke" in text || "isingsfare" in text || "underkjølt" in text
            WeatherAdvisoryKind.OFFICIAL -> false
        }
    }

    fun formatExpirySuffix(expiresMillis: Long?, timeZone: TimeZone, clockFormat: ClockFormat, locale: Locale = Locale.US): String? {
        if (expiresMillis == null) return null
        val clock = Formatters.formatClockTime(expiresMillis, timeZone, clockFormat, locale)
        return "Until $clock"
    }
}
