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
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Interactive 4×2 home-screen & lock-screen consensus sparkline widget built on pure Android
 * [RemoteViews] and an offscreen [android.graphics.Canvas] bitmap rendered strictly from disk cache.
 *
 * Tapping the subtle `12 h` / `48 h` horizon pill toggles the plotted window per widget instance
 * immediately without waking the network or scheduling background alarms.
 */
class SparklineWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE_HORIZON) {
            val appWidgetId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            )
            if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                val appContext = context.applicationContext
                val manager = runCatching { AppWidgetManager.getInstance(appContext) }.getOrNull()
                val activeIds = manager?.let {
                    runCatching {
                        it.getAppWidgetIds(ComponentName(appContext, SparklineWidgetProvider::class.java))
                    }.getOrNull()
                }
                if (manager != null && activeIds != null && appWidgetId in activeIds) {
                    toggleHorizon(appContext, appWidgetId)
                    updateWidgetsAsync(appContext, manager, intArrayOf(appWidgetId))
                }
            }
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
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        for (id in appWidgetIds) {
            editor.remove(horizonKey(id))
        }
        editor.apply()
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
                val cached = ConsensusWidgetProvider.loadCachedWidgetData(appContext)
                val systemIs24Hour = DateFormat.is24HourFormat(appContext)
                for (appWidgetId in appWidgetIds) {
                    val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                    val horizon = readHorizon(appContext, appWidgetId)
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
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                }
            } catch (_: Exception) {
                // Keep previous widget frame intact on transient I/O errors.
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun buildRemoteViews(
        context: Context,
        appWidgetId: Int,
        model: SparklineWidgetModel,
        themeMode: ThemeMode,
        options: Bundle?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_sparkline)
        val base = model.base

        val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val effectiveWidthDp = if (minWidthDp > 0) minWidthDp else DEFAULT_WIDTH_DP
        val effectiveHeightDp = if (minHeightDp > 0) minHeightDp else DEFAULT_HEIGHT_DP
        val isCompactWidth = minWidthDp in 1 until COMPACT_WIDTH_THRESHOLD_DP
        val fontScale = context.resources.configuration.fontScale.coerceIn(0.85f, 2.5f)
        val fontDampen = if (fontScale > 1.25f) (1.25f / fontScale).coerceAtLeast(0.64f) else 1f

        // Tap anywhere on the card to launch Skysplit cleanly.
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val launchPendingIntent = PendingIntent.getActivity(
            context,
            WIDGET_CLICK_REQUEST_CODE,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        views.setOnClickPendingIntent(R.id.widget_sparkline_root, launchPendingIntent)
        views.setContentDescription(R.id.widget_sparkline_root, model.contentDescription)

        // Header: city + interactive 12 h / 48 h horizon pill
        views.setTextViewText(R.id.widget_sparkline_city, base.cityName)
        if (model.hasSparkline) {
            views.setViewVisibility(R.id.widget_sparkline_horizon, View.VISIBLE)
            views.setTextViewText(R.id.widget_sparkline_horizon, model.horizon.badgeLabel)
            views.setContentDescription(
                R.id.widget_sparkline_horizon,
                context.getString(
                    R.string.widget_sparkline_toggle_cd,
                    model.horizon.spokenLabel,
                    model.horizon.toggled().spokenLabel,
                ),
            )
            val toggleIntent = Intent(context, SparklineWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_HORIZON
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val togglePendingIntent = PendingIntent.getBroadcast(
                context,
                TOGGLE_REQUEST_CODE_BASE + appWidgetId,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_sparkline_horizon, togglePendingIntent)
        } else {
            views.setViewVisibility(R.id.widget_sparkline_horizon, View.GONE)
        }

        // Hero temperature + agreement & rain line (safe under narrow width & 2x font scale)
        views.setTextViewText(R.id.widget_sparkline_temp, base.temperatureText)
        val tempTextSizeSp = (if (isCompactWidth) 25f else 30f) * fontDampen
        views.setTextViewTextSize(R.id.widget_sparkline_temp, TypedValue.COMPLEX_UNIT_SP, tempTextSizeSp)
        views.setTextViewTextSize(R.id.widget_sparkline_badge, TypedValue.COMPLEX_UNIT_SP, 11.5f * fontDampen)
        views.setTextViewTextSize(R.id.widget_sparkline_rain, TypedValue.COMPLEX_UNIT_SP, 11f * fontDampen)

        val dotDrawableRes = when (base.agreementTone) {
            WidgetAgreementTone.HIGH -> R.drawable.widget_dot_high
            WidgetAgreementTone.MEDIUM -> R.drawable.widget_dot_medium
            WidgetAgreementTone.LOW -> R.drawable.widget_dot_low
            WidgetAgreementTone.NEUTRAL -> R.drawable.widget_dot_neutral
        }
        views.setImageViewResource(R.id.widget_sparkline_dot, dotDrawableRes)
        views.setTextViewText(R.id.widget_sparkline_badge, base.badgeText)

        val secondaryLine = when {
            base.isPlaceholder -> base.updatedText
            base.isStale && base.updatedText.isNotBlank() ->
                listOfNotNull(base.rainOutlookText?.takeIf { !isCompactWidth }, "Cached · ${base.updatedText}")
                    .joinToString(" · ")
            else -> base.rainOutlookText
        }
        if (!secondaryLine.isNullOrBlank()) {
            views.setViewVisibility(R.id.widget_sparkline_rain, View.VISIBLE)
            views.setTextViewText(R.id.widget_sparkline_rain, secondaryLine)
        } else {
            views.setViewVisibility(R.id.widget_sparkline_rain, View.GONE)
        }

        // Offscreen Canvas sparkline bitmap
        val isDark = resolveIsDark(context, themeMode)
        val chartWidthDp = (effectiveWidthDp - 28).coerceIn(160, 360)
        val chartHeightDp = (effectiveHeightDp - 78).coerceIn(52, 92)
        val bitmap = if (model.hasSparkline) {
            SparklineBitmapRenderer.render(
                context = context,
                model = model,
                widthDp = chartWidthDp,
                heightDp = chartHeightDp,
                isDark = isDark,
            )
        } else {
            null
        }
        if (bitmap != null) {
            views.setViewVisibility(R.id.widget_sparkline_chart, View.VISIBLE)
            views.setImageViewBitmap(R.id.widget_sparkline_chart, bitmap)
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
        val rainColorRes = if (base.isRainLikely && !base.isStale) R.color.widget_rain else R.color.widget_soft_ink
        if (themeMode == ThemeMode.SYSTEM) {
            views.setInt(R.id.widget_sparkline_root, "setBackgroundResource", R.drawable.widget_bg)
            views.setInt(R.id.widget_sparkline_horizon, "setBackgroundResource", R.drawable.widget_pill_bg)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setColor(R.id.widget_sparkline_rain, "setTextColor", rainColorRes)
            } else {
                views.setTextColor(R.id.widget_sparkline_rain, ContextCompat.getColor(context, rainColorRes))
            }
            return
        }

        val themed = createThemedContext(context, themeMode)
        val bgRes = if (themeMode == ThemeMode.DARK) R.drawable.widget_bg_dark else R.drawable.widget_bg_light
        val pillBgRes = if (themeMode == ThemeMode.DARK) R.drawable.widget_pill_bg_dark else R.drawable.widget_pill_bg_light
        views.setInt(R.id.widget_sparkline_root, "setBackgroundResource", bgRes)
        views.setInt(R.id.widget_sparkline_horizon, "setBackgroundResource", pillBgRes)

        val ink = ContextCompat.getColor(themed, R.color.widget_ink)
        val softInk = ContextCompat.getColor(themed, R.color.widget_soft_ink)
        val rainOrSoft = ContextCompat.getColor(themed, rainColorRes)
        val dotColorRes = when (base.agreementTone) {
            WidgetAgreementTone.HIGH -> R.color.widget_agreement_high
            WidgetAgreementTone.MEDIUM -> R.color.widget_agreement_medium
            WidgetAgreementTone.LOW -> R.color.widget_agreement_low
            WidgetAgreementTone.NEUTRAL -> R.color.widget_agreement_neutral
        }

        views.setTextColor(R.id.widget_sparkline_city, ink)
        views.setTextColor(R.id.widget_sparkline_horizon, ink)
        views.setTextColor(R.id.widget_sparkline_temp, ink)
        views.setTextColor(R.id.widget_sparkline_badge, ink)
        views.setTextColor(R.id.widget_sparkline_rain, rainOrSoft)
        views.setInt(R.id.widget_sparkline_dot, "setColorFilter", ContextCompat.getColor(themed, dotColorRes))
    }

    private fun resolveIsDark(context: Context, themeMode: ThemeMode): Boolean = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> {
            val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mask == Configuration.UI_MODE_NIGHT_YES
        }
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

    private fun readHorizon(context: Context, appWidgetId: Int): WidgetHorizon {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WidgetHorizon.fromStored(prefs.getString(horizonKey(appWidgetId), null))
    }

    private fun toggleHorizon(context: Context, appWidgetId: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = WidgetHorizon.fromStored(prefs.getString(horizonKey(appWidgetId), null)).toggled()
        prefs.edit().putString(horizonKey(appWidgetId), next.name).apply()
    }

    companion object {
        private const val ACTION_TOGGLE_HORIZON = "io.github.brunoalumn.skysplit.widget.TOGGLE_HORIZON"
        private const val PREFS_NAME = "skysplit_sparkline_widgets"
        private const val WIDGET_CLICK_REQUEST_CODE = 28001
        private const val TOGGLE_REQUEST_CODE_BASE = 28100
        private const val COMPACT_WIDTH_THRESHOLD_DP = 210
        private const val DEFAULT_WIDTH_DP = 276
        private const val DEFAULT_HEIGHT_DP = 140

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun horizonKey(appWidgetId: Int): String = "horizon_$appWidgetId"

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
