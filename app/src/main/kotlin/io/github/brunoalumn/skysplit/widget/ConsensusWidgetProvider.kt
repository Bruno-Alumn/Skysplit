package io.github.brunoalumn.skysplit.widget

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
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.model.AppSettings
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.data.location.LocationProvider
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.store.PersistedAppState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Battery-friendly, zero-Glance home-screen consensus widget built on pure Android [RemoteViews].
 *
 * Reads cached forecasts and settings directly from [AppStore] on [Dispatchers.IO] via [goAsync]
 * so the main thread is never blocked and zero extra network requests or alarms are triggered.
 */
class ConsensusWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (isSystemRefreshAction(intent.action)) {
            refreshPlacedWidgetsAsync(context)
            return
        }
        super.onReceive(context, intent)
    }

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

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        if (appWidgetIds.isNotEmpty()) {
            refreshCoordinator.invalidate(appWidgetIds)
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        refreshCoordinator.invalidateAll()
    }

    private fun refreshPlacedWidgetsAsync(context: Context) {
        val appContext = context.applicationContext
        val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return
        val ids = runCatching {
            manager.getAppWidgetIds(ComponentName(appContext, ConsensusWidgetProvider::class.java))
        }.getOrNull() ?: return
        if (ids.isEmpty()) return
        updateWidgetsAsync(appContext, manager, ids)
    }

    private fun updateWidgetsAsync(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        overrideOptions: Bundle? = null,
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val generations = refreshCoordinator.beginBatch(appWidgetIds)
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MILLIS) {
                    val snapshot = loadWidgetSnapshot(appContext)
                    for (appWidgetId in appWidgetIds) {
                        val generation = generations.getValue(appWidgetId)
                        if (!refreshCoordinator.isLatest(appWidgetId, generation)) continue
                        val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                        val views = buildRemoteViews(
                            context = appContext,
                            appWidgetId = appWidgetId,
                            model = snapshot.model,
                            themeMode = snapshot.themeMode,
                            options = options,
                        )
                        refreshCoordinator.commitIfLatest(appWidgetId, generation) {
                            appWidgetManager.updateAppWidget(appWidgetId, views)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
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

    internal fun buildRemoteViews(
        context: Context,
        appWidgetId: Int,
        model: WidgetDisplayModel,
        themeMode: ThemeMode,
        options: Bundle?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_consensus)
        val configuration = context.resources.configuration
        val (effectiveWidthDp, effectiveHeightDp) = WidgetDeepLink.resolveWidgetSizeDp(
            options = options,
            configuration = configuration,
            defaultWidthDp = DEFAULT_WIDTH_DP,
            defaultHeightDp = DEFAULT_HEIGHT_DP,
        )
        val layoutSpec = ConsensusWidgetFormatter.computeLayoutSpec(
            minWidthDp = effectiveWidthDp,
            minHeightDp = effectiveHeightDp,
            fontScale = configuration.fontScale,
            model = model,
        )

        val density = context.resources.displayMetrics.density
        val padHPx = (layoutSpec.paddingHorizontalDp * density).toInt()
        val padVPx = (layoutSpec.paddingVerticalDp * density).toInt()
        views.setViewPadding(R.id.widget_root, padHPx, padVPx, padHPx, padVPx)

        // Tap anywhere on the card to open Skysplit directly on the displayed city.
        val pendingIntent = WidgetDeepLink.buildLaunchPendingIntent(
            context = context,
            appWidgetId = appWidgetId,
            cityId = model.cityId,
            source = WidgetDeepLink.SOURCE_WIDGET_CONSENSUS,
            requestCode = WidgetDeepLink.consensusLaunchRequestCode(appWidgetId),
        )
        views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
        views.setContentDescription(R.id.widget_root, model.contentDescription)

        // Header (dampened under 2x font scale + explicit stale indicator)
        views.setTextViewText(R.id.widget_city, model.cityName)
        views.setTextViewTextSize(R.id.widget_city, TypedValue.COMPLEX_UNIT_SP, layoutSpec.headerTextSizeSp)
        views.setViewVisibility(R.id.widget_updated, if (layoutSpec.showUpdatedInHeader) View.VISIBLE else View.GONE)
        if (layoutSpec.showUpdatedInHeader) {
            views.setTextViewText(
                R.id.widget_updated,
                model.headerUpdatedText(compact = layoutSpec.useCompactStaleBadge),
            )
            views.setTextViewTextSize(R.id.widget_updated, TypedValue.COMPLEX_UNIT_SP, layoutSpec.updatedTextSizeSp)
        }

        val dotDrawableRes = when (model.agreementTone) {
            WidgetAgreementTone.HIGH -> R.drawable.widget_dot_high
            WidgetAgreementTone.MEDIUM -> R.drawable.widget_dot_medium
            WidgetAgreementTone.LOW -> R.drawable.widget_dot_low
            WidgetAgreementTone.NEUTRAL -> R.drawable.widget_dot_neutral
        }

        if (layoutSpec.useStackedCompactHero) {
            views.setViewVisibility(R.id.widget_hero_wide, View.GONE)
            views.setViewVisibility(R.id.widget_hero_compact, View.VISIBLE)

            views.setTextViewText(R.id.widget_compact_temp, model.temperatureText)
            views.setTextViewTextSize(R.id.widget_compact_temp, TypedValue.COMPLEX_UNIT_SP, layoutSpec.tempTextSizeSp)

            val hlText = model.highLowText.orEmpty()
            views.setViewVisibility(R.id.widget_compact_hl, if (hlText.isNotBlank()) View.VISIBLE else View.GONE)
            if (hlText.isNotBlank()) {
                views.setTextViewText(R.id.widget_compact_hl, hlText)
                views.setTextViewTextSize(R.id.widget_compact_hl, TypedValue.COMPLEX_UNIT_SP, layoutSpec.footerTextSizeSp)
            }

            views.setImageViewResource(R.id.widget_compact_agreement_dot, dotDrawableRes)
            views.setTextViewText(R.id.widget_compact_badge_text, model.badgeText)
            views.setTextViewTextSize(R.id.widget_compact_badge_text, TypedValue.COMPLEX_UNIT_SP, layoutSpec.badgeTextSizeSp)

            // Footer shows full-width rain outlook on compact 2x2 cells so it never clips
            val compactFooterLine = model.rainOutlookText.orEmpty()
            val showCompactFooter = layoutSpec.showFooter && compactFooterLine.isNotBlank()
            views.setViewVisibility(R.id.widget_footer, if (showCompactFooter) View.VISIBLE else View.GONE)
            if (showCompactFooter) {
                views.setTextViewText(R.id.widget_high_low, compactFooterLine)
                views.setTextViewTextSize(R.id.widget_high_low, TypedValue.COMPLEX_UNIT_SP, layoutSpec.footerTextSizeSp)
                views.setViewVisibility(R.id.widget_models_count, View.GONE)
            }
        } else {
            views.setViewVisibility(R.id.widget_hero_wide, View.VISIBLE)
            views.setViewVisibility(R.id.widget_hero_compact, View.GONE)

            // Hero temperature & responsive sizing (narrow/2x1 compact vs 4x2 wide + 2x font safety)
            views.setTextViewText(R.id.widget_temp, model.temperatureText)
            views.setTextViewTextSize(R.id.widget_temp, TypedValue.COMPLEX_UNIT_SP, layoutSpec.tempTextSizeSp)

            // Agreement dot & spread/agreement line
            views.setImageViewResource(R.id.widget_agreement_dot, dotDrawableRes)
            views.setTextViewText(R.id.widget_badge_text, model.badgeText)
            views.setTextViewTextSize(R.id.widget_badge_text, TypedValue.COMPLEX_UNIT_SP, layoutSpec.badgeTextSizeSp)

            // Rain outlook (or placeholder subtitle)
            val secondaryLine = if (model.isPlaceholder) model.updatedText else model.rainOutlookText
            if (layoutSpec.showRainOutlook && !secondaryLine.isNullOrBlank()) {
                views.setViewVisibility(R.id.widget_rain_outlook, View.VISIBLE)
                views.setTextViewText(R.id.widget_rain_outlook, secondaryLine)
                views.setTextViewTextSize(R.id.widget_rain_outlook, TypedValue.COMPLEX_UNIT_SP, layoutSpec.badgeTextSizeSp)
            } else {
                views.setViewVisibility(R.id.widget_rain_outlook, View.GONE)
            }

            // Footer: today's high/low and model count (hidden on compact 1-row sizes)
            views.setViewVisibility(R.id.widget_footer, if (layoutSpec.showFooter) View.VISIBLE else View.GONE)
            if (layoutSpec.showFooter) {
                views.setTextViewText(R.id.widget_high_low, model.highLowText.orEmpty())
                views.setTextViewTextSize(R.id.widget_high_low, TypedValue.COMPLEX_UNIT_SP, layoutSpec.footerTextSizeSp)
                views.setViewVisibility(R.id.widget_models_count, if (layoutSpec.showModelCount) View.VISIBLE else View.GONE)
                if (layoutSpec.showModelCount) {
                    views.setTextViewText(R.id.widget_models_count, model.modelCountText.orEmpty())
                    views.setTextViewTextSize(R.id.widget_models_count, TypedValue.COMPLEX_UNIT_SP, layoutSpec.footerTextSizeSp)
                }
            }
        }

        applyThemeStyling(context, views, themeMode, model, layoutSpec.useStackedCompactHero)
        return views
    }

    private fun applyThemeStyling(
        context: Context,
        views: RemoteViews,
        themeMode: ThemeMode,
        model: WidgetDisplayModel,
        useStackedCompactHero: Boolean,
    ) {
        val light = WidgetThemePalettes.LIGHT
        val dark = WidgetThemePalettes.DARK
        val rainColorRes = if (model.isRainLikely && !model.isStale) R.color.widget_rain else R.color.widget_soft_ink

        if (themeMode == ThemeMode.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg)
            views.setColorInt(R.id.widget_city, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_updated, "setTextColor", light.softInk, dark.softInk)
            views.setColorInt(R.id.widget_temp, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_badge_text, "setTextColor", light.ink, dark.ink)
            views.setColor(R.id.widget_rain_outlook, "setTextColor", rainColorRes)
            views.setColorInt(R.id.widget_compact_temp, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_compact_hl, "setTextColor", light.softInk, dark.softInk)
            views.setColorInt(R.id.widget_compact_badge_text, "setTextColor", light.ink, dark.ink)
            if (useStackedCompactHero) {
                views.setColor(R.id.widget_high_low, "setTextColor", rainColorRes)
            } else {
                views.setColorInt(R.id.widget_high_low, "setTextColor", light.softInk, dark.softInk)
            }
            views.setColorInt(R.id.widget_models_count, "setTextColor", light.softInk, dark.softInk)
            views.setColorInt(
                R.id.widget_agreement_dot,
                "setColorFilter",
                light.dotColor(model.agreementTone),
                dark.dotColor(model.agreementTone),
            )
            views.setColorInt(
                R.id.widget_compact_agreement_dot,
                "setColorFilter",
                light.dotColor(model.agreementTone),
                dark.dotColor(model.agreementTone),
            )
            return
        }

        val isDark = when (themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> {
                val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                mask == Configuration.UI_MODE_NIGHT_YES
            }
        }
        val palette = if (isDark) dark else light
        val bgRes = when (themeMode) {
            ThemeMode.SYSTEM -> R.drawable.widget_bg
            ThemeMode.DARK -> R.drawable.widget_bg_dark
            ThemeMode.LIGHT -> R.drawable.widget_bg_light
        }
        val rainOrSoft = if (model.isRainLikely && !model.isStale) palette.rain else palette.softInk

        views.setInt(R.id.widget_root, "setBackgroundResource", bgRes)
        views.setTextColor(R.id.widget_city, palette.ink)
        views.setTextColor(R.id.widget_updated, palette.softInk)
        views.setTextColor(R.id.widget_temp, palette.ink)
        views.setTextColor(R.id.widget_badge_text, palette.ink)
        views.setTextColor(R.id.widget_rain_outlook, rainOrSoft)
        views.setTextColor(R.id.widget_compact_temp, palette.ink)
        views.setTextColor(R.id.widget_compact_hl, palette.softInk)
        views.setTextColor(R.id.widget_compact_badge_text, palette.ink)
        views.setTextColor(R.id.widget_high_low, if (useStackedCompactHero) rainOrSoft else palette.softInk)
        views.setTextColor(R.id.widget_models_count, palette.softInk)
        views.setInt(R.id.widget_agreement_dot, "setColorFilter", palette.dotColor(model.agreementTone))
        views.setInt(R.id.widget_compact_agreement_dot, "setColorFilter", palette.dotColor(model.agreementTone))
    }

    companion object {
        internal const val WIDGET_MAX_CACHE_AGE_MILLIS = 24L * 3_600_000L
        private const val WIDGET_UPDATE_TIMEOUT_MILLIS = 8_000L
        private const val DEFAULT_WIDTH_DP = 250
        private const val DEFAULT_HEIGHT_DP = 110

        internal val SYSTEM_REFRESH_ACTIONS: Set<String> = setOf(
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )

        internal fun isSystemRefreshAction(action: String?): Boolean =
            action != null && action in SYSTEM_REFRESH_ACTIONS

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        internal val refreshCoordinator = WidgetRefreshCoordinator()

        internal data class CachedWidgetData(
            val city: City?,
            val comparison: ComparisonData?,
            val settings: AppSettings,
            val nowMillis: Long,
        )

        internal suspend fun loadCachedWidgetData(context: Context): CachedWidgetData =
            loadCachedWidgetData(store = AppStore(context), nowMillis = System.currentTimeMillis())

        internal suspend fun loadCachedWidgetData(
            store: AppStore,
            nowMillis: Long = System.currentTimeMillis(),
        ): CachedWidgetData {
            val persisted = store.readSettings()
            // What the app shows until a city is chosen.
            val city = resolveActiveCity(persisted) ?: LocationProvider.defaultCityForTimeZone()

            val comparison = if (city != null) {
                val cached = store.readForecastCache(
                    cityId = city.id,
                    maxAgeMillis = WIDGET_MAX_CACHE_AGE_MILLIS,
                    nowMillis = nowMillis,
                )
                val normalizedForecasts = cached?.forecasts?.associate { forecast ->
                    val normalized = if (forecast.fetchedAtMillis <= 0L && cached.fetchedAtMillis > 0L) {
                        forecast.copy(fetchedAtMillis = cached.fetchedAtMillis)
                    } else {
                        forecast
                    }
                    normalized.model to normalized
                }.orEmpty()
                val hasValidEnabled = normalizedForecasts.any { (model, forecast) ->
                    model in persisted.settings.enabledModels &&
                        forecast.error == null &&
                        forecast.points.isNotEmpty()
                }
                if (hasValidEnabled) {
                    val weights = if (persisted.settings.weightConsensusByAccuracy) {
                        val history = store.readAccuracyHistory(city.id)
                        val summary = AccuracyEngine.summarize(
                            history = history,
                            cityName = city.name,
                            nowMillis = nowMillis,
                        )
                        AccuracyEngine.modelWeights(summary)
                    } else {
                        emptyMap()
                    }
                    ConsensusEngine.compute(
                        city = city,
                        modelForecasts = normalizedForecasts,
                        enabledModels = persisted.settings.enabledModels,
                        outdoorPreset = persisted.settings.outdoorPreset,
                        nowMillis = nowMillis,
                        modelWeights = weights,
                        customOutdoorThresholds = persisted.settings.customOutdoorThresholds,
                        refreshedAtMillis = cached?.fetchedAtMillis,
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

        internal fun hasPlacedWidgets(context: Context): Boolean {
            val appContext = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return false
            val consensusIds = runCatching {
                manager.getAppWidgetIds(ComponentName(appContext, ConsensusWidgetProvider::class.java))
            }.getOrNull()
            if (consensusIds != null && consensusIds.isNotEmpty()) return true
            val sparklineIds = runCatching {
                manager.getAppWidgetIds(ComponentName(appContext, SparklineWidgetProvider::class.java))
            }.getOrNull()
            return sparklineIds != null && sparklineIds.isNotEmpty()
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
