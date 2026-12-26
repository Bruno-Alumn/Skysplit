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
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.data.DeepLinkParser
import io.github.brunoalumn.skysplit.data.DeepLinkRequest
import io.github.brunoalumn.skysplit.data.SkysplitViewModel
import io.github.brunoalumn.skysplit.ui.shell.SkysplitApp
import io.github.brunoalumn.skysplit.ui.theme.SkysplitTheme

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

        internal fun consumeDeepLinkIntent(intent: Intent?): DeepLinkRequest? {
            if (intent == null) return null
            if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
                clearDeepLinkExtras(intent)
                return null
            }
            val parsed = DeepLinkParser.parse(
                cityId = intent.getStringExtra(EXTRA_CITY_ID),
                targetTab = intent.getStringExtra(EXTRA_TARGET_TAB),
                source = intent.getStringExtra(EXTRA_DEEP_LINK_SOURCE),
            )
            clearDeepLinkExtras(intent)
            return parsed
        }

        private fun clearDeepLinkExtras(intent: Intent?) {
            if (intent == null) return
            intent.removeExtra(EXTRA_CITY_ID)
            intent.removeExtra(EXTRA_TARGET_TAB)
            intent.removeExtra(EXTRA_DEEP_LINK_SOURCE)
        }
    }
}
