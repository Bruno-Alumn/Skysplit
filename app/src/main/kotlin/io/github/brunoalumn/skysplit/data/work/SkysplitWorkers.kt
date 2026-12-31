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
import io.github.brunoalumn.skysplit.data.ForecastFetcher
import io.github.brunoalumn.skysplit.data.ForecastSwrMerger
import io.github.brunoalumn.skysplit.data.SwrMergeResult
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
    val severityRank: Int = advisorySeverity?.rank ?: 0,
)

/** Per-condition deduplication record tracking both send time and highest notified severity rank. */
internal data class AlertDedupeEntry(
    val sentAtMillis: Long,
    val severityRank: Int = 0,
)

/**
 * Pure, testable battery-efficiency, freshness, quiet-hours, and delivery policies for [SkysplitBackgroundWorker].
 */
internal object SkysplitBackgroundPolicy {
    const val MAX_OBSERVATION_FETCHES_PER_RUN: Int = 4
    const val NEARBY_OBSERVATION_REUSE_METERS: Double = 2_000.0
    /** Forecasts or cached official warnings >= 3 hours old must NEVER trigger alerts. */
    const val MAX_ALERT_FORECAST_AGE_MILLIS: Long = 3L * 3_600_000L
    const val MAX_ALERT_OFFICIAL_WARNINGS_AGE_MILLIS: Long = 3L * 3_600_000L
    /** Tolerate minor clock jitter (<= 5 min) while rejecting future-poisoned cache timestamps. */
    const val ALERT_FUTURE_SKEW_TOLERANCE_MILLIS: Long = 5L * 60_000L

    /**
     * Overflow-safe freshness check for alert inputs: requires `fetchedAtMillis > 0`,
     * age strictly `< maxAgeMillis`, and not future-skewed beyond [ALERT_FUTURE_SKEW_TOLERANCE_MILLIS].
     */
    fun isTimestampFreshForAlerts(
        fetchedAtMillis: Long,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_ALERT_FORECAST_AGE_MILLIS,
    ): Boolean {
        if (fetchedAtMillis <= 0L || maxAgeMillis <= 0L) return false
        if (nowMillis < 0L && fetchedAtMillis > 0L) return false
        val age = if (nowMillis >= fetchedAtMillis) {
            val diff = nowMillis - fetchedAtMillis
            if (diff < 0L) return false
            diff
        } else {
            val futureSkew = fetchedAtMillis - nowMillis
            if (futureSkew < 0L || futureSkew > ALERT_FUTURE_SKEW_TOLERANCE_MILLIS) return false
            -futureSkew
        }
        return age < maxAgeMillis
    }

    /**
     * Returns true iff [comparison] is fresh enough to produce consensus-based alerts
     * (recent fetch timestamp < 3 h, not future-poisoned, and contains non-past forecast hours).
     */
    fun isComparisonFreshForAlerts(
        comparison: ComparisonData,
        nowMillis: Long,
        maxAgeMillis: Long = MAX_ALERT_FORECAST_AGE_MILLIS,
    ): Boolean {
        if (!isTimestampFreshForAlerts(comparison.lastUpdatedMillis, nowMillis, maxAgeMillis)) {
            return false
        }
        val hourly = comparison.hourly
        if (hourly.isEmpty()) return false
        val lastHour = hourly.last()
        if (lastHour.epochMillis + ForecastAligner.HOUR_MILLIS <= nowMillis) return false
        // Guard against a stale forecast grid whose start hour is >= 3h + 1h in the past despite rewritten metadata.
        val firstEpoch = hourly.first().epochMillis
        if (nowMillis >= firstEpoch) {
            val firstHourAge = nowMillis - firstEpoch
            if (firstHourAge < 0L || firstHourAge >= maxAgeMillis + ForecastAligner.HOUR_MILLIS) return false
        }
        return true
    }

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
     * Returns true when placed home-screen widgets should be refreshed at the end of a background run
     * (either because fresh forecasts were written OR because placed widgets need fresh relative times/weights).
     */
    fun shouldRequestWidgetUpdate(
        updatedForecastCache: Boolean,
        hasPlacedWidgets: Boolean,
    ): Boolean = updatedForecastCache || hasPlacedWidgets

    /**
     * Validates that a fresh on-disk forecast cache actually contains usable data for the user's
     * currently enabled models (never reusing an all-errored, empty, stale-model, or missing-model cache).
     */
    fun hasUsableFreshForecasts(
        forecasts: List<ModelForecast>?,
        enabledModels: Set<WeatherModel>,
        nowMillis: Long? = null,
        maxAgeMillis: Long = AppStore.FRESH_CACHE_AGE_MILLIS,
    ): Boolean {
        if (forecasts.isNullOrEmpty() || enabledModels.isEmpty()) return false
        val byModel = forecasts.associateBy { it.model }
        val hasValidEnabled = enabledModels.any { model ->
            val f = byModel[model]
            f != null &&
                f.error == null &&
                f.points.isNotEmpty() &&
                (nowMillis == null || isTimestampFreshForAlerts(f.fetchedAtMillis, nowMillis, maxAgeMillis))
        }
        if (!hasValidEnabled) return false
        val missingGlobalEnabled = enabledModels.any { model ->
            model != WeatherModel.AEMET && model !in byModel
        }
        return !missingGlobalEnabled
    }

    /**
     * Merges a background forecast fetch against any existing cached baseline via [ForecastSwrMerger]
     * so partial provider failures or captive-portal interceptions never clobber valid cached models.
     */
    fun mergeBackgroundFetch(
        baseline: Map<WeatherModel, ModelForecast>,
        fetched: Map<WeatherModel, ModelForecast>,
        nowMillis: Long,
        aemetApiKey: String = "",
    ): SwrMergeResult = ForecastSwrMerger.merge(
        baseline = baseline,
        fetched = fetched,
        nowMillis = nowMillis,
        knownSecrets = if (aemetApiKey.isNotBlank()) listOf(aemetApiKey.trim()) else emptyList(),
    )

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
        "skysplit://alert/${kind.wireId}/${URLEncoder.encode(cityId, Charsets.UTF_8.name()).replace("+", "%20")}"
}

/**
 * Pure, bounded per-condition cooldown tracker surviving restarts and multiple cities/alert types.
 *
 * Tracks `(sentAtMillis, severityRank)` per condition key so:
 * - Genuine severity escalation (`MODERATE(1) -> SEVERE(2) -> EXTREME(3)`) bypasses lower-severity
 *   cooldown cleanly.
 * - Same-severity repeats and lower-severity downgrades (`EXTREME -> SEVERE/MODERATE`) stay
 *   suppressed inside cooldown.
 * - Distinct cities and distinct alert kinds stay strictly isolated.
 * - Storage is age-pruned (`48 h`) and strictly capped at [MAX_DEDUPE_ENTRIES] (`64`) on both read and write.
 */
internal object AlertDedupeTracker {
    const val MAX_DEDUPE_ENTRIES: Int = 64
    const val MAX_ENTRY_AGE_MILLIS: Long = 48L * 3_600_000L
    private const val CLOCK_SKEW_TOLERANCE_MILLIS: Long = 5L * 60_000L

    fun shouldSuppress(
        fingerprint: String,
        cooldownMillis: Long,
        nowMillis: Long,
        history: Map<String, AlertDedupeEntry>,
        severityRank: Int = 0,
        legacyFingerprint: String? = null,
        legacySentMillis: Long = 0L,
    ): Boolean {
        if (cooldownMillis <= 0L) return false
        val (normalizedKey, parsedRank) = normalizeKeyAndRank(fingerprint)
        val effectiveRank = maxOf(severityRank, parsedRank)

        val recorded = history[normalizedKey]
        if (recorded != null && isSuppressedByRecord(
                sentAtMillis = recorded.sentAtMillis,
                recordedRank = recorded.severityRank,
                candidateRank = effectiveRank,
                cooldownMillis = cooldownMillis,
                nowMillis = nowMillis,
            )
        ) {
            return true
        }
        if (!legacyFingerprint.isNullOrBlank() && legacySentMillis > 0L) {
            val (legacyKey, legacyRank) = normalizeKeyAndRank(legacyFingerprint)
            if (legacyKey == normalizedKey && isSuppressedByRecord(
                    sentAtMillis = legacySentMillis,
                    recordedRank = legacyRank,
                    candidateRank = effectiveRank,
                    cooldownMillis = cooldownMillis,
                    nowMillis = nowMillis,
                )
            ) {
                return true
            }
        }
        return false
    }

    fun recordSent(
        fingerprint: String,
        nowMillis: Long,
        history: Map<String, AlertDedupeEntry>,
        severityRank: Int = 0,
    ): Map<String, AlertDedupeEntry> {
        val (normalizedKey, parsedRank) = normalizeKeyAndRank(fingerprint)
        if (normalizedKey.isBlank()) return prune(history, nowMillis)
        val effectiveRank = maxOf(severityRank, parsedRank).coerceAtLeast(0)
        val pruned = LinkedHashMap(prune(history, nowMillis))
        pruned[normalizedKey] = AlertDedupeEntry(sentAtMillis = nowMillis, severityRank = effectiveRank)
        return capEntries(pruned)
    }

    fun prune(
        history: Map<String, AlertDedupeEntry>,
        nowMillis: Long,
    ): Map<String, AlertDedupeEntry> {
        val kept = LinkedHashMap<String, AlertDedupeEntry>(minOf(history.size, MAX_DEDUPE_ENTRIES))
        for ((rawKey, entry) in history) {
            if (rawKey.isBlank() || entry.sentAtMillis <= 0L) continue
            val age = safeElapsedMillis(nowMillis, entry.sentAtMillis) ?: continue
            if (age !in -CLOCK_SKEW_TOLERANCE_MILLIS..MAX_ENTRY_AGE_MILLIS) continue
            val (key, parsedRank) = normalizeKeyAndRank(rawKey)
            if (key.isBlank()) continue
            val normalizedEntry = AlertDedupeEntry(
                sentAtMillis = entry.sentAtMillis,
                severityRank = maxOf(entry.severityRank, parsedRank).coerceAtLeast(0),
            )
            mergeEntry(kept, key, normalizedEntry)
        }
        return capEntries(kept)
    }

    fun encode(history: Map<String, AlertDedupeEntry>): String =
        history.entries
            .sortedWith(compareByDescending<Map.Entry<String, AlertDedupeEntry>> { it.value.sentAtMillis }.thenByDescending { it.value.severityRank })
            .take(MAX_DEDUPE_ENTRIES)
            .joinToString("\n") { (fp, entry) ->
                val cleanFp = fp.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
                "${entry.sentAtMillis}\t${entry.severityRank.coerceAtLeast(0)}\t$cleanFp"
            }

    fun decode(raw: String?, nowMillis: Long? = null): Map<String, AlertDedupeEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, AlertDedupeEntry>()
        for (line in raw.lineSequence()) {
            val firstTab = line.indexOf('\t')
            if (firstTab <= 0 || firstTab >= line.lastIndex) continue
            val ts = line.substring(0, firstTab).toLongOrNull() ?: continue
            if (ts <= 0L) continue
            val secondTab = line.indexOf('\t', startIndex = firstTab + 1)
            val parsedRankFromCol: Int?
            val rawFp: String
            if (secondTab > firstTab + 1 && secondTab < line.lastIndex) {
                val maybeRank = line.substring(firstTab + 1, secondTab).toIntOrNull()
                if (maybeRank != null && maybeRank >= 0) {
                    parsedRankFromCol = maybeRank
                    rawFp = line.substring(secondTab + 1)
                } else {
                    parsedRankFromCol = null
                    rawFp = line.substring(firstTab + 1)
                }
            } else {
                parsedRankFromCol = null
                rawFp = line.substring(firstTab + 1)
            }
            if (rawFp.isBlank()) continue
            val (key, legacyRank) = normalizeKeyAndRank(rawFp)
            if (key.isBlank()) continue
            val entry = AlertDedupeEntry(
                sentAtMillis = ts,
                severityRank = (parsedRankFromCol ?: legacyRank).coerceAtLeast(0),
            )
            mergeEntry(result, key, entry)
        }
        return if (nowMillis != null) prune(result, nowMillis) else capEntries(result)
    }

    /**
     * Normalizes legacy `"severe|<city>|<id>|<SEVERITY>"` fingerprints into their condition key
     * (`"severe|<city>|<id>"`) plus extracted [WeatherAdvisorySeverity.rank] so upgrades from
     * older versions never duplicate alerts and support clean escalation/de-escalation tracking.
     */
    internal fun normalizeKeyAndRank(rawFingerprint: String): Pair<String, Int> {
        val trimmed = rawFingerprint
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('\t', ' ')
            .trim()
        if (!trimmed.startsWith("severe|")) return trimmed to 0
        val lastPipe = trimmed.lastIndexOf('|')
        if (lastPipe <= "severe|".length) return trimmed to 0
        val suffix = trimmed.substring(lastPipe + 1)
        val severity = WeatherAdvisorySeverity.entries.firstOrNull { it.name.equals(suffix, ignoreCase = true) }
            ?: return trimmed to 0
        return trimmed.substring(0, lastPipe) to severity.rank
    }

    private fun mergeEntry(
        target: MutableMap<String, AlertDedupeEntry>,
        key: String,
        candidate: AlertDedupeEntry,
    ) {
        val existing = target[key]
        if (existing == null ||
            candidate.sentAtMillis > existing.sentAtMillis ||
            (candidate.sentAtMillis == existing.sentAtMillis && candidate.severityRank > existing.severityRank)
        ) {
            target[key] = candidate
        }
    }

    private fun capEntries(entries: Map<String, AlertDedupeEntry>): Map<String, AlertDedupeEntry> {
        if (entries.size <= MAX_DEDUPE_ENTRIES) return entries
        return entries.entries
            .sortedWith(compareByDescending<Map.Entry<String, AlertDedupeEntry>> { it.value.sentAtMillis }.thenByDescending { it.value.severityRank })
            .take(MAX_DEDUPE_ENTRIES)
            .associate { it.key to it.value }
    }

    private fun isSuppressedByRecord(
        sentAtMillis: Long,
        recordedRank: Int,
        candidateRank: Int,
        cooldownMillis: Long,
        nowMillis: Long,
    ): Boolean {
        if (!isWithinCooldown(sentAtMillis, cooldownMillis, nowMillis)) return false
        // Genuine escalation (e.g. MODERATE -> SEVERE -> EXTREME) bypasses lower-severity cooldown.
        if (candidateRank > recordedRank) return false
        return true
    }

    private fun isWithinCooldown(sentAtMillis: Long, cooldownMillis: Long, nowMillis: Long): Boolean {
        val elapsed = safeElapsedMillis(nowMillis, sentAtMillis) ?: return false
        if (elapsed in 0L until cooldownMillis) return true
        // Tolerate minor backward NTP clock adjustments (<= 5 min) without permanently blocking alerts
        // and without signed negation overflow on Long.MIN_VALUE.
        return elapsed in -CLOCK_SKEW_TOLERANCE_MILLIS until 0L
    }

    private fun safeElapsedMillis(nowMillis: Long, sentAtMillis: Long): Long? {
        if (sentAtMillis <= 0L) return null
        val diff = nowMillis - sentAtMillis
        // Detect signed Long overflow across opposite signs.
        if (nowMillis > 0L && sentAtMillis < 0L && diff < 0L) return null
        if (nowMillis < 0L && sentAtMillis > 0L && diff > 0L) return null
        return diff
    }
}

/**
 * Pure, unit- and clock-format-aware evaluator for severe-weather, rain-starting, and divergence
 * background notifications, with strict stale-forecast suppression and non-shadowing candidate ordering.
 */
internal object SkysplitAlertEvaluator {
    private const val EPSILON = 1e-6
    private const val KMH_PER_MS = 3.6

    private data class DivergenceDetection(
        val category: String,
        val peakEpochMillis: Long,
        val message: String,
    )

    /**
     * Evaluates ALL qualifying alert candidates in priority order (`SEVERE_WEATHER` -> `RAIN_STARTING` -> `DIVERGENCE`)
     * so an in-cooldown severe alert never shadows an unsuppressed rain-starting or divergence alert.
     *
     * Stale forecasts (`>= 3 h` old, future-skewed `> 5 min`, or entirely past-dated) never produce
     * consensus severe, rain-starting, or divergence alerts. Stale official warnings caches (`>= 3 h` old)
     * never produce official warning alerts.
     */
    fun evaluateCandidates(
        city: City,
        comparison: ComparisonData,
        officialWarnings: List<WeatherAdvisory>,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        nowMillis: Long,
        locale: Locale = Locale.US,
        officialWarningsFetchedAtMillis: Long? = null,
    ): List<AlertCandidate> {
        if (!settings.divergenceAlertsEnabled) return emptyList()

        val forecastIsFresh = SkysplitBackgroundPolicy.isComparisonFreshForAlerts(comparison, nowMillis)
        val warningsAreFresh = officialWarningsFetchedAtMillis == null ||
            SkysplitBackgroundPolicy.isTimestampFreshForAlerts(
                fetchedAtMillis = officialWarningsFetchedAtMillis,
                nowMillis = nowMillis,
                maxAgeMillis = SkysplitBackgroundPolicy.MAX_ALERT_OFFICIAL_WARNINGS_AGE_MILLIS,
            )

        val candidates = ArrayList<AlertCandidate>(4)

        // 1. Severe weather (highest priority; fresh official warnings can still fire even if models are stale)
        if (settings.severeWeatherAlertsEnabled && (forecastIsFresh || warningsAreFresh)) {
            val advisories = SevereWeatherEngine.evaluate(
                comparison = if (forecastIsFresh) comparison else null,
                officialWarnings = if (warningsAreFresh) officialWarnings else emptyList(),
                nowMillis = nowMillis,
                tempUnit = settings.tempUnit,
                windUnit = settings.windUnit,
                precipUnit = settings.precipUnit,
                clockFormat = resolvedClock,
                locale = locale,
            )
            val seenKeys = HashSet<String>()
            for (advisory in advisories) {
                if (!advisory.isOfficial && advisory.severity.rank < WeatherAdvisorySeverity.SEVERE.rank) continue
                val key = SevereWeatherEngine.conditionDedupeKey(city.id, advisory)
                if (!seenKeys.add(key)) continue
                val badge = if (advisory.isOfficial) advisory.source else advisory.severity.label
                val title = "${city.name} · ${advisory.title}"
                val body = if (advisory.summary.isNotBlank()) "$badge · ${advisory.summary}" else badge
                candidates.add(
                    AlertCandidate(
                        kind = SkysplitAlertKind.SEVERE_WEATHER,
                        cityId = city.id,
                        title = title,
                        body = body,
                        fingerprint = key,
                        advisorySeverity = advisory.severity,
                        isOfficialAdvisory = advisory.isOfficial,
                        severityRank = advisory.severity.rank,
                    ),
                )
            }
        }

        // Forecast-derived alerts (rain starting & divergence) strictly require fresh consensus forecasts.
        if (!forecastIsFresh) return candidates

        // 2. Rain starting within 2 hours (stable hour-bucket fingerprint so mutating countdown never spams)
        if (settings.rainStartingAlertsEnabled) {
            detectRainStartingCandidate(
                city = city,
                comparison = comparison,
                settings = settings,
                resolvedClock = resolvedClock,
                nowMillis = nowMillis,
                locale = locale,
            )?.let(candidates::add)
        }

        // 3. Multi-model divergence (respects tempUnit, windUnit, precipUnit, 12h/24h clock, and skips past hours)
        val divergence = detectDivergence(
            comparison = comparison,
            settings = settings,
            resolvedClock = resolvedClock,
            locale = locale,
            nowMillis = nowMillis,
        )
        if (divergence != null) {
            candidates.add(
                AlertCandidate(
                    kind = SkysplitAlertKind.DIVERGENCE,
                    cityId = city.id,
                    title = "${city.name} · Models diverge",
                    body = divergence.message,
                    fingerprint = "divergence|${city.id}|${divergence.category}",
                    severityRank = 0,
                ),
            )
        }

        return candidates
    }

    /**
     * Convenience wrapper returning the highest-priority alert candidate before cooldown filtering.
     */
    fun evaluate(
        city: City,
        comparison: ComparisonData,
        officialWarnings: List<WeatherAdvisory>,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        nowMillis: Long,
        locale: Locale = Locale.US,
        officialWarningsFetchedAtMillis: Long? = null,
    ): AlertCandidate? = evaluateCandidates(
        city = city,
        comparison = comparison,
        officialWarnings = officialWarnings,
        settings = settings,
        resolvedClock = resolvedClock,
        nowMillis = nowMillis,
        locale = locale,
        officialWarningsFetchedAtMillis = officialWarningsFetchedAtMillis,
    ).firstOrNull()

    /**
     * Picks the highest-priority candidate from [candidates] that passes both quiet-hours/toggle
     * gating in [deviceTimeZone] and per-condition cooldown/escalation deduplication.
     */
    fun selectDeliverableCandidate(
        candidates: List<AlertCandidate>,
        settings: AppSettings,
        nowMillis: Long,
        deviceTimeZone: TimeZone,
        dedupeHistory: Map<String, AlertDedupeEntry>,
        legacyFingerprint: String? = null,
        legacySentMillis: Long = 0L,
        allowExtremeOfficialBypass: Boolean = false,
    ): AlertCandidate? {
        for (candidate in candidates) {
            if (!SkysplitBackgroundPolicy.shouldDeliverAlert(
                    kind = candidate.kind,
                    settings = settings,
                    nowMillis = nowMillis,
                    deviceTimeZone = deviceTimeZone,
                    advisorySeverity = candidate.advisorySeverity,
                    isOfficialAdvisory = candidate.isOfficialAdvisory,
                    allowExtremeOfficialBypass = allowExtremeOfficialBypass,
                )
            ) {
                continue
            }
            val suppressed = AlertDedupeTracker.shouldSuppress(
                fingerprint = candidate.fingerprint,
                cooldownMillis = candidate.cooldownMillis,
                nowMillis = nowMillis,
                history = dedupeHistory,
                severityRank = candidate.severityRank,
                legacyFingerprint = legacyFingerprint,
                legacySentMillis = legacySentMillis,
            )
            if (!suppressed) return candidate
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
        return AlertCandidate(
            kind = SkysplitAlertKind.RAIN_STARTING,
            cityId = city.id,
            title = "${city.name} · Rain starting soon",
            body = parts.joinToString(" · "),
            fingerprint = "rain|${city.id}",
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
        nowMillis: Long? = null,
    ): String? = detectDivergence(comparison, settings, resolvedClock, locale, nowMillis)?.message

    private fun detectDivergence(
        comparison: ComparisonData,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
        nowMillis: Long? = null,
    ): DivergenceDetection? {
        if (comparison.models.size < 2 || comparison.hourly.isEmpty()) return null
        val startIdx = if (nowMillis != null) {
            comparison.hourly.indexOfFirst { it.epochMillis + ForecastAligner.HOUR_MILLIS > nowMillis }
                .takeIf { it >= 0 } ?: return null
        } else {
            0
        }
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
        val lookaheadEnd = minOf(comparison.hourly.size, startIdx + ConsensusEngine.DIVERGENCE_LOOKAHEAD_HOURS)

        detectRainSplit(comparison, startIdx, lookaheadEnd, resolvedRainMm, quietShare, timeZone, settings, resolvedClock, locale)
            ?.let { return it }
        detectGustSplit(comparison, startIdx, lookaheadEnd, gustThresholdMs, quietShare, timeZone, settings, resolvedClock, locale)
            ?.let { return it }
        return detectTemperatureSplit(comparison, startIdx, lookaheadEnd, resolvedTempC, timeZone, settings, resolvedClock, locale)
    }

    private fun detectRainSplit(
        comparison: ComparisonData,
        startIdx: Int,
        lookaheadEnd: Int,
        rainThresholdMm: Double,
        quietShare: Double,
        timeZone: TimeZone,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        val lastStart = lookaheadEnd - ConsensusEngine.DIVERGENCE_RAIN_WINDOW_HOURS
        if (lastStart < startIdx) return null

        var bestPeakMm = -1.0
        var bestDetection: DivergenceDetection? = null

        for (start in startIdx..lastStart) {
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
        startIdx: Int,
        lookaheadEnd: Int,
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

        for (i in startIdx until lookaheadEnd) {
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
        startIdx: Int,
        lookaheadEnd: Int,
        tempThresholdC: Double,
        timeZone: TimeZone,
        settings: AppSettings,
        resolvedClock: ClockFormat,
        locale: Locale,
    ): DivergenceDetection? {
        val calendar = Calendar.getInstance(timeZone)
        var bestSpread = -1.0
        var bestDetection: DivergenceDetection? = null

        for (i in startIdx until lookaheadEnd) {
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
                        client.fetchObservations(city.latitude, city.longitude).also { obs ->
                            if (obs.isNotEmpty()) {
                                fetchedObservations.add(city to obs)
                            }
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
        store.pruneCacheFiles(
            retainedCityIds = retainedCityIds,
            nowMillis = nowMillis,
            protectedCityId = activeCity?.id,
        )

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
                var refreshedAtMillis = freshCache?.fetchedAtMillis
                val forecasts: Map<WeatherModel, ModelForecast> = if (
                    SkysplitBackgroundPolicy.hasUsableFreshForecasts(
                        forecasts = freshCache?.forecasts,
                        enabledModels = persisted.settings.enabledModels,
                        nowMillis = alertCheckNowMillis,
                        maxAgeMillis = AppStore.FRESH_CACHE_AGE_MILLIS,
                    )
                ) {
                    freshCache!!.forecasts.associateBy { it.model }
                } else {
                    attemptedForecastFetch = true
                    val baseline = freshCache ?: store.readForecastCache(
                        cityId = activeCity.id,
                        maxAgeMillis = AppStore.EXTENDED_OFFLINE_CACHE_AGE_MILLIS,
                        nowMillis = alertCheckNowMillis,
                    )
                    refreshedAtMillis = baseline?.fetchedAtMillis
                    val baselineMap = baseline?.forecasts?.associateBy { it.model }.orEmpty()
                    val fetched = client.fetchForecasts(
                        city = activeCity,
                        models = persisted.settings.enabledModels,
                        nowMillis = alertCheckNowMillis,
                        aemetApiKey = aemetApiKey,
                    )
                    val mergeResult = SkysplitBackgroundPolicy.mergeBackgroundFetch(
                        baseline = baselineMap,
                        fetched = ForecastFetcher.withoutOutdatedAemet(
                            response = fetched,
                            requestKey = aemetApiKey,
                            currentKey = store.readSyncSecrets().aemetApiKey,
                        ),
                        nowMillis = alertCheckNowMillis,
                        aemetApiKey = aemetApiKey,
                    )
                    if (mergeResult.refreshedModelCount > 0 || mergeResult.droppedModels.isNotEmpty()) {
                        // Dropping a refused model does not make the others newer.
                        val refreshedAt = baseline?.fetchedAtMillis.takeIf { mergeResult.refreshedModelCount == 0 }
                            ?: mergeResult.cacheTimestampMillis
                        store.writeForecastCache(activeCity.id, mergeResult.mergedForecasts.values, refreshedAt)
                        updatedForecastCache = true
                        refreshedAtMillis = refreshedAt
                    }
                    mergeResult.mergedForecasts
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
                            val summary = AccuracyEngine.summarize(captured, activeCity.name, nowMillis = alertCheckNowMillis)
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
                            refreshedAtMillis = refreshedAtMillis,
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
                        val (officialWarnings, warningsFetchedAtMillis) = if (persisted.settings.severeWeatherAlertsEnabled && !isStopped) {
                            val freshWarnings = store.readOfficialWarningsCache(
                                cityId = activeCity.id,
                                maxAgeMillis = AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS,
                                nowMillis = alertCheckNowMillis,
                            )
                            if (freshWarnings != null) {
                                freshWarnings.warnings to freshWarnings.fetchedAtMillis
                            } else {
                                val fetchedWarnings = client.fetchOfficialWarnings(activeCity, alertCheckNowMillis)
                                if (fetchedWarnings != null) {
                                    store.writeOfficialWarningsCache(fetchedWarnings)
                                    fetchedWarnings.warnings to fetchedWarnings.fetchedAtMillis
                                } else {
                                    // Never fall back to 6h offline warnings cache for alerting: require strictly < 3h old.
                                    val recentWarnings = store.readOfficialWarningsCache(
                                        cityId = activeCity.id,
                                        maxAgeMillis = SkysplitBackgroundPolicy.MAX_ALERT_OFFICIAL_WARNINGS_AGE_MILLIS - 1L,
                                        nowMillis = alertCheckNowMillis,
                                    )
                                    recentWarnings?.warnings.orEmpty() to recentWarnings?.fetchedAtMillis
                                }
                            }
                        } else {
                            emptyList<WeatherAdvisory>() to null
                        }

                        if (!isStopped) {
                            val candidates = SkysplitAlertEvaluator.evaluateCandidates(
                                city = activeCity,
                                comparison = comparison,
                                officialWarnings = officialWarnings,
                                settings = persisted.settings,
                                resolvedClock = resolvedClock,
                                nowMillis = alertCheckNowMillis,
                                locale = Locale.getDefault(),
                                officialWarningsFetchedAtMillis = warningsFetchedAtMillis,
                            )
                            // Re-read current time & device timezone at delivery so mid-flight timezone changes
                            // or quiet-hours boundaries crossed during network I/O are respected cleanly.
                            val deliveryNowMillis = System.currentTimeMillis()
                            val deliveryTimeZone = TimeZone.getDefault()
                            val dedupeHistory = readDedupeHistory(applicationContext, deliveryNowMillis)
                            val chosen = SkysplitAlertEvaluator.selectDeliverableCandidate(
                                candidates = candidates,
                                settings = persisted.settings,
                                nowMillis = deliveryNowMillis,
                                deviceTimeZone = deliveryTimeZone,
                                dedupeHistory = dedupeHistory,
                                legacyFingerprint = persisted.lastAlertFingerprint,
                                legacySentMillis = persisted.lastAlertMillis,
                            )
                            if (chosen != null && postAlertNotification(chosen)) {
                                val updatedHistory = AlertDedupeTracker.recordSent(
                                    fingerprint = chosen.fingerprint,
                                    nowMillis = deliveryNowMillis,
                                    history = dedupeHistory,
                                    severityRank = chosen.severityRank,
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return if (runAttemptCount < MAX_BACKGROUND_RETRY_ATTEMPTS) Result.retry() else Result.success()
            }
        }

        if (SkysplitBackgroundPolicy.shouldRequestWidgetUpdate(updatedForecastCache, hasPlacedWidgets)) {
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

    private fun readDedupeHistory(context: Context, nowMillis: Long): Map<String, AlertDedupeEntry> {
        val prefs = context.getSharedPreferences(DEDUPE_PREFS_NAME, Context.MODE_PRIVATE)
        return AlertDedupeTracker.decode(prefs.getString(KEY_DEDUPE_ENTRIES, null), nowMillis = nowMillis)
    }

    private fun writeDedupeHistory(context: Context, history: Map<String, AlertDedupeEntry>) {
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
