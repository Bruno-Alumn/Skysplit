package io.github.brunoalumn.skysplit.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Battery-friendly, zero-Glance home-screen consensus widget built on pure Android [RemoteViews].
 *
 * Reads cached forecasts and settings directly from [AppStore] on [Dispatchers.IO] via [goAsync]
 * so the main thread is never blocked and zero extra network requests or alarms are triggered.
 */
class ConsensusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        updateWidgetsAsync(context, appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        updateWidgetsAsync(context, appWidgetManager, intArrayOf(appWidgetId), overrideOptions = newOptions)
    }

    private fun updateWidgetsAsync(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        overrideOptions: Bundle? = null,
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                val snapshot = loadWidgetSnapshot(appContext)
                for (appWidgetId in appWidgetIds) {
                    val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                    val views = buildRemoteViews(appContext, snapshot.model, snapshot.themeMode, options)
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                }
            } catch (_: Exception) {
                // Keep previous widget frame intact on transient I/O errors.
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private data class WidgetSnapshot(
        val model: WidgetDisplayModel,
        val themeMode: ThemeMode,
    )

    private suspend fun loadWidgetSnapshot(context: Context): WidgetSnapshot {
        val cached = loadCachedWidgetData(context)
        val displayModel = ConsensusWidgetFormatter.format(
            city = cached.city,
            comparison = cached.comparison,
            settings = cached.settings,
            nowMillis = cached.nowMillis,
        )
        return WidgetSnapshot(model = displayModel, themeMode = cached.settings.themeMode)
    }

    private fun buildRemoteViews(
        context: Context,
        model: WidgetDisplayModel,
        themeMode: ThemeMode,
        options: Bundle?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_consensus)

        val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val isCompactHeight = minHeightDp in 1 until COMPACT_HEIGHT_THRESHOLD_DP
        val isCompactWidth = minWidthDp in 1 until COMPACT_WIDTH_THRESHOLD_DP

        // Click anywhere on the card to open Skysplit cleanly.
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            WIDGET_CLICK_REQUEST_CODE,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
        views.setContentDescription(R.id.widget_root, model.contentDescription)

        // Header
        views.setTextViewText(R.id.widget_city, model.cityName)
        val showUpdated = !isCompactWidth && model.updatedText.isNotBlank() && !model.isPlaceholder
        views.setViewVisibility(R.id.widget_updated, if (showUpdated) View.VISIBLE else View.GONE)
        if (showUpdated) {
            views.setTextViewText(R.id.widget_updated, model.updatedText)
        }

        // Hero temperature & responsive sizing (2x1 compact vs 4x2 wide)
        views.setTextViewText(R.id.widget_temp, model.temperatureText)
        val tempTextSizeSp = if (isCompactHeight || isCompactWidth) 28f else 36f
        views.setTextViewTextSize(R.id.widget_temp, TypedValue.COMPLEX_UNIT_SP, tempTextSizeSp)

        // Agreement dot & spread/agreement line
        val dotDrawableRes = when (model.agreementTone) {
            WidgetAgreementTone.HIGH -> R.drawable.widget_dot_high
            WidgetAgreementTone.MEDIUM -> R.drawable.widget_dot_medium
            WidgetAgreementTone.LOW -> R.drawable.widget_dot_low
            WidgetAgreementTone.NEUTRAL -> R.drawable.widget_dot_neutral
        }
        views.setImageViewResource(R.id.widget_agreement_dot, dotDrawableRes)
        views.setTextViewText(R.id.widget_badge_text, model.badgeText)

        // Rain outlook (or placeholder subtitle)
        val secondaryLine = if (model.isPlaceholder) model.updatedText else model.rainOutlookText
        if (!secondaryLine.isNullOrBlank()) {
            views.setViewVisibility(R.id.widget_rain_outlook, View.VISIBLE)
            views.setTextViewText(R.id.widget_rain_outlook, secondaryLine)
        } else {
            views.setViewVisibility(R.id.widget_rain_outlook, View.GONE)
        }

        // Footer: today's high/low and model count (hidden on compact 1-row sizes)
        val showFooter = !isCompactHeight && !model.isPlaceholder &&
            (!model.highLowText.isNullOrBlank() || !model.modelCountText.isNullOrBlank())
        views.setViewVisibility(R.id.widget_footer, if (showFooter) View.VISIBLE else View.GONE)
        if (showFooter) {
            views.setTextViewText(R.id.widget_high_low, model.highLowText.orEmpty())
            val showCount = !isCompactWidth && !model.modelCountText.isNullOrBlank()
            views.setViewVisibility(R.id.widget_models_count, if (showCount) View.VISIBLE else View.GONE)
            if (showCount) {
                views.setTextViewText(R.id.widget_models_count, model.modelCountText.orEmpty())
            }
        }

        applyThemeStyling(context, views, themeMode, model)
        return views
    }

    private fun applyThemeStyling(
        context: Context,
        views: RemoteViews,
        themeMode: ThemeMode,
        model: WidgetDisplayModel,
    ) {
        val rainColorRes = if (model.isRainLikely) R.color.widget_rain else R.color.widget_soft_ink
        if (themeMode == ThemeMode.SYSTEM) {
            views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setColor(R.id.widget_rain_outlook, "setTextColor", rainColorRes)
            } else {
                views.setTextColor(R.id.widget_rain_outlook, ContextCompat.getColor(context, rainColorRes))
            }
            return
        }

        val themed = createThemedContext(context, themeMode)
        val bgRes = if (themeMode == ThemeMode.DARK) R.drawable.widget_bg_dark else R.drawable.widget_bg_light
        views.setInt(R.id.widget_root, "setBackgroundResource", bgRes)

        val ink = ContextCompat.getColor(themed, R.color.widget_ink)
        val softInk = ContextCompat.getColor(themed, R.color.widget_soft_ink)
        val rainOrSoft = ContextCompat.getColor(themed, rainColorRes)
        val dotColorRes = when (model.agreementTone) {
            WidgetAgreementTone.HIGH -> R.color.widget_agreement_high
            WidgetAgreementTone.MEDIUM -> R.color.widget_agreement_medium
            WidgetAgreementTone.LOW -> R.color.widget_agreement_low
            WidgetAgreementTone.NEUTRAL -> R.color.widget_agreement_neutral
        }

        views.setTextColor(R.id.widget_city, ink)
        views.setTextColor(R.id.widget_updated, softInk)
        views.setTextColor(R.id.widget_temp, ink)
        views.setTextColor(R.id.widget_badge_text, ink)
        views.setTextColor(R.id.widget_rain_outlook, rainOrSoft)
        views.setTextColor(R.id.widget_high_low, softInk)
        views.setTextColor(R.id.widget_models_count, softInk)
        views.setInt(R.id.widget_agreement_dot, "setColorFilter", ContextCompat.getColor(themed, dotColorRes))
    }

    private fun createThemedContext(context: Context, themeMode: ThemeMode): Context {
        val nightMask = when (themeMode) {
            ThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
            ThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            ThemeMode.SYSTEM -> return context
        }
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMask
        }
        return context.createConfigurationContext(config)
    }

    companion object {
        private const val WIDGET_CLICK_REQUEST_CODE = 21001
        private const val WIDGET_MAX_CACHE_AGE_MILLIS = 24L * 3_600_000L
        private const val COMPACT_WIDTH_THRESHOLD_DP = 190
        private const val COMPACT_HEIGHT_THRESHOLD_DP = 95

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal data class CachedWidgetData(
            val city: City?,
            val comparison: ComparisonData?,
            val settings: AppSettings,
            val nowMillis: Long,
        )

        internal suspend fun loadCachedWidgetData(context: Context): CachedWidgetData {
            val store = AppStore(context)
            val persisted = store.readSettings()
            val nowMillis = System.currentTimeMillis()
            val city = resolveActiveCity(persisted)

            val comparison = if (city != null) {
                val cached = store.readForecastCache(
                    cityId = city.id,
                    maxAgeMillis = WIDGET_MAX_CACHE_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
                val forecastMap = cached?.forecasts?.associateBy { it.model }.orEmpty()
                if (forecastMap.isNotEmpty()) {
                    val weights = if (persisted.settings.weightConsensusByAccuracy) {
                        val history = store.readAccuracyHistory(city.id)
                        val summary = AccuracyEngine.summarize(history = history, cityName = city.name)
                        AccuracyEngine.modelWeights(summary)
                    } else {
                        emptyMap()
                    }
                    ConsensusEngine.compute(
                        city = city,
                        modelForecasts = forecastMap,
                        enabledModels = persisted.settings.enabledModels,
                        outdoorPreset = persisted.settings.outdoorPreset,
                        nowMillis = nowMillis,
                        modelWeights = weights,
                    )
                } else {
                    null
                }
            } else {
                null
            }
            return CachedWidgetData(
                city = city,
                comparison = comparison,
                settings = persisted.settings,
                nowMillis = nowMillis,
            )
        }

        internal fun resolveActiveCity(persisted: PersistedAppState): City? {
            if (persisted.isUsingCurrentLocation && persisted.currentLocationCity != null) {
                return persisted.currentLocationCity
            }
            val activeId = persisted.activeCityId
            if (!activeId.isNullOrBlank()) {
                persisted.savedCities.firstOrNull { it.id == activeId }?.let { return it }
            }
            return persisted.savedCities.firstOrNull() ?: persisted.currentLocationCity
        }

        /**
         * Requests an in-place refresh of all active Skysplit home-screen & lock-screen widgets from local cache.
         * No-ops immediately with zero overhead when no widgets are placed.
         */
        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return
            val component = ComponentName(appContext, ConsensusWidgetProvider::class.java)
            val ids = runCatching { manager.getAppWidgetIds(component) }.getOrNull() ?: IntArray(0)
            if (ids.isNotEmpty()) {
                val updateIntent = Intent(appContext, ConsensusWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                try {
                    appContext.sendBroadcast(updateIntent)
                } catch (_: Exception) {
                }
            }
            SparklineWidgetProvider.requestUpdate(appContext)
        }
    }
}
