package io.github.brunoalumn.skysplit.data.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.RainIntensityTier
import io.github.brunoalumn.skysplit.core.model.RainNowcastSource
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisorySeverity
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider
import kotlinx.coroutines.CancellationException
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Notification category determining channel, importance, cooldown, and deep-link destination. */
enum class SkysplitAlertKind(
    val wireId: String,
    val channelId: String,
    val targetTab: SkysplitTab,
    val deepLinkSource: String,
    val cooldownMillis: Long,
    internal val idRangeBase: Int,
) {
    SEVERE_WEATHER(
        wireId = "severe",
        channelId = SkysplitBackgroundWorker.CHANNEL_ID_SEVERE,
        targetTab = SkysplitTab.MODELS,
        deepLinkSource = "notif_severe",
        cooldownMillis = 4L * 3_600_000L,
        idRangeBase = 47_840,
    ),
    RAIN_STARTING(
        wireId = "rain",
        channelId = SkysplitBackgroundWorker.CHANNEL_ID_RAIN,
        targetTab = SkysplitTab.RADAR,
        deepLinkSource = "notif_rain",
        cooldownMillis = 2L * 3_600_000L,
        idRangeBase = 347_840,
    ),
    DIVERGENCE(
        wireId = "divergence",
        channelId = SkysplitBackgroundWorker.CHANNEL_ID,
        targetTab = SkysplitTab.MODELS,
        deepLinkSource = "notif_divergence",
        cooldownMillis = 4L * 3_600_000L,
        idRangeBase = 647_840,
    ),
}

/** Pure channel metadata descriptor for idempotent creation and unit-test verification. */
internal data class NotificationChannelSpec(
    val id: String,
    val name: String,
    val description: String,
    val importance: Int,
)

/** Evaluated alert candidate ready for quiet-hours filtering, dedupe, and notification posting. */
internal data class AlertCandidate(
    val kind: SkysplitAlertKind,
    val cityId: String,
    val title: String,
    val body: String,
    val fingerprint: String,
    val cooldownMillis: Long = kind.cooldownMillis,
    val advisorySeverity: WeatherAdvisorySeverity? = null,
    val isOfficialAdvisory: Boolean = false,
)

/**
 * Pure, testable battery-efficiency, quiet-hours, and delivery policies for [SkysplitBackgroundWorker].
 */
internal object SkysplitBackgroundPolicy {
    const val MAX_OBSERVATION_FETCHES_PER_RUN: Int = 4
    const val NEARBY_OBSERVATION_REUSE_METERS: Double = 2_000.0

    /**
     * Returns true when [epochMillis] falls inside `[startHour, endHour)` in [timeZone].
     * Supports overnight wrap-around windows (`22..7`), same-day windows (`13..15`), out-of-range
     * or negative hour normalization, DST transitions, and non-whole-hour timezones.
     * Equal normalized `startHour == endHour` is an empty window and returns false.
     */
    fun isInQuietHours(
        epochMillis: Long,
        startHour: Int,
        endHour: Int,
        timeZone: TimeZone,
    ): Boolean = ConsensusEngine.isInQuietHours(
        epochMillis = epochMillis,
        startHour = startHour,
        endHour = endHour,
        timeZone = timeZone,
    )

    /**
     * Returns whether background alert network fetching should run right now.
     * Avoids waking the radio during quiet hours or when notifications are disabled.
     */
    fun shouldRunBackgroundAlertCheck(
        settings: AppSettings,
        hasActiveCity: Boolean,
        canPostNotifications: Boolean,
        nowMillis: Long,
        timeZone: TimeZone,
    ): Boolean {
        if (!hasActiveCity || !settings.divergenceAlertsEnabled || !canPostNotifications) {
            return false
        }
        val inQuietHours = settings.quietHoursEnabled &&
            isInQuietHours(
                epochMillis = nowMillis,
                startHour = settings.quietHoursStartHour,
                endHour = settings.quietHoursEndHour,
                timeZone = timeZone,
            )
        return !inQuietHours
    }

    /**
     * Returns whether the active city's forecast should be refreshed in the background
     * (either to evaluate alerts or to keep placed home-screen widgets fresh after Doze).
     */
    fun shouldFetchActiveCityForecast(
        shouldCheckAlerts: Boolean,
        hasActiveCity: Boolean,
        hasPlacedWidgets: Boolean,
    ): Boolean = hasActiveCity && (shouldCheckAlerts || hasPlacedWidgets)

    /**
     * Validates that a fresh on-disk forecast cache actually contains usable data for the user's
     * currently enabled models (never reusing an all-errored, empty, or missing-model cache).
     */
    fun hasUsableFreshForecasts(
        forecasts: List<ModelForecast>?,
        enabledModels: Set<WeatherModel>,
    ): Boolean {
        if (forecasts.isNullOrEmpty() || enabledModels.isEmpty()) return false
        val byModel = forecasts.associateBy { it.model }
        val hasValidEnabled = enabledModels.any { model ->
            val f = byModel[model]
            f != null && f.error == null && f.points.isNotEmpty()
        }
        if (!hasValidEnabled) return false
        val missingGlobalEnabled = enabledModels.any { model ->
            model != WeatherModel.AEMET && model !in byModel
        }
        return !missingGlobalEnabled
    }

    /**
     * Returns true when a background forecast fetch was attempted (e.g. waking from Doze offline)
     * and yielded zero valid forecasts, so WorkManager should schedule exponential backoff retry.
     */
    fun shouldRetryAfterEmptyFetch(
        attemptedFetch: Boolean,
        validForecastCount: Int,
        runAttemptCount: Int,
        maxRetryAttempts: Int = SkysplitBackgroundWorker.MAX_BACKGROUND_RETRY_ATTEMPTS,
    ): Boolean = attemptedFetch && validForecastCount == 0 && runAttemptCount < maxRetryAttempts

    /**
     * Deterministic quiet-hours & toggle delivery gate evaluated in [deviceTimeZone] (never the
     * remote city's timezone).
     *
     * By default (`allowExtremeOfficialBypass = false`), quiet hours strictly silence all alerts,
     * honoring the Settings copy ("Silence notifications between ..."). When an explicit bypass
     * is requested (`allowExtremeOfficialBypass = true`), only official [WeatherAdvisorySeverity.EXTREME]
     * warnings bypass quiet hours.
     */
    fun shouldDeliverAlert(
        kind: SkysplitAlertKind,
        settings: AppSettings,
        nowMillis: Long,
        deviceTimeZone: TimeZone,
        advisorySeverity: WeatherAdvisorySeverity? = null,
        isOfficialAdvisory: Boolean = false,
        allowExtremeOfficialBypass: Boolean = false,
    ): Boolean {
        if (!settings.divergenceAlertsEnabled) return false
        when (kind) {
            SkysplitAlertKind.SEVERE_WEATHER -> if (!settings.severeWeatherAlertsEnabled) return false
            SkysplitAlertKind.RAIN_STARTING -> if (!settings.rainStartingAlertsEnabled) return false
            SkysplitAlertKind.DIVERGENCE -> Unit
        }
        if (!settings.quietHoursEnabled) return true
        val inQuiet = isInQuietHours(
            epochMillis = nowMillis,
            startHour = settings.quietHoursStartHour,
            endHour = settings.quietHoursEndHour,
            timeZone = deviceTimeZone,
        )
        if (!inQuiet) return true
        return allowExtremeOfficialBypass &&
            kind == SkysplitAlertKind.SEVERE_WEATHER &&
            isOfficialAdvisory &&
            advisorySeverity == WeatherAdvisorySeverity.EXTREME
    }

    /**
     * Checks whether [city] is close enough to a previously fetched coordinate to reuse its
     * hourly observations without making another network call.
     */
    fun findReusableObservations(
        city: City,
        fetchedByCity: List<Pair<City, List<HourlyObservation>>>,
    ): List<HourlyObservation>? {
        for ((sourceCity, observations) in fetchedByCity) {
            val dist = Formatters.distanceMeters(
                city.latitude,
                city.longitude,
                sourceCity.latitude,
                sourceCity.longitude,
            )
            if (dist <= NEARBY_OBSERVATION_REUSE_METERS) {
                return observations
            }
        }
        return null
    }

    /**
     * Stable, collision-resistant notification ID scoped by `(cityId, kind)` so distinct alert
     * kinds for the same city occupy disjoint numeric bands and distinct cities never overwrite
     * each other's notifications.
     */
    fun notificationIdFor(cityId: String, kind: SkysplitAlertKind): Int {
        val key = "$cityId|${kind.wireId}"
        var hash = 0x811C9DC5.toInt()
        for (i in key.indices) {
            hash = hash xor key[i].code
            hash *= 0x01000193
        }
        val bucket = hash and 0x3FFFF // 0..262_143, strictly < 300_000 band spacing
        return kind.idRangeBase + bucket
    }

    fun alertDeepLinkUri(cityId: String, kind: SkysplitAlertKind): String =
        "skysplit://alert/${kind.wireId}/${URLEncoder.encode(cityId, Charsets.UTF_8.name())}"
}

/**
 * Pure, bounded per-fingerprint cooldown tracker surviving restarts and multiple cities/alert types.
 */
internal object AlertDedupeTracker {
    const val MAX_DEDUPE_ENTRIES: Int = 64
    const val MAX_ENTRY_AGE_MILLIS: Long = 48L * 3_600_000L
    private const val CLOCK_SKEW_TOLERANCE_MILLIS: Long = 5L * 60_000L

    fun shouldSuppress(
        fingerprint: String,
        cooldownMillis: Long,
        nowMillis: Long,
        history: Map<String, Long>,
        legacyFingerprint: String? = null,
        legacySentMillis: Long = 0L,
    ): Boolean {
        if (cooldownMillis <= 0L) return false
        val recordedAt = history[fingerprint]
        if (recordedAt != null && isWithinCooldown(recordedAt, cooldownMillis, nowMillis)) {
            return true
        }
        if (legacyFingerprint != null &&
            legacyFingerprint == fingerprint &&
            legacySentMillis > 0L &&
            isWithinCooldown(legacySentMillis, cooldownMillis, nowMillis)
        ) {
            return true
        }
        return false
    }

    fun recordSent(
        fingerprint: String,
        nowMillis: Long,
        history: Map<String, Long>,
    ): Map<String, Long> {
        val pruned = LinkedHashMap<String, Long>(history.size + 1)
        for ((key, ts) in history) {
            if (key.isBlank() || ts <= 0L) continue
            val age = nowMillis - ts
            if (age in -CLOCK_SKEW_TOLERANCE_MILLIS..MAX_ENTRY_AGE_MILLIS) {
                pruned[key] = ts
            }
        }
        pruned[fingerprint] = nowMillis
        if (pruned.size <= MAX_DEDUPE_ENTRIES) return pruned
        return pruned.entries
            .sortedByDescending { it.value }
            .take(MAX_DEDUPE_ENTRIES)
            .associate { it.key to it.value }
    }

    fun encode(history: Map<String, Long>): String =
        history.entries
            .sortedByDescending { it.value }
            .take(MAX_DEDUPE_ENTRIES)
            .joinToString("\n") { (fp, ts) -> "$ts\t${fp.replace('\n', ' ').replace('\t', ' ')}" }

    fun decode(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, Long>()
        for (line in raw.lineSequence()) {
            val tabIdx = line.indexOf('\t')
            if (tabIdx <= 0 || tabIdx >= line.lastIndex) continue
            val ts = line.substring(0, tabIdx).toLongOrNull() ?: continue
            val fp = line.substring(tabIdx + 1)
            if (ts > 0L && fp.isNotBlank()) {
                result[fp] = ts
            }
        }
        return result
    }

    private fun isWithinCooldown(sentAtMillis: Long, cooldownMillis: Long, nowMillis: Long): Boolean {
        val elapsed = nowMillis - sentAtMillis
        if (elapsed in 0L until cooldownMillis) return true
        // Tolerate minor backward NTP clock adjustments (<= 5 min) without permanently blocking alerts.
        return elapsed < 0L && -elapsed <= CLOCK_SKEW_TOLERANCE_MILLIS
    }
}

/**
 * Pure, unit- and clock-format-aware evaluator for severe-weather, rain-starting, and divergence
 * background notifications.
 */
internal object SkysplitAlertEvaluator {
    private const val EPSILON = 1e-6
    private const val KMH_PER_MS = 3.6

    private data class DivergenceDetection(
        val category: String,
        val peakEpochMillis: Long,
        val message: String,
    )

    fun evaluate(
        city: City,
        comparison: ComparisonData,
        officialWarnings: List<WeatherAdvisory>,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        nowMillis: Long,
        locale: Locale = Locale.US,
    ): AlertCandidate? {
        if (!settings.divergenceAlertsEnabled) return null

        // 1. Severe weather (highest priority)
        if (settings.severeWeatherAlertsEnabled) {
            val advisories = SevereWeatherEngine.evaluate(
                comparison = comparison,
                officialWarnings = officialWarnings,
                nowMillis = nowMillis,
                tempUnit = settings.tempUnit,
                windUnit = settings.windUnit,
                precipUnit = settings.precipUnit,
                clockFormat = resolvedClock,
                locale = locale,
            )
            val top = advisories.firstOrNull {
                it.isOfficial || it.severity.rank >= WeatherAdvisorySeverity.SEVERE.rank
            }
            if (top != null) {
                val badge = if (top.isOfficial) top.source else top.severity.label
                val title = "${city.name} · ${top.title}"
                val body = if (top.summary.isNotBlank()) "$badge · ${top.summary}" else badge
                val fingerprint = "severe|${city.id}|${top.id}|${top.severity.name}"
                return AlertCandidate(
                    kind = SkysplitAlertKind.SEVERE_WEATHER,
                    cityId = city.id,
                    title = title,
                    body = body,
                    fingerprint = fingerprint,
                    advisorySeverity = top.severity,
                    isOfficialAdvisory = top.isOfficial,
                )
            }
        }

        // 2. Rain starting within 2 hours (stable hour-bucket fingerprint so mutating countdown never spams)
        if (settings.rainStartingAlertsEnabled) {
            detectRainStartingCandidate(
                city = city,
                comparison = comparison,
                settings = settings,
                resolvedClock = resolvedClock,
                nowMillis = nowMillis,
                locale = locale,
            )?.let { return it }
        }

        // 3. Multi-model divergence (respects tempUnit, windUnit, precipUnit, and 12h/24h clock)
        val divergence = detectDivergence(
            comparison = comparison,
            settings = settings,
            resolvedClock = resolvedClock,
            locale = locale,
        )
        if (divergence != null) {
            val hourBucket = divergence.peakEpochMillis.floorDiv(ForecastAligner.HOUR_MILLIS)
            return AlertCandidate(
                kind = SkysplitAlertKind.DIVERGENCE,
                cityId = city.id,
                title = "${city.name} · Models diverge",
                body = divergence.message,
                fingerprint = "divergence|${city.id}|${divergence.category}|$hourBucket",
            )
        }

        return null
    }

    internal fun detectRainStartingCandidate(
        city: City,
        comparison: ComparisonData,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        nowMillis: Long,
        radarStartMillis: Long? = null,
        radarPeakRateMmH: Double? = null,
        locale: Locale = Locale.US,
    ): AlertCandidate? {
        val nowcast = ConsensusEngine.rainApproachingNowcast(
            hourly = comparison.hourly,
            nowMillis = nowMillis,
            radarStartMillis = radarStartMillis,
            radarPeakRateMmH = radarPeakRateMmH,
        ) ?: return null
        val timeZone = ForecastAligner.resolveTimeZone(city.timeZoneId)
        val countdown = ConsensusEngine.formatNowcastCountdown(
            minutesUntilStart = nowcast.minutesUntilStart,
            approximate = nowcast.source == RainNowcastSource.MODELS,
        )
        val clock = Formatters.formatClockTime(nowcast.startMillis, timeZone, resolvedClock, locale)
        val parts = ArrayList<String>(4)
        parts.add("Rain starting $countdown ($clock)")
        if (nowcast.totalModelCount > 0) {
            val modelLabel = if (nowcast.totalModelCount == 1) {
                "${Formatters.formatNumber(1.0, 0, locale)} model"
            } else {
                "${Formatters.formatNumber(nowcast.rainyModelCount.toDouble(), 0, locale)}/" +
                    "${Formatters.formatNumber(nowcast.totalModelCount.toDouble(), 0, locale)} models"
            }
            parts.add(modelLabel)
        }
        val peakRate = nowcast.peakRateMmH?.takeIf { it.isFinite() && it >= ConsensusEngine.RAIN_THRESHOLD_MM }
        if (nowcast.intensityTier != RainIntensityTier.LIGHT) {
            val rateSuffix = peakRate?.let {
                val formatted = Formatters.formatPrecipitation(it, settings.precipUnit, includeUnit = true, locale = locale)
                " ($formatted/h)"
            }.orEmpty()
            parts.add("${nowcast.intensityTier.label}$rateSuffix")
        }
        val startHourBucket = nowcast.startMillis.floorDiv(ForecastAligner.HOUR_MILLIS)
        return AlertCandidate(
            kind = SkysplitAlertKind.RAIN_STARTING,
            cityId = city.id,
            title = "${city.name} · Rain starting soon",
            body = parts.joinToString(" · "),
            fingerprint = "rain|${city.id}|$startHourBucket",
        )
    }

    /**
     * Unit- and clock-format-aware divergence detection matching [ConsensusEngine.detectDivergenceAlert]
     * thresholds and priority (3h rain split -> ±2h gust split -> 07:00..22:00 daytime temp split).
     */
    internal fun detectDivergenceAlertMessage(
        comparison: ComparisonData,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale = Locale.US,
    ): String? = detectDivergence(comparison, settings, resolvedClock, locale)?.message

    private fun detectDivergence(
        comparison: ComparisonData,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        if (comparison.models.size < 2 || comparison.hourly.isEmpty()) return null
        val timeZone = ForecastAligner.resolveTimeZone(comparison.city.timeZoneId)
        val strict = settings.divergenceStrictMode

        val resolvedRainMm = if (settings.alertRainThresholdMm.isFinite()) {
            settings.alertRainThresholdMm.coerceAtLeast(0.5)
        } else if (strict) {
            6.0
        } else {
            3.0
        }
        val resolvedTempC = if (settings.alertTempSpreadC.isFinite()) {
            settings.alertTempSpreadC.coerceAtLeast(1.5)
        } else if (strict) {
            7.0
        } else {
            5.0
        }
        val quietShare = if (strict) 0.5 else 0.4
        val gustThresholdMs = (if (strict) 75.0 else 55.0) / KMH_PER_MS
        val lookahead = minOf(comparison.hourly.size, ConsensusEngine.DIVERGENCE_LOOKAHEAD_HOURS)

        detectRainSplit(comparison, lookahead, resolvedRainMm, quietShare, timeZone, settings, resolvedClock, locale)
            ?.let { return it }
        detectGustSplit(comparison, lookahead, gustThresholdMs, quietShare, timeZone, settings, resolvedClock, locale)
            ?.let { return it }
        return detectTemperatureSplit(comparison, lookahead, resolvedTempC, timeZone, settings, resolvedClock, locale)
    }

    private fun detectRainSplit(
        comparison: ComparisonData,
        lookahead: Int,
        rainThresholdMm: Double,
        quietShare: Double,
        timeZone: TimeZone,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        val lastStart = lookahead - ConsensusEngine.DIVERGENCE_RAIN_WINDOW_HOURS
        if (lastStart < 0) return null

        var bestPeakMm = -1.0
        var bestDetection: DivergenceDetection? = null

        for (start in 0..lastStart) {
            var wettestModel: WeatherModel? = null
            var wettestTotal = -1.0
            var reporting = 0
            val dryModels = ArrayList<WeatherModel>()

            for (model in comparison.models) {
                var sum = 0.0
                var complete = true
                for (h in start until start + ConsensusEngine.DIVERGENCE_RAIN_WINDOW_HOURS) {
                    val amt = comparison.hourly[h].modelValues[model]?.precipitationMm
                        ?.takeIf { it.isFinite() && it >= 0.0 }
                    if (amt == null) {
                        complete = false
                        break
                    }
                    sum += amt
                }
                if (!complete) continue
                reporting++
                if (sum > wettestTotal) {
                    wettestTotal = sum
                    wettestModel = model
                }
                if (sum < ConsensusEngine.DIVERGENCE_DRY_THRESHOLD_MM - EPSILON) {
                    dryModels.add(model)
                }
            }

            if (reporting < 2 || wettestModel == null) continue
            if (wettestTotal < rainThresholdMm - EPSILON) continue
            if (dryModels.size < reporting * quietShare - EPSILON) continue

            if (wettestTotal > bestPeakMm) {
                bestPeakMm = wettestTotal
                var peakHourIdx = start
                var peakHourAmt = -1.0
                for (h in start until start + ConsensusEngine.DIVERGENCE_RAIN_WINDOW_HOURS) {
                    val amt = comparison.hourly[h].modelValues[wettestModel]?.precipitationMm ?: 0.0
                    if (amt > peakHourAmt) {
                        peakHourAmt = amt
                        peakHourIdx = h
                    }
                }
                val peakMillis = comparison.hourly[peakHourIdx].epochMillis
                val whenText = formatAlertTime(peakMillis, timeZone, resolvedClock, locale)
                val rainText = Formatters.formatPrecipitation(
                    millimeters = wettestTotal,
                    unit = settings.precipUnit,
                    includeUnit = true,
                    locale = locale,
                )
                val dryText = formatModelList(dryModels, reporting, locale)
                bestDetection = DivergenceDetection(
                    category = "rain",
                    peakEpochMillis = peakMillis,
                    message = "$whenText · ${wettestModel.shortName} sees $rainText rain vs $dryText dry",
                )
            }
        }
        return bestDetection
    }

    private fun detectGustSplit(
        comparison: ComparisonData,
        lookahead: Int,
        gustThresholdMs: Double,
        quietShare: Double,
        timeZone: TimeZone,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        var bestGustMs = -1.0
        var bestDetection: DivergenceDetection? = null
        val totalHours = comparison.hourly.size

        for (i in 0 until lookahead) {
            val winStart = (i - ConsensusEngine.DIVERGENCE_GUST_TOLERANCE_HOURS).coerceAtLeast(0)
            val winEnd = (i + ConsensusEngine.DIVERGENCE_GUST_TOLERANCE_HOURS).coerceAtMost(totalHours - 1)
            val winSize = winEnd - winStart + 1

            var strongestModel: WeatherModel? = null
            var strongestAtHour = -1.0
            var reporting = 0
            val calmModels = ArrayList<WeatherModel>()

            for (model in comparison.models) {
                var maxInWin = -1.0
                var count = 0
                for (h in winStart..winEnd) {
                    val g = comparison.hourly[h].modelValues[model]?.windGustsMs
                        ?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
                    count++
                    if (g > maxInWin) maxInWin = g
                }
                if (count < winSize) continue
                reporting++
                val atHour = comparison.hourly[i].modelValues[model]?.windGustsMs
                    ?.takeIf { it.isFinite() && it >= 0.0 }
                if (atHour != null && atHour > strongestAtHour) {
                    strongestAtHour = atHour
                    strongestModel = model
                }
                if (maxInWin <= ConsensusEngine.DIVERGENCE_CALM_GUSTS_MS + EPSILON) {
                    calmModels.add(model)
                }
            }

            if (reporting < 2 || strongestModel == null) continue
            if (strongestAtHour < gustThresholdMs - EPSILON) continue
            if (calmModels.size < reporting * quietShare - EPSILON) continue

            if (strongestAtHour > bestGustMs) {
                bestGustMs = strongestAtHour
                val peakMillis = comparison.hourly[i].epochMillis
                val whenText = formatAlertTime(peakMillis, timeZone, resolvedClock, locale)
                val gustText = Formatters.formatWindSpeed(
                    speedMs = strongestAtHour,
                    unit = settings.windUnit,
                    includeUnit = true,
                    locale = locale,
                )
                val calmText = formatModelList(calmModels, reporting, locale)
                bestDetection = DivergenceDetection(
                    category = "gust",
                    peakEpochMillis = peakMillis,
                    message = "$whenText · ${strongestModel.shortName} sees $gustText gusts vs $calmText calm",
                )
            }
        }
        return bestDetection
    }

    private fun detectTemperatureSplit(
        comparison: ComparisonData,
        lookahead: Int,
        tempThresholdC: Double,
        timeZone: TimeZone,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        val calendar = Calendar.getInstance(timeZone)
        var bestSpread = -1.0
        var bestDetection: DivergenceDetection? = null

        for (i in 0 until lookahead) {
            val hour = comparison.hourly[i]
            calendar.timeInMillis = hour.epochMillis
            val minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
            if (minuteOfDay !in (7 * 60)..(22 * 60)) continue

            var highModel: WeatherModel? = null
            var highVal = Double.NEGATIVE_INFINITY
            var lowModel: WeatherModel? = null
            var lowVal = Double.POSITIVE_INFINITY
            var count = 0

            for (model in comparison.models) {
                val t = hour.modelValues[model]?.temperatureC?.takeIf { it.isFinite() } ?: continue
                count++
                if (t > highVal) {
                    highVal = t
                    highModel = model
                }
                if (t < lowVal) {
                    lowVal = t
                    lowModel = model
                }
            }

            if (count < 2 || highModel == null || lowModel == null) continue
            val spread = highVal - lowVal
            if (spread < tempThresholdC - EPSILON) continue

            if (spread > bestSpread) {
                bestSpread = spread
                val whenText = formatAlertTime(hour.epochMillis, timeZone, resolvedClock, locale)
                val highText = Formatters.formatTemperature(
                    celsius = highVal,
                    unit = settings.tempUnit,
                    includeUnitSymbol = true,
                    locale = locale,
                )
                val lowText = Formatters.formatTemperature(
                    celsius = lowVal,
                    unit = settings.tempUnit,
                    includeUnitSymbol = true,
                    locale = locale,
                )
                bestDetection = DivergenceDetection(
                    category = "temp",
                    peakEpochMillis = hour.epochMillis,
                    message = "$whenText · ${highModel.shortName} $highText vs ${lowModel.shortName} $lowText",
                )
            }
        }
        return bestDetection
    }

    private fun formatAlertTime(
        epochMillis: Long,
        timeZone: TimeZone,
        clockFormat: ClockFormat,
        locale: Locale,
    ): String {
        val day = Formatters.formatDayName(epochMillis, timeZone, dayIndex = null, full = false, locale = locale)
        val clock = Formatters.formatClockTime(epochMillis, timeZone, clockFormat, locale)
        return "$day $clock"
    }

    private fun formatModelList(models: List<WeatherModel>, total: Int, locale: Locale = Locale.US): String = when {
        models.isEmpty() || models.size > 3 -> {
            val countText = Formatters.formatNumber(models.size.toDouble(), 0, locale)
            val totalText = Formatters.formatNumber(total.toDouble(), 0, locale)
            "$countText of $totalText models"
        }
        models.size == 1 -> models[0].shortName
        else -> "${models.dropLast(1).joinToString(", ") { it.shortName }} & ${models.last().shortName}"
    }
}

/**
 * Battery-respectful periodic background worker (every 6 hours, connected + battery not low):
 * 1. Verifies matured forecast accuracy snapshots against Open-Meteo observed actuals (only calling
 *    network when a city actually has matured pending snapshots).
 * 2. When alerts are enabled and outside device-local quiet hours, refreshes the active city and
 *    posts a unit-consistent, deduplicated, deep-linked notification on the appropriate channel.
 */
class SkysplitBackgroundWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = AppStore(applicationContext)
        val client = ForecastClient(aemetClient = AemetClient(appStore = store))
        val persisted = store.readSettings()
        val aemetApiKey = store.readSyncSecrets().aemetApiKey
        val nowMillis = System.currentTimeMillis()
        val hasPlacedWidgets = ConsensusWidgetProvider.hasPlacedWidgets(applicationContext)

        val activeCity = resolveActiveCity(
            savedCities = persisted.savedCities,
            currentLocationCity = persisted.currentLocationCity,
            activeCityId = persisted.activeCityId,
            isUsingCurrentLocation = persisted.isUsingCurrentLocation,
        )
        val trackedCities = buildList {
            if (activeCity != null) add(activeCity)
            for (city in persisted.savedCities) {
                if (none { it.id == city.id }) add(city)
            }
        }

        if (trackedCities.isEmpty() && !persisted.settings.divergenceAlertsEnabled && !hasPlacedWidgets) {
            return Result.success()
        }

        // 1. Verify matured accuracy snapshots with bounded network calls per background run.
        var observationFetches = 0
        val fetchedObservations = ArrayList<Pair<City, List<HourlyObservation>>>(
            SkysplitBackgroundPolicy.MAX_OBSERVATION_FETCHES_PER_RUN,
        )
        for (city in trackedCities) {
            if (isStopped) return Result.success()
            try {
                val history = store.readAccuracyHistory(city.id)
                val matured = AccuracyEngine.maturedPending(history, nowMillis)
                if (matured.isNotEmpty()) {
                    val reusable = SkysplitBackgroundPolicy.findReusableObservations(city, fetchedObservations)
                    val observations = if (reusable != null) {
                        reusable
                    } else {
                        if (observationFetches >= SkysplitBackgroundPolicy.MAX_OBSERVATION_FETCHES_PER_RUN) {
                            continue
                        }
                        observationFetches++
                        client.fetchObservations(city.latitude, city.longitude).also {
                            fetchedObservations.add(city to it)
                        }
                    }
                    store.updateAccuracyHistory(city.id) { current ->
                        AccuracyEngine.verify(current, observations, nowMillis)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Skip failing city silently; next periodic run will retry.
            }
        }

        // Enforce bounded disk storage across forecast, AQ, warnings, and accuracy files.
        val retainedCityIds = buildSet {
            activeCity?.id?.let(::add)
            persisted.currentLocationCity?.id?.let(::add)
            persisted.savedCities.forEach { add(it.id) }
        }
        store.pruneCacheFiles(retainedCityIds = retainedCityIds, nowMillis = nowMillis)

        // 2. Active-city forecast refresh (for alerts outside quiet hours OR to keep placed widgets fresh).
        var updatedForecastCache = false
        val alertCheckNowMillis = System.currentTimeMillis()
        val canAlertNow = SkysplitBackgroundPolicy.shouldRunBackgroundAlertCheck(
            settings = persisted.settings,
            hasActiveCity = activeCity != null,
            canPostNotifications = canPostNotifications(applicationContext),
            nowMillis = alertCheckNowMillis,
            timeZone = TimeZone.getDefault(),
        )
        val shouldFetchForecast = SkysplitBackgroundPolicy.shouldFetchActiveCityForecast(
            shouldCheckAlerts = canAlertNow,
            hasActiveCity = activeCity != null,
            hasPlacedWidgets = hasPlacedWidgets,
        )
        if (shouldFetchForecast && activeCity != null && !isStopped) {
            try {
                // Reuse fresh on-disk forecast cache (< 15 min) only if it has usable enabled models.
                val freshCache = store.readForecastCache(
                    cityId = activeCity.id,
                    maxAgeMillis = AppStore.FRESH_CACHE_AGE_MILLIS,
                    nowMillis = alertCheckNowMillis,
                )
                var attemptedForecastFetch = false
                val forecasts: Map<WeatherModel, ModelForecast> = if (
                    SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                        forecasts = freshCache?.forecasts,
                        enabledModels = persisted.settings.enabledModels,
                    )
                ) {
                    freshCache!!.forecasts.associateBy { it.model }
                } else {
                    attemptedForecastFetch = true
                    client.fetchForecasts(
                        city = activeCity,
                        models = persisted.settings.enabledModels,
                        nowMillis = alertCheckNowMillis,
                        aemetApiKey = aemetApiKey,
                    ).also { fetched ->
                        val hasValid = fetched.values.any { it.error == null && it.points.isNotEmpty() }
                        if (hasValid) {
                            store.writeForecastCache(activeCity.id, fetched.values, alertCheckNowMillis)
                            updatedForecastCache = true
                        }
                    }
                }
                val validForecasts = forecasts.values.filter {
                    it.model in persisted.settings.enabledModels && it.error == null && it.points.isNotEmpty()
                }
                if (SkysplitBackgroundPolicy.shouldRetryAfterEmptyFetch(
                        attemptedFetch = attemptedForecastFetch,
                        validForecastCount = validForecasts.size,
                        runAttemptCount = runAttemptCount,
                    )
                ) {
                    return Result.retry()
                }
                if (validForecasts.isNotEmpty()) {
                    val captured = if (updatedForecastCache) {
                        store.updateAccuracyHistory(activeCity.id) { current ->
                            AccuracyEngine.capture(current, forecasts, alertCheckNowMillis)
                        }
                    } else {
                        store.readAccuracyHistory(activeCity.id)
                    }

                    if (canAlertNow && !isStopped) {
                        val weights = if (persisted.settings.weightConsensusByAccuracy) {
                            val summary = AccuracyEngine.summarize(captured, activeCity.name)
                            AccuracyEngine.modelWeights(summary)
                        } else {
                            emptyMap()
                        }
                        val comparison = ConsensusEngine.compute(
                            city = activeCity,
                            modelForecasts = forecasts,
                            enabledModels = persisted.settings.enabledModels,
                            outdoorPreset = persisted.settings.outdoorPreset,
                            nowMillis = alertCheckNowMillis,
                            modelWeights = weights,
                            customOutdoorThresholds = persisted.settings.customOutdoorThresholds,
                        )

                        val resolvedClock = when (persisted.settings.clockFormat) {
                            ClockFormat.H24 -> ClockFormat.H24
                            ClockFormat.H12 -> ClockFormat.H12
                            ClockFormat.SYSTEM -> if (android.text.format.DateFormat.is24HourFormat(applicationContext)) {
                                ClockFormat.H24
                            } else {
                                ClockFormat.H12
                            }
                        }
                        val officialWarnings = if (persisted.settings.severeWeatherAlertsEnabled && !isStopped) {
                            val freshWarnings = store.readOfficialWarningsCache(
                                cityId = activeCity.id,
                                maxAgeMillis = AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS,
                                nowMillis = alertCheckNowMillis,
                            )
                            if (freshWarnings != null) {
                                freshWarnings.warnings
                            } else {
                                val fetchedWarnings = client.fetchOfficialWarnings(activeCity, alertCheckNowMillis)
                                if (fetchedWarnings != null) {
                                    store.writeOfficialWarningsCache(fetchedWarnings)
                                    fetchedWarnings.warnings
                                } else {
                                    store.readOfficialWarningsCache(activeCity.id, nowMillis = alertCheckNowMillis)?.warnings.orEmpty()
                                }
                            }
                        } else {
                            emptyList()
                        }

                        if (!isStopped) {
                            val chosen = SkysplitAlertEvaluator.evaluate(
                                city = activeCity,
                                comparison = comparison,
                                officialWarnings = officialWarnings,
                                settings = persisted.settings,
                                resolvedClock = resolvedClock,
                                nowMillis = alertCheckNowMillis,
                                locale = Locale.getDefault(),
                            )
                            // Re-read current time & device timezone at delivery so mid-flight timezone changes
                            // or quiet-hours boundaries crossed during network I/O are respected cleanly.
                            val deliveryNowMillis = System.currentTimeMillis()
                            val deliveryTimeZone = TimeZone.getDefault()
                            if (chosen != null && SkysplitBackgroundPolicy.shouldDeliverAlert(
                                    kind = chosen.kind,
                                    settings = persisted.settings,
                                    nowMillis = deliveryNowMillis,
                                    deviceTimeZone = deliveryTimeZone,
                                    advisorySeverity = chosen.advisorySeverity,
                                    isOfficialAdvisory = chosen.isOfficialAdvisory,
                                )
                            ) {
                                val dedupeHistory = readDedupeHistory(applicationContext)
                                val suppressed = AlertDedupeTracker.shouldSuppress(
                                    fingerprint = chosen.fingerprint,
                                    cooldownMillis = chosen.cooldownMillis,
                                    nowMillis = deliveryNowMillis,
                                    history = dedupeHistory,
                                    legacyFingerprint = persisted.lastAlertFingerprint,
                                    legacySentMillis = persisted.lastAlertMillis,
                                )
                                if (!suppressed && postAlertNotification(chosen)) {
                                    val updatedHistory = AlertDedupeTracker.recordSent(
                                        fingerprint = chosen.fingerprint,
                                        nowMillis = deliveryNowMillis,
                                        history = dedupeHistory,
                                    )
                                    writeDedupeHistory(applicationContext, updatedHistory)
                                    store.updateSettings { state ->
                                        state.copy(
                                            lastAlertFingerprint = chosen.fingerprint,
                                            lastAlertMillis = deliveryNowMillis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return if (runAttemptCount < MAX_BACKGROUND_RETRY_ATTEMPTS) Result.retry() else Result.success()
            }
        }

        if (updatedForecastCache) {
            ConsensusWidgetProvider.requestUpdate(applicationContext)
        }
        return Result.success()
    }

    @SuppressLint("MissingPermission")
    private fun postAlertNotification(candidate: AlertCandidate): Boolean {
        if (!canPostNotifications(applicationContext)) return false
        ensureNotificationChannels(applicationContext)

        val notificationId = SkysplitBackgroundPolicy.notificationIdFor(candidate.cityId, candidate.kind)
        val openIntent = buildAlertLaunchIntent(
            context = applicationContext,
            cityId = candidate.cityId,
            kind = candidate.kind,
        )
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val priority = if (candidate.kind == SkysplitAlertKind.SEVERE_WEATHER) {
            NotificationCompat.PRIORITY_HIGH
        } else {
            NotificationCompat.PRIORITY_DEFAULT
        }
        val category = if (candidate.kind == SkysplitAlertKind.SEVERE_WEATHER) {
            NotificationCompat.CATEGORY_ALARM
        } else {
            NotificationCompat.CATEGORY_STATUS
        }

        val notification = NotificationCompat.Builder(applicationContext, candidate.kind.channelId)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(candidate.title)
            .setContentText(candidate.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(candidate.body))
            .setPriority(priority)
            .setCategory(category)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        return try {
            NotificationManagerCompat.from(applicationContext).notify(notificationId, notification)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveActiveCity(
        savedCities: List<City>,
        currentLocationCity: City?,
        activeCityId: String?,
        isUsingCurrentLocation: Boolean,
    ): City? {
        if (isUsingCurrentLocation && currentLocationCity != null) return currentLocationCity
        if (!activeCityId.isNullOrBlank()) {
            savedCities.firstOrNull { it.id == activeCityId }?.let { return it }
        }
        return savedCities.firstOrNull() ?: currentLocationCity
    }

    private fun readDedupeHistory(context: Context): Map<String, Long> {
        val prefs = context.getSharedPreferences(DEDUPE_PREFS_NAME, Context.MODE_PRIVATE)
        return AlertDedupeTracker.decode(prefs.getString(KEY_DEDUPE_ENTRIES, null))
    }

    private fun writeDedupeHistory(context: Context, history: Map<String, Long>) {
        val prefs = context.getSharedPreferences(DEDUPE_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putString(KEY_DEDUPE_ENTRIES, AlertDedupeTracker.encode(history)) }
    }

    companion object {
        const val UNIQUE_WORK_NAME: String = "skysplit_background_sync"
        const val CHANNEL_ID: String = "skysplit_divergence_alerts"
        const val CHANNEL_ID_SEVERE: String = "skysplit_severe_weather_alerts"
        const val CHANNEL_ID_RAIN: String = "skysplit_rain_starting_alerts"

        const val EXTRA_CITY_ID: String = "io.github.brunoalumn.skysplit.extra.CITY_ID"
        const val EXTRA_TARGET_TAB: String = "io.github.brunoalumn.skysplit.extra.TARGET_TAB"
        const val EXTRA_DEEP_LINK_SOURCE: String = "io.github.brunoalumn.skysplit.extra.DEEP_LINK_SOURCE"

        private const val DEDUPE_PREFS_NAME: String = "skysplit_alert_dedupe"
        private const val KEY_DEDUPE_ENTRIES: String = "sent_fingerprints_v1"
        internal const val MAX_BACKGROUND_RETRY_ATTEMPTS: Int = 2

        internal val CHANNEL_SPECS: List<NotificationChannelSpec> = listOf(
            NotificationChannelSpec(
                id = CHANNEL_ID_SEVERE,
                name = "Severe weather alerts",
                description = "Official meteorological warnings and extreme consensus gusts, rain, storms, ice, heat, or cold.",
                importance = NotificationManager.IMPORTANCE_HIGH,
            ),
            NotificationChannelSpec(
                id = CHANNEL_ID_RAIN,
                name = "Rain starting soon",
                description = "Heads-up when precipitation is expected to begin within 2 hours.",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
            ),
            NotificationChannelSpec(
                id = CHANNEL_ID,
                name = "Forecast divergence alerts",
                description = "Notifies when weather models strongly disagree on upcoming rain, temperature, or wind.",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )

        internal fun buildAlertLaunchIntent(
            context: Context,
            cityId: String,
            kind: SkysplitAlertKind,
        ): Intent = Intent(Intent.ACTION_VIEW).apply {
            component = ComponentName(context, MainActivity::class.java)
            setPackage(context.packageName)
            data = SkysplitBackgroundPolicy.alertDeepLinkUri(cityId, kind).toUri()
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CITY_ID, cityId)
            putExtra(EXTRA_TARGET_TAB, kind.targetTab.name)
            putExtra(EXTRA_DEEP_LINK_SOURCE, kind.deepLinkSource)
        }

        internal fun canPostNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }
            return NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

        internal fun ensureNotificationChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                for (spec in CHANNEL_SPECS) {
                    if (manager.getNotificationChannel(spec.id) == null) {
                        val channel = NotificationChannel(spec.id, spec.name, spec.importance).apply {
                            description = spec.description
                        }
                        manager.createNotificationChannel(channel)
                    }
                }
            }
        }
    }
}

/**
 * Schedules or cancels the 6-hour battery-aware WorkManager job.
 */
object SkysplitWorkScheduler {
    internal const val REPEAT_INTERVAL_HOURS: Long = 6L
    internal const val BACKOFF_DELAY_MINUTES: Long = 30L
    internal val WORK_POLICY: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE

    internal fun buildPeriodicWorkRequest(): PeriodicWorkRequest {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        return PeriodicWorkRequestBuilder<SkysplitBackgroundWorker>(
            REPEAT_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
            .build()
    }

    fun scheduleOrCancel(context: Context, shouldRun: Boolean) {
        val workManager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!shouldRun) {
            workManager.cancelUniqueWork(SkysplitBackgroundWorker.UNIQUE_WORK_NAME)
            return
        }

        workManager.enqueueUniquePeriodicWork(
            SkysplitBackgroundWorker.UNIQUE_WORK_NAME,
            WORK_POLICY,
            buildPeriodicWorkRequest(),
        )
    }
}
