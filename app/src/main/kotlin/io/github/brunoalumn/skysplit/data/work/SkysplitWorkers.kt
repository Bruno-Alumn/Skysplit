package io.github.brunoalumn.skysplit.data.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider
import kotlinx.coroutines.CancellationException
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Pure, testable battery-efficiency policies for [SkysplitBackgroundWorker].
 */
internal object SkysplitBackgroundPolicy {
    const val MAX_OBSERVATION_FETCHES_PER_RUN: Int = 4
    const val NEARBY_OBSERVATION_REUSE_METERS: Double = 2_000.0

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
            ConsensusEngine.isInQuietHours(
                epochMillis = nowMillis,
                startHour = settings.quietHoursStartHour,
                endHour = settings.quietHoursEndHour,
                timeZone = timeZone,
            )
        return !inQuietHours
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
}

/**
 * Battery-respectful periodic background worker (every 6 hours, connected + battery not low):
 * 1. Verifies matured forecast accuracy snapshots against Open-Meteo observed actuals (only calling
 *    network when a city actually has matured pending snapshots).
 * 2. When divergence alerts are enabled, refreshes the active city and posts a notification if
 *    [ConsensusEngine.detectDivergenceAlert] fires and notification permission is granted.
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

        val activeCity = resolveActiveCity(persisted.savedCities, persisted.currentLocationCity, persisted.activeCityId, persisted.isUsingCurrentLocation)
        val trackedCities = buildList {
            if (activeCity != null) add(activeCity)
            for (city in persisted.savedCities) {
                if (none { it.id == city.id }) add(city)
            }
        }

        if (trackedCities.isEmpty() && !persisted.settings.divergenceAlertsEnabled) {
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

        // 2. Background alert check for active city (skipped during quiet hours or when notifications are off).
        var updatedForecastCache = false
        val canAlertNow = SkysplitBackgroundPolicy.shouldRunBackgroundAlertCheck(
            settings = persisted.settings,
            hasActiveCity = activeCity != null,
            canPostNotifications = canPostNotifications(applicationContext),
            nowMillis = nowMillis,
            timeZone = TimeZone.getDefault(),
        )
        if (canAlertNow && activeCity != null && !isStopped) {
            try {
                // Reuse fresh on-disk forecast cache (< 15 min) to avoid redundant network wakeups.
                val freshCache = store.readForecastCache(
                    cityId = activeCity.id,
                    maxAgeMillis = AppStore.FRESH_CACHE_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
                val forecasts: Map<WeatherModel, ModelForecast> = if (freshCache != null && freshCache.forecasts.isNotEmpty()) {
                    freshCache.forecasts.associateBy { it.model }
                } else {
                    client.fetchForecasts(
                        city = activeCity,
                        models = persisted.settings.enabledModels,
                        nowMillis = nowMillis,
                        aemetApiKey = aemetApiKey,
                    ).also { fetched ->
                        val hasValid = fetched.values.any { it.error == null && it.points.isNotEmpty() }
                        if (hasValid) {
                            store.writeForecastCache(activeCity.id, fetched.values, nowMillis)
                            updatedForecastCache = true
                        }
                    }
                }
                val validForecasts = forecasts.values.filter { it.error == null && it.points.isNotEmpty() }
                if (validForecasts.isNotEmpty()) {
                    val captured = if (updatedForecastCache) {
                        store.updateAccuracyHistory(activeCity.id) { current ->
                            AccuracyEngine.capture(current, forecasts, nowMillis)
                        }
                    } else {
                        store.readAccuracyHistory(activeCity.id)
                    }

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
                        nowMillis = nowMillis,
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
                    val officialWarnings = if (persisted.settings.severeWeatherAlertsEnabled) {
                        val freshWarnings = store.readOfficialWarningsCache(
                            cityId = activeCity.id,
                            maxAgeMillis = AppStore.OFFICIAL_WARNINGS_FRESH_AGE_MILLIS,
                            nowMillis = nowMillis,
                        )
                        if (freshWarnings != null) {
                            freshWarnings.warnings
                        } else {
                            val fetchedWarnings = client.fetchOfficialWarnings(activeCity, nowMillis)
                            if (fetchedWarnings != null) {
                                store.writeOfficialWarningsCache(fetchedWarnings)
                                fetchedWarnings.warnings
                            } else {
                                store.readOfficialWarningsCache(activeCity.id, nowMillis = nowMillis)?.warnings.orEmpty()
                            }
                        }
                    } else {
                        emptyList()
                    }
                    val severeAlert = if (persisted.settings.severeWeatherAlertsEnabled) {
                        val advisories = SevereWeatherEngine.evaluate(
                            comparison = comparison,
                            officialWarnings = officialWarnings,
                            nowMillis = nowMillis,
                            tempUnit = persisted.settings.tempUnit,
                            windUnit = persisted.settings.windUnit,
                            precipUnit = persisted.settings.precipUnit,
                            clockFormat = resolvedClock,
                        )
                        SevereWeatherEngine.detectSevereWeatherAlert(
                            cityName = activeCity.name,
                            cityId = activeCity.id,
                            advisories = advisories,
                        )
                    } else {
                        null
                    }
                    val rainAlert = if (persisted.settings.rainStartingAlertsEnabled) {
                        ConsensusEngine.detectRainStartingAlert(
                            comparison = comparison,
                            nowMillis = nowMillis,
                            clockFormat = resolvedClock,
                        )
                    } else {
                        null
                    }
                    val divergenceAlert = ConsensusEngine.detectDivergenceAlert(
                        comparison = comparison,
                        strict = persisted.settings.divergenceStrictMode,
                        rainThresholdMm = persisted.settings.alertRainThresholdMm,
                        tempSpreadThresholdC = persisted.settings.alertTempSpreadC,
                    )

                    data class AlertCandidate(
                        val title: String,
                        val body: String,
                        val fingerprint: String,
                        val cooldownMillis: Long,
                    )

                    val chosen: AlertCandidate? = when {
                        severeAlert != null -> AlertCandidate(
                            title = severeAlert.first,
                            body = severeAlert.second,
                            fingerprint = severeAlert.third,
                            cooldownMillis = SEVERE_ALERT_COOLDOWN_MILLIS,
                        )
                        !rainAlert.isNullOrBlank() -> AlertCandidate(
                            title = "${activeCity.name} · Rain starting soon",
                            body = rainAlert,
                            fingerprint = "${activeCity.id}|${activeCity.name} · Rain starting soon|$rainAlert",
                            cooldownMillis = RAIN_ALERT_COOLDOWN_MILLIS,
                        )
                        !divergenceAlert.isNullOrBlank() -> AlertCandidate(
                            title = "${activeCity.name} · Models diverge",
                            body = divergenceAlert,
                            fingerprint = "${activeCity.id}|${activeCity.name} · Models diverge|$divergenceAlert",
                            cooldownMillis = DIVERGENCE_ALERT_COOLDOWN_MILLIS,
                        )
                        else -> null
                    }
                    if (chosen != null) {
                        val recentlySent = persisted.lastAlertFingerprint == chosen.fingerprint &&
                            (nowMillis - persisted.lastAlertMillis) in 0L until chosen.cooldownMillis
                        if (!recentlySent) {
                            postAlertNotification(chosen.title, chosen.body)
                            store.updateSettings { state ->
                                state.copy(
                                    lastAlertFingerprint = chosen.fingerprint,
                                    lastAlertMillis = nowMillis,
                                )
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
    private fun postAlertNotification(title: String, message: String) {
        if (!canPostNotifications(applicationContext)) return
        ensureNotificationChannel(applicationContext)

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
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

    companion object {
        const val UNIQUE_WORK_NAME: String = "skysplit_background_sync"
        const val CHANNEL_ID: String = "skysplit_divergence_alerts"
        private const val NOTIFICATION_ID: Int = 47835
        private const val SEVERE_ALERT_COOLDOWN_MILLIS: Long = 4L * 3_600_000L
        private const val DIVERGENCE_ALERT_COOLDOWN_MILLIS: Long = 4L * 3_600_000L
        private const val RAIN_ALERT_COOLDOWN_MILLIS: Long = 2L * 3_600_000L
        private const val MAX_BACKGROUND_RETRY_ATTEMPTS: Int = 2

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

        private fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Forecast divergence alerts",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "Notifies when weather models strongly disagree on upcoming rain, temperature, or wind."
                    }
                    manager.createNotificationChannel(channel)
                }
            }
        }
    }
}

/**
 * Schedules or cancels the 6-hour battery-aware WorkManager job.
 */
object SkysplitWorkScheduler {
    private const val REPEAT_INTERVAL_HOURS: Long = 6L

    fun scheduleOrCancel(context: Context, shouldRun: Boolean) {
        val workManager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!shouldRun) {
            workManager.cancelUniqueWork(SkysplitBackgroundWorker.UNIQUE_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<SkysplitBackgroundWorker>(
            REPEAT_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
            .build()

        workManager.enqueueUniquePeriodicWork(
            SkysplitBackgroundWorker.UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private const val BACKOFF_DELAY_MINUTES: Long = 30L
}
