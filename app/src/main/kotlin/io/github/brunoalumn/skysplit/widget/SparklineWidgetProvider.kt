package io.github.brunoalumn.skysplit.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.edit
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Interactive 4×2 home-screen & lock-screen consensus sparkline widget built on pure Android
 * [RemoteViews] and an offscreen [android.graphics.Canvas] bitmap rendered strictly from disk cache.
 *
 * Tapping the subtle `12 h` / `48 h` horizon pill toggles the plotted window per widget instance
 * immediately on [Dispatchers.IO] without waking the network or scheduling background alarms.
 */
class SparklineWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE_HORIZON) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            )
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                toggleAndUpdateWidgetAsync(context, appWidgetId)
            }
            return
        }
        if (ConsensusWidgetProvider.isSystemRefreshAction(intent.action)) {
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
        if (appWidgetIds.isEmpty()) return
        refreshCoordinator.invalidate(appWidgetIds)
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MILLIS) {
                    refreshCoordinator.withStateLock {
                        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        prefs.edit(commit = true) {
                            for (id in appWidgetIds) {
                                remove(horizonKey(id))
                            }
                        }
                        runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull()?.let { manager ->
                            pruneOrphanHorizonPrefsLocked(appContext, manager)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
        }
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        refreshCoordinator.invalidateAll()
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MILLIS) {
                    refreshCoordinator.withStateLock {
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun refreshPlacedWidgetsAsync(context: Context) {
        val appContext = context.applicationContext
        val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return
        val ids = runCatching {
            manager.getAppWidgetIds(ComponentName(appContext, SparklineWidgetProvider::class.java))
        }.getOrNull() ?: return
        if (ids.isEmpty()) return
        updateWidgetsAsync(appContext, manager, ids)
    }

    private fun toggleAndUpdateWidgetAsync(context: Context, appWidgetId: Int) {
        val appContext = context.applicationContext
        val generations = refreshCoordinator.beginBatch(intArrayOf(appWidgetId))
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                withTimeoutOrNull(WIDGET_UPDATE_TIMEOUT_MILLIS) {
                    val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull()
                        ?: return@withTimeoutOrNull
                    val toggled = refreshCoordinator.withStateLock {
                        val activeIds = runCatching {
                            manager.getAppWidgetIds(ComponentName(appContext, SparklineWidgetProvider::class.java))
                        }.getOrNull() ?: return@withStateLock false
                        if (appWidgetId !in activeIds) return@withStateLock false
                        toggleHorizonLocked(appContext, appWidgetId)
                        true
                    }
                    if (!toggled) return@withTimeoutOrNull

                    renderAndPushWidgets(
                        appContext = appContext,
                        appWidgetManager = manager,
                        appWidgetIds = intArrayOf(appWidgetId),
                        generations = generations,
                        overrideOptions = null,
                    )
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
                    renderAndPushWidgets(appContext, appWidgetManager, appWidgetIds, generations, overrideOptions)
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

    private suspend fun renderAndPushWidgets(
        appContext: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        generations: Map<Int, Long>,
        overrideOptions: Bundle?,
    ) {
        refreshCoordinator.withStateLock {
            pruneOrphanHorizonPrefsLocked(appContext, appWidgetManager)
        }
        val cached = ConsensusWidgetProvider.loadCachedWidgetData(appContext)
        val systemIs24Hour = DateFormat.is24HourFormat(appContext)
        for (appWidgetId in appWidgetIds) {
            val generation = generations.getValue(appWidgetId)
            if (!refreshCoordinator.isLatest(appWidgetId, generation)) continue
            val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
            val horizon = refreshCoordinator.withStateLock { readHorizonLocked(appContext, appWidgetId) }
            if (!refreshCoordinator.isLatest(appWidgetId, generation)) continue
            val model = SparklineWidgetFormatter.format(
                city = cached.city,
                comparison = cached.comparison,
                settings = cached.settings,
                horizon = horizon,
                nowMillis = cached.nowMillis,
                systemIs24Hour = systemIs24Hour,
            )
            val views = buildRemoteViews(
                context = appContext,
                appWidgetId = appWidgetId,
                model = model,
                themeMode = cached.settings.themeMode,
                options = options,
            )
            refreshCoordinator.commitIfLatest(appWidgetId, generation) {
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }
    }

    internal fun buildRemoteViews(
        context: Context,
        appWidgetId: Int,
        model: SparklineWidgetModel,
        themeMode: ThemeMode,
        options: Bundle?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_sparkline)
        val base = model.base
        val configuration = context.resources.configuration
        val (effectiveWidthDp, effectiveHeightDp) = WidgetDeepLink.resolveWidgetSizeDp(
            options = options,
            configuration = configuration,
            defaultWidthDp = DEFAULT_WIDTH_DP,
            defaultHeightDp = DEFAULT_HEIGHT_DP,
        )
        val layoutSpec = ConsensusWidgetFormatter.computeSparklineLayoutSpec(
            widthDp = effectiveWidthDp,
            heightDp = effectiveHeightDp,
            fontScale = configuration.fontScale,
            model = model,
        )

        val density = context.resources.displayMetrics.density
        val padHPx = (layoutSpec.paddingHorizontalDp * density).toInt()
        val padVPx = (layoutSpec.paddingVerticalDp * density).toInt()
        views.setViewPadding(R.id.widget_sparkline_root, padHPx, padVPx, padHPx, padVPx)

        // Tap anywhere on the card to launch Skysplit directly on the displayed city.
        val launchPendingIntent = WidgetDeepLink.buildLaunchPendingIntent(
            context = context,
            appWidgetId = appWidgetId,
            cityId = base.cityId,
            source = WidgetDeepLink.SOURCE_WIDGET_SPARKLINE,
            requestCode = WidgetDeepLink.sparklineLaunchRequestCode(appWidgetId),
        )
        views.setOnClickPendingIntent(R.id.widget_sparkline_root, launchPendingIntent)
        views.setContentDescription(R.id.widget_sparkline_root, model.contentDescription)

        // Header: city + interactive 12 h / 48 h horizon pill (both font-dampened for 2x scale safety)
        views.setTextViewText(R.id.widget_sparkline_city, base.cityName)
        views.setTextViewTextSize(R.id.widget_sparkline_city, TypedValue.COMPLEX_UNIT_SP, layoutSpec.cityTextSizeSp)
        if (model.hasSparkline) {
            views.setViewVisibility(R.id.widget_sparkline_horizon, View.VISIBLE)
            views.setTextViewText(R.id.widget_sparkline_horizon, model.horizon.badgeLabel)
            views.setTextViewTextSize(
                R.id.widget_sparkline_horizon,
                TypedValue.COMPLEX_UNIT_SP,
                layoutSpec.horizonTextSizeSp,
            )
            views.setContentDescription(
                R.id.widget_sparkline_horizon,
                context.getString(
                    R.string.widget_sparkline_toggle_cd,
                    model.horizon.spokenLabel,
                    model.horizon.toggled().spokenLabel,
                ),
            )
            val togglePendingIntent = WidgetDeepLink.buildSparklineTogglePendingIntent(
                context = context,
                appWidgetId = appWidgetId,
                action = ACTION_TOGGLE_HORIZON,
            )
            views.setOnClickPendingIntent(R.id.widget_sparkline_horizon, togglePendingIntent)
        } else {
            views.setViewVisibility(R.id.widget_sparkline_horizon, View.GONE)
        }

        val dotDrawableRes = when (base.agreementTone) {
            WidgetAgreementTone.HIGH -> R.drawable.widget_dot_high
            WidgetAgreementTone.MEDIUM -> R.drawable.widget_dot_medium
            WidgetAgreementTone.LOW -> R.drawable.widget_dot_low
            WidgetAgreementTone.NEUTRAL -> R.drawable.widget_dot_neutral
        }

        val secondaryLine = when {
            base.isPlaceholder -> base.updatedText
            base.isStale && base.updatedText.isNotBlank() ->
                listOfNotNull(
                    base.rainOutlookText?.takeIf { !layoutSpec.isCompactWidth },
                    "Cached · ${base.updatedText}",
                ).joinToString(" · ")
            base.isStale ->
                listOfNotNull(
                    base.rainOutlookText?.takeIf { !layoutSpec.isCompactWidth },
                    "Cached",
                ).joinToString(" · ")
            else -> base.rainOutlookText
        }

        if (layoutSpec.useStackedCompactHero) {
            views.setViewVisibility(R.id.widget_sparkline_hero_wide, View.GONE)
            views.setViewVisibility(R.id.widget_sparkline_hero_compact, View.VISIBLE)

            views.setTextViewText(R.id.widget_sparkline_compact_temp, base.temperatureText)
            views.setTextViewTextSize(R.id.widget_sparkline_compact_temp, TypedValue.COMPLEX_UNIT_SP, layoutSpec.tempTextSizeSp)

            if (layoutSpec.showRainLine && !secondaryLine.isNullOrBlank()) {
                views.setViewVisibility(R.id.widget_sparkline_compact_rain, View.VISIBLE)
                views.setTextViewText(R.id.widget_sparkline_compact_rain, secondaryLine)
                views.setTextViewTextSize(R.id.widget_sparkline_compact_rain, TypedValue.COMPLEX_UNIT_SP, layoutSpec.rainTextSizeSp)
            } else {
                views.setViewVisibility(R.id.widget_sparkline_compact_rain, View.GONE)
            }

            views.setImageViewResource(R.id.widget_sparkline_compact_dot, dotDrawableRes)
            views.setTextViewText(R.id.widget_sparkline_compact_badge, base.badgeText)
            views.setTextViewTextSize(R.id.widget_sparkline_compact_badge, TypedValue.COMPLEX_UNIT_SP, layoutSpec.badgeTextSizeSp)
        } else {
            views.setViewVisibility(R.id.widget_sparkline_hero_wide, View.VISIBLE)
            views.setViewVisibility(R.id.widget_sparkline_hero_compact, View.GONE)

            // Hero temperature + agreement & rain line (safe under narrow width & 2x font scale)
            views.setTextViewText(R.id.widget_sparkline_temp, base.temperatureText)
            views.setTextViewTextSize(R.id.widget_sparkline_temp, TypedValue.COMPLEX_UNIT_SP, layoutSpec.tempTextSizeSp)
            views.setTextViewTextSize(R.id.widget_sparkline_badge, TypedValue.COMPLEX_UNIT_SP, layoutSpec.badgeTextSizeSp)
            views.setTextViewTextSize(R.id.widget_sparkline_rain, TypedValue.COMPLEX_UNIT_SP, layoutSpec.rainTextSizeSp)

            views.setImageViewResource(R.id.widget_sparkline_dot, dotDrawableRes)
            views.setTextViewText(R.id.widget_sparkline_badge, base.badgeText)

            if (layoutSpec.showRainLine && !secondaryLine.isNullOrBlank()) {
                views.setViewVisibility(R.id.widget_sparkline_rain, View.VISIBLE)
                views.setTextViewText(R.id.widget_sparkline_rain, secondaryLine)
            } else {
                views.setViewVisibility(R.id.widget_sparkline_rain, View.GONE)
            }
        }

        // Offscreen Canvas sparkline bitmap (hidden cleanly when vertical space is too tight).
        // On API 31+ ThemeMode.SYSTEM, bind both light and dark Icons so OS theme switches stay crisp
        // without waiting for an APPWIDGET_UPDATE broadcast, while staying <= 400 KB total for Binder IPC.
        if (layoutSpec.showChart) {
            if (themeMode == ThemeMode.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val lightBitmap = SparklineBitmapRenderer.render(
                    context = context,
                    model = model,
                    widthDp = layoutSpec.chartWidthDp,
                    heightDp = layoutSpec.chartHeightDp,
                    isDark = false,
                    maxBitmapBytes = SparklineBitmapRenderer.MAX_DUAL_BITMAP_BYTES,
                )
                val darkBitmap = if (lightBitmap != null) {
                    SparklineBitmapRenderer.render(
                        context = context,
                        model = model,
                        widthDp = layoutSpec.chartWidthDp,
                        heightDp = layoutSpec.chartHeightDp,
                        isDark = true,
                        maxBitmapBytes = SparklineBitmapRenderer.MAX_DUAL_BITMAP_BYTES,
                    )
                } else {
                    null
                }
                if (lightBitmap != null && darkBitmap != null) {
                    views.setViewVisibility(R.id.widget_sparkline_chart, View.VISIBLE)
                    views.setIcon(
                        R.id.widget_sparkline_chart,
                        "setImageIcon",
                        Icon.createWithBitmap(lightBitmap),
                        Icon.createWithBitmap(darkBitmap),
                    )
                } else {
                    lightBitmap?.recycle()
                    darkBitmap?.recycle()
                    views.setViewVisibility(R.id.widget_sparkline_chart, View.GONE)
                }
            } else {
                val isDark = resolveIsDark(context, themeMode)
                val bitmap = SparklineBitmapRenderer.render(
                    context = context,
                    model = model,
                    widthDp = layoutSpec.chartWidthDp,
                    heightDp = layoutSpec.chartHeightDp,
                    isDark = isDark,
                )
                if (bitmap != null) {
                    views.setViewVisibility(R.id.widget_sparkline_chart, View.VISIBLE)
                    views.setImageViewBitmap(R.id.widget_sparkline_chart, bitmap)
                } else {
                    views.setViewVisibility(R.id.widget_sparkline_chart, View.GONE)
                }
            }
        } else {
            views.setViewVisibility(R.id.widget_sparkline_chart, View.GONE)
        }

        applyThemeStyling(context, views, themeMode, base)
        return views
    }

    private fun applyThemeStyling(
        context: Context,
        views: RemoteViews,
        themeMode: ThemeMode,
        base: WidgetDisplayModel,
    ) {
        val light = WidgetThemePalettes.LIGHT
        val dark = WidgetThemePalettes.DARK
        val rainColorRes = if (base.isRainLikely && !base.isStale) R.color.widget_rain else R.color.widget_soft_ink

        if (themeMode == ThemeMode.SYSTEM && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setInt(R.id.widget_sparkline_root, "setBackgroundResource", R.drawable.widget_bg)
            views.setColorInt(R.id.widget_sparkline_city, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_sparkline_horizon, "setTextColor", light.softInk, dark.softInk)
            views.setColorInt(R.id.widget_sparkline_temp, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_sparkline_badge, "setTextColor", light.ink, dark.ink)
            views.setColor(R.id.widget_sparkline_rain, "setTextColor", rainColorRes)
            views.setColorInt(R.id.widget_sparkline_compact_temp, "setTextColor", light.ink, dark.ink)
            views.setColorInt(R.id.widget_sparkline_compact_badge, "setTextColor", light.ink, dark.ink)
            views.setColor(R.id.widget_sparkline_compact_rain, "setTextColor", rainColorRes)
            views.setColorInt(
                R.id.widget_sparkline_dot,
                "setColorFilter",
                light.dotColor(base.agreementTone),
                dark.dotColor(base.agreementTone),
            )
            views.setColorInt(
                R.id.widget_sparkline_compact_dot,
                "setColorFilter",
                light.dotColor(base.agreementTone),
                dark.dotColor(base.agreementTone),
            )
            return
        }

        val isDark = resolveIsDark(context, themeMode)
        val palette = if (isDark) dark else light
        val bgRes = when (themeMode) {
            ThemeMode.SYSTEM -> R.drawable.widget_bg
            ThemeMode.DARK -> R.drawable.widget_bg_dark
            ThemeMode.LIGHT -> R.drawable.widget_bg_light
        }
        val rainOrSoft = if (base.isRainLikely && !base.isStale) palette.rain else palette.softInk

        views.setInt(R.id.widget_sparkline_root, "setBackgroundResource", bgRes)
        views.setTextColor(R.id.widget_sparkline_city, palette.ink)
        views.setTextColor(R.id.widget_sparkline_horizon, palette.softInk)
        views.setTextColor(R.id.widget_sparkline_temp, palette.ink)
        views.setTextColor(R.id.widget_sparkline_badge, palette.ink)
        views.setTextColor(R.id.widget_sparkline_rain, rainOrSoft)
        views.setTextColor(R.id.widget_sparkline_compact_temp, palette.ink)
        views.setTextColor(R.id.widget_sparkline_compact_badge, palette.ink)
        views.setTextColor(R.id.widget_sparkline_compact_rain, rainOrSoft)
        views.setInt(R.id.widget_sparkline_dot, "setColorFilter", palette.dotColor(base.agreementTone))
        views.setInt(R.id.widget_sparkline_compact_dot, "setColorFilter", palette.dotColor(base.agreementTone))
    }

    private fun resolveIsDark(context: Context, themeMode: ThemeMode): Boolean = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> {
            val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mask == Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun readHorizonLocked(context: Context, appWidgetId: Int): WidgetHorizon {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WidgetHorizon.fromStored(prefs.getString(horizonKey(appWidgetId), null))
    }

    private fun toggleHorizonLocked(context: Context, appWidgetId: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = WidgetHorizon.fromStored(prefs.getString(horizonKey(appWidgetId), null)).toggled()
        prefs.edit(commit = true) { putString(horizonKey(appWidgetId), next.name) }
    }

    private fun pruneOrphanHorizonPrefsLocked(context: Context, appWidgetManager: AppWidgetManager) {
        val activeIds = runCatching {
            appWidgetManager.getAppWidgetIds(ComponentName(context, SparklineWidgetProvider::class.java))
        }.getOrNull()?.toSet() ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val orphans = findOrphanHorizonKeys(prefs.all.keys, activeIds)
        if (orphans.isNotEmpty()) {
            prefs.edit(commit = true) {
                for (key in orphans) {
                    remove(key)
                }
            }
        }
    }

    companion object {
        private const val ACTION_TOGGLE_HORIZON = "io.github.brunoalumn.skysplit.widget.TOGGLE_HORIZON"
        private const val PREFS_NAME = "skysplit_sparkline_widgets"
        private const val HORIZON_KEY_PREFIX = "horizon_"
        private const val WIDGET_UPDATE_TIMEOUT_MILLIS = 8_000L
        private const val DEFAULT_WIDTH_DP = 276
        private const val DEFAULT_HEIGHT_DP = 140

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        internal val refreshCoordinator = WidgetRefreshCoordinator()

        internal fun horizonKey(appWidgetId: Int): String = "$HORIZON_KEY_PREFIX$appWidgetId"

        internal fun findOrphanHorizonKeys(storedKeys: Set<String>, activeWidgetIds: Set<Int>): Set<String> {
            val orphans = LinkedHashSet<String>()
            for (key in storedKeys) {
                if (!key.startsWith(HORIZON_KEY_PREFIX)) continue
                val id = key.removePrefix(HORIZON_KEY_PREFIX).toIntOrNull()
                if (id == null || id !in activeWidgetIds) {
                    orphans.add(key)
                }
            }
            return orphans
        }

        /**
         * Requests an in-place refresh of all active Skysplit sparkline widgets from local cache.
         * No-ops immediately with zero overhead when no sparkline widgets are placed.
         */
        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull() ?: return
            val component = ComponentName(appContext, SparklineWidgetProvider::class.java)
            val ids = runCatching { manager.getAppWidgetIds(component) }.getOrNull() ?: return
            if (ids.isEmpty()) return

            val updateIntent = Intent(appContext, SparklineWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            try {
                appContext.sendBroadcast(updateIntent)
            } catch (_: Exception) {
            }
        }
    }
}
