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
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.data.network.AemetClient
import io.github.brunoalumn.skysplit.data.network.ForecastClient
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.widget.ConsensusWidgetProvider
import kotlinx.coroutines.CancellationException
import java.util.TimeZone
import java.util.concurrent.TimeUnit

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

        // 1. Verify matured accuracy snapshots only for cities that actually have matured entries.
        for (city in trackedCities) {
            try {
                val history = store.readAccuracyHistory(city.id)
                val matured = AccuracyEngine.maturedPending(history, nowMillis)
                if (matured.isNotEmpty()) {
                    val observations = client.fetchObservations(city.latitude, city.longitude)
                    val updated = AccuracyEngine.verify(history, observations, nowMillis)
                    store.writeAccuracyHistory(updated)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Skip failing city silently; next periodic run will retry.
            }
        }
        store.pruneOldAccuracyFiles(nowMillis)

        // 2. Divergence alert check for active city.
        if (persisted.settings.divergenceAlertsEnabled && activeCity != null) {
            try {
                val forecasts = client.fetchForecasts(
                    city = activeCity,
                    models = persisted.settings.enabledModels,
                    nowMillis = nowMillis,
                    aemetApiKey = aemetApiKey,
                )
                val validForecasts = forecasts.values.filter { it.error == null && it.points.isNotEmpty() }
                if (validForecasts.isNotEmpty()) {
                    store.writeForecastCache(activeCity.id, forecasts.values, nowMillis)

                    // Also capture fresh accuracy snapshots from the background fetch.
                    val existingHistory = store.readAccuracyHistory(activeCity.id)
                    val captured = AccuracyEngine.capture(existingHistory, forecasts, nowMillis)
                    if (captured != existingHistory) {
                        store.writeAccuracyHistory(captured)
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
                    )

                    val inQuietHours = persisted.settings.quietHoursEnabled &&
                        ConsensusEngine.isInQuietHours(
                            epochMillis = nowMillis,
                            startHour = persisted.settings.quietHoursStartHour,
                            endHour = persisted.settings.quietHoursEndHour,
                            timeZone = TimeZone.getDefault(),
                        )
                    if (!inQuietHours) {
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
                            val fetchedWarnings = client.fetchOfficialWarnings(activeCity, nowMillis)
                            if (fetchedWarnings != null) {
                                store.writeOfficialWarningsCache(fetchedWarnings)
                                fetchedWarnings.warnings
                            } else {
                                store.readOfficialWarningsCache(activeCity.id, nowMillis = nowMillis)?.warnings.orEmpty()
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
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                return if (runAttemptCount < MAX_BACKGROUND_RETRY_ATTEMPTS) Result.retry() else Result.success()
            }
        }

        ConsensusWidgetProvider.requestUpdate(applicationContext)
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
            .build()

        workManager.enqueueUniquePeriodicWork(
            SkysplitBackgroundWorker.UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
