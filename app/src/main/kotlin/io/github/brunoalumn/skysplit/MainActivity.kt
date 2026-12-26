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
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.data.DeepLinkParser
import io.github.brunoalumn.skysplit.data.DeepLinkRequest
import io.github.brunoalumn.skysplit.data.SkysplitViewModel
import io.github.brunoalumn.skysplit.ui.shell.SkysplitApp
import io.github.brunoalumn.skysplit.ui.theme.SkysplitTheme
import java.net.URLDecoder
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: SkysplitViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !viewModel.uiState.value.isHydrated }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            consumeDeepLinkIntent(intent)?.let(viewModel::handleDeepLink)
        } else {
            // Strip any stale extras carried over by the platform across config changes.
            clearDeepLinkExtras(intent)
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
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeDeepLinkIntent(intent)?.let(viewModel::handleDeepLink)
    }

    companion object {
        const val EXTRA_CITY_ID: String = "io.github.brunoalumn.skysplit.extra.CITY_ID"
        const val EXTRA_TARGET_TAB: String = "io.github.brunoalumn.skysplit.extra.TARGET_TAB"
        const val EXTRA_DEEP_LINK_SOURCE: String = "io.github.brunoalumn.skysplit.extra.DEEP_LINK_SOURCE"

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
