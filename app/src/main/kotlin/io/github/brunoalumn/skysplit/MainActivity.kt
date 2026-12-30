package io.github.brunoalumn.skysplit

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.brunoalumn.skysplit.core.model.MetricKind
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.data.DebugDemoLaunchConfig
import io.github.brunoalumn.skysplit.data.DeepLinkParser
import io.github.brunoalumn.skysplit.data.DeepLinkRequest
import io.github.brunoalumn.skysplit.data.ForegroundFreshness
import io.github.brunoalumn.skysplit.data.SkysplitViewModel
import io.github.brunoalumn.skysplit.ui.shell.SkysplitApp
import io.github.brunoalumn.skysplit.ui.theme.SkysplitTheme
import java.net.URLDecoder
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: SkysplitViewModel by viewModels()
    private var debugDemoAccuracyScrubIndex by mutableStateOf<Int?>(null)
    private var debugDemoExpandPressure by mutableStateOf(false)
    private var debugDemoExpandAdvisories by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !viewModel.uiState.value.isHydrated }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            consumeDeepLinkIntent(intent)?.let(viewModel::handleDeepLink)
            if (BuildConfig.DEBUG) {
                consumeDebugDemoConfig(intent)?.let { config ->
                    debugDemoAccuracyScrubIndex = config.accuracyScrubIndex
                    debugDemoExpandPressure = config.expandPressure
                    debugDemoExpandAdvisories = config.expandAdvisories
                    viewModel.applyDebugDemoConfig(config)
                }
            }
        } else {
            // Strip any stale extras carried over by the platform across config changes.
            clearDeepLinkExtras(intent)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    viewModel.onForegroundTick()
                    delay(ForegroundFreshness.millisToNextHour(System.currentTimeMillis()).coerceAtLeast(1_000L))
                }
            }
        }

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            ReportDrawnWhen { uiState.isHydrated }
            val systemDark = isSystemInDarkTheme()
            val isDark = when (uiState.settings.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            LaunchedEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }

            SkysplitTheme(themeMode = uiState.settings.themeMode) {
                SkysplitApp(
                    state = uiState,
                    actions = viewModel.actions,
                    demoAccuracyScrubIndex = if (BuildConfig.DEBUG) debugDemoAccuracyScrubIndex else null,
                    demoExpandPressure = BuildConfig.DEBUG && debugDemoExpandPressure,
                    demoExpandAdvisories = BuildConfig.DEBUG && debugDemoExpandAdvisories,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeDeepLinkIntent(intent)?.let(viewModel::handleDeepLink)
        if (BuildConfig.DEBUG) {
            consumeDebugDemoConfig(intent)?.let { config ->
                debugDemoAccuracyScrubIndex = config.accuracyScrubIndex
                debugDemoExpandPressure = config.expandPressure
                debugDemoExpandAdvisories = config.expandAdvisories
                viewModel.applyDebugDemoConfig(config)
            }
        }
    }

    companion object {
        const val EXTRA_CITY_ID: String = "io.github.brunoalumn.skysplit.extra.CITY_ID"
        const val EXTRA_TARGET_TAB: String = "io.github.brunoalumn.skysplit.extra.TARGET_TAB"
        const val EXTRA_DEEP_LINK_SOURCE: String = "io.github.brunoalumn.skysplit.extra.DEEP_LINK_SOURCE"

        private const val DEBUG_EXTRA_DEMO_ACCURACY: String = "skysplit_demo_accuracy"
        private const val DEBUG_EXTRA_DEMO_ACCURACY_SCRUB: String = "skysplit_demo_accuracy_scrub"
        private const val DEBUG_EXTRA_DEMO_SCRUB_HOUR: String = "skysplit_demo_scrub_hour"
        private const val DEBUG_EXTRA_DEMO_STRESS_HERO: String = "skysplit_demo_stress_hero"
        private const val DEBUG_EXTRA_DEMO_IMPERIAL: String = "skysplit_demo_imperial"
        private const val DEBUG_EXTRA_DEMO_EXPAND_PRESSURE: String = "skysplit_demo_expand_pressure"
        private const val DEBUG_EXTRA_DEMO_EXPAND_ADVISORIES: String = "skysplit_demo_expand_advisories"
        private const val DEBUG_EXTRA_DEMO_OFFICIAL_ADVISORY: String = "skysplit_demo_official_advisory"
        private const val DEBUG_EXTRA_DEMO_TAILSCALE: String = "skysplit_demo_tailscale"
        private const val DEBUG_EXTRA_DEMO_TAB: String = "skysplit_demo_tab"
        private const val DEBUG_EXTRA_DEMO_METRIC: String = "skysplit_demo_metric"
        private const val DEBUG_EXTRA_DEMO_SHEET: String = "skysplit_demo_sheet"
        private const val DEBUG_EXTRA_DEMO_THEME: String = "skysplit_demo_theme"
        private const val DEBUG_EXTRA_DEMO_CITY: String = "skysplit_demo_city"
        private const val DEBUG_EXTRA_DEMO_AEMET_INVALID: String = "skysplit_demo_aemet_invalid_key"
        private const val DEBUG_EXTRA_DEMO_SHARE_CARDS: String = "skysplit_demo_render_share_card"
        private const val DEBUG_EXTRA_DEMO_WIDGETS: String = "skysplit_demo_render_widgets"
        private const val DEBUG_EXTRA_DEMO_OFFLINE: String = "skysplit_demo_offline"
        private const val DEBUG_EXTRA_DEMO_OFFLINE_CACHED: String = "skysplit_demo_offline_cached"
        private const val DEBUG_EXTRA_DEMO_EMPTY: String = "skysplit_demo_empty"
        private const val DEBUG_EXTRA_DEMO_CITY_QUERY: String = "skysplit_demo_city_query"
        private const val DEBUG_EXTRA_DEMO_STORM_BEARING: String = "skysplit_demo_storm_bearing"

        internal fun consumeDebugDemoConfig(intent: Intent?): DebugDemoLaunchConfig? {
            if (!BuildConfig.DEBUG || intent == null) return null
            val seedAccuracy = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_ACCURACY, false) }.getOrDefault(false)
            val scrubRaw = runCatching { intent.getIntExtra(DEBUG_EXTRA_DEMO_ACCURACY_SCRUB, -1) }.getOrDefault(-1)
            val scrubIndex = scrubRaw.takeIf { it >= 0 }
            val scrubHourRaw = runCatching { intent.getIntExtra(DEBUG_EXTRA_DEMO_SCRUB_HOUR, -1) }.getOrDefault(-1)
            val scrubHourIndex = scrubHourRaw.takeIf { it >= 0 }
            val stressHero = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_STRESS_HERO, false) }.getOrDefault(false)
            val imperialDemo = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_IMPERIAL, false) }.getOrDefault(false)
            val expandPressure = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_EXPAND_PRESSURE, false) }.getOrDefault(false)
            val expandAdvisories = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_EXPAND_ADVISORIES, false) }.getOrDefault(false)
            val seedOfficialAdvisory = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_OFFICIAL_ADVISORY, false) }.getOrDefault(false)
            val seedTailscale = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_TAILSCALE, false) }.getOrDefault(false)
            val tabName = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_TAB) }.getOrNull()
            val targetTab = tabName?.trim()?.uppercase(Locale.ROOT)?.let { raw ->
                SkysplitTab.entries.firstOrNull { it.name == raw }
            }
            val metricName = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_METRIC) }.getOrNull()
            val targetMetric = metricName?.trim()?.uppercase(Locale.ROOT)?.let { raw ->
                MetricKind.entries.firstOrNull { it.name == raw }
            }
            val targetSheet = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_SHEET) }.getOrNull()
            val themeName = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_THEME) }.getOrNull()
            val themeMode = themeName?.trim()?.uppercase(Locale.ROOT)?.let { raw ->
                ThemeMode.entries.firstOrNull { it.name == raw }
            }
            val cityPreset = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_CITY) }.getOrNull()
            val aemetInvalid = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_AEMET_INVALID, false) }.getOrDefault(false)
            val renderShareCards = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_SHARE_CARDS, false) }.getOrDefault(false)
            val renderWidgets = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_WIDGETS, false) }.getOrDefault(false)
            val offlineError = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_OFFLINE, false) }.getOrDefault(false)
            val offlineCached = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_OFFLINE_CACHED, false) }.getOrDefault(false)
            val emptyState = runCatching { intent.getBooleanExtra(DEBUG_EXTRA_DEMO_EMPTY, false) }.getOrDefault(false)
            val cityQuery = runCatching { intent.getStringExtra(DEBUG_EXTRA_DEMO_CITY_QUERY) }.getOrNull()
            val stormBearingRaw = runCatching { intent.getFloatExtra(DEBUG_EXTRA_DEMO_STORM_BEARING, Float.NaN) }.getOrDefault(Float.NaN)
            val stormBearingDeg = stormBearingRaw.takeIf { it.isFinite() }?.toDouble()

            val hasAny = seedAccuracy ||
                scrubIndex != null ||
                scrubHourIndex != null ||
                stressHero ||
                imperialDemo ||
                expandPressure ||
                expandAdvisories ||
                seedOfficialAdvisory ||
                seedTailscale ||
                targetTab != null ||
                targetMetric != null ||
                !targetSheet.isNullOrBlank() ||
                themeMode != null ||
                !cityPreset.isNullOrBlank() ||
                aemetInvalid ||
                renderShareCards ||
                renderWidgets ||
                offlineError ||
                offlineCached ||
                emptyState ||
                !cityQuery.isNullOrBlank() ||
                stormBearingDeg != null
            if (!hasAny) return null
            return DebugDemoLaunchConfig(
                seedAccuracy = seedAccuracy,
                accuracyScrubIndex = scrubIndex,
                scrubHourIndex = scrubHourIndex,
                stressHero = stressHero,
                imperialDemo = imperialDemo,
                expandPressure = expandPressure,
                expandAdvisories = expandAdvisories,
                seedOfficialAdvisory = seedOfficialAdvisory,
                seedTailscale = seedTailscale,
                targetTab = targetTab,
                targetMetric = targetMetric,
                targetSheet = targetSheet,
                themeMode = themeMode,
                cityPreset = cityPreset,
                aemetInvalidKey = aemetInvalid,
                renderShareCards = renderShareCards,
                renderWidgets = renderWidgets,
                offlineError = offlineError,
                offlineCached = offlineCached,
                emptyState = emptyState,
                cityQuery = cityQuery,
                stormBearingDeg = stormBearingDeg,
            )
        }

        internal const val MAX_DEEP_LINK_CITY_ID_LENGTH: Int = 128
        private val ALLOWED_DEEP_LINK_SOURCES: Set<String> = setOf(
            "notif_severe",
            "notif_rain",
            "notif_divergence",
            "widget_consensus",
            "widget_sparkline",
        )
        private val ALERT_KIND_TO_TAB_AND_SOURCE: Map<String, Pair<SkysplitTab, String>> = mapOf(
            "severe" to (SkysplitTab.MODELS to "notif_severe"),
            "rain" to (SkysplitTab.RADAR to "notif_rain"),
            "divergence" to (SkysplitTab.MODELS to "notif_divergence"),
        )

        internal fun consumeDeepLinkIntent(intent: Intent?): DeepLinkRequest? {
            if (intent == null) return null
            if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
                clearDeepLinkExtras(intent)
                return null
            }
            val rawCityId = runCatching { intent.getStringExtra(EXTRA_CITY_ID) }.getOrNull()
            val rawTargetTab = runCatching { intent.getStringExtra(EXTRA_TARGET_TAB) }.getOrNull()
            val rawSource = runCatching { intent.getStringExtra(EXTRA_DEEP_LINK_SOURCE) }.getOrNull()
            val rawDataUri = runCatching { intent.dataString }.getOrNull()
            val parsed = parseValidatedDeepLink(
                rawCityId = rawCityId,
                rawTargetTab = rawTargetTab,
                rawSource = rawSource,
                rawDataUri = rawDataUri,
            )
            clearDeepLinkExtras(intent)
            return parsed
        }

        /**
         * Pure validator for notification & widget deep-link payloads.
         * Rejects untrusted external callers (unknown source, non-`skysplit://` URIs, oversized or
         * control-character/path-traversal city IDs, or mismatched alert URI kinds) while cleanly
         * supporting both explicit extras and validated `skysplit://alert/<kind>/<encodedCityId>` URIs.
         */
        internal fun parseValidatedDeepLink(
            rawCityId: String?,
            rawTargetTab: String?,
            rawSource: String?,
            rawDataUri: String? = null,
        ): DeepLinkRequest? {
            val trimmedSource = rawSource?.trim()?.takeIf { it.isNotEmpty() }
            if (trimmedSource != null && trimmedSource !in ALLOWED_DEEP_LINK_SOURCES) {
                return null
            }

            var uriCityId: String? = null
            var uriTargetTab: SkysplitTab? = null
            var uriSource: String? = null

            val cleanUri = rawDataUri?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanUri != null) {
                if (!cleanUri.startsWith("skysplit://", ignoreCase = true)) {
                    return null
                }
                val rest = cleanUri.substring("skysplit://".length)
                val pathOnly = rest.substringBefore('?').substringBefore('#')
                val segments = pathOnly.split('/').filter { it.isNotEmpty() }
                if (segments.size < 3) return null
                when (segments[0].lowercase(Locale.ROOT)) {
                    "alert" -> {
                        if (segments.size != 3) return null
                        val kindInfo = ALERT_KIND_TO_TAB_AND_SOURCE[segments[1].lowercase(Locale.ROOT)] ?: return null
                        val decodedCity = runCatching {
                            URLDecoder.decode(segments[2].replace("+", "%2B"), Charsets.UTF_8.name())
                        }.getOrNull() ?: return null
                        uriCityId = sanitizeDeepLinkCityId(decodedCity) ?: return null
                        uriTargetTab = kindInfo.first
                        uriSource = kindInfo.second
                    }
                    "widget" -> {
                        val widgetSource = segments[1].trim()
                        if (widgetSource != "widget_consensus" && widgetSource != "widget_sparkline") return null
                        if (segments.size != 3 || segments[2].toIntOrNull() == null) return null
                        uriSource = widgetSource
                    }
                    else -> return null
                }
            }

            val resolvedSource = when {
                trimmedSource != null && uriSource != null -> if (trimmedSource == uriSource) trimmedSource else return null
                trimmedSource != null -> trimmedSource
                uriSource != null -> uriSource
                else -> return null
            }

            val sanitizedExtraCity = if (rawCityId != null) {
                val trimmed = rawCityId.trim()
                if (trimmed.isEmpty()) null else sanitizeDeepLinkCityId(trimmed) ?: return null
            } else {
                null
            }
            val resolvedCityId = sanitizedExtraCity ?: uriCityId
            val resolvedTabName = rawTargetTab?.trim()?.takeIf { it.isNotEmpty() } ?: uriTargetTab?.name

            return DeepLinkParser.parse(
                cityId = resolvedCityId,
                targetTab = resolvedTabName,
                source = resolvedSource,
            )
        }

        private fun sanitizeDeepLinkCityId(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_DEEP_LINK_CITY_ID_LENGTH) return null
            if (trimmed.any { Character.isISOControl(it) }) return null
            if (trimmed.contains("..") || trimmed.contains('/') || trimmed.contains('\\')) return null
            return trimmed
        }

        private fun clearDeepLinkExtras(intent: Intent?) {
            if (intent == null) return
            try {
                intent.removeExtra(EXTRA_CITY_ID)
                intent.removeExtra(EXTRA_TARGET_TAB)
                intent.removeExtra(EXTRA_DEEP_LINK_SOURCE)
                if (intent.data?.scheme.equals("skysplit", ignoreCase = true)) {
                    intent.data = null
                }
            } catch (_: Exception) {
            }
        }
    }
}
