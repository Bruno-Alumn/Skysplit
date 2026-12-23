package io.github.brunoalumn.skysplit.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.ui.accuracy.AccuracyTab
import io.github.brunoalumn.skysplit.ui.glass.GlassNavBar
import io.github.brunoalumn.skysplit.ui.glass.LocalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.captureGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.rememberOptionalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.models.ModelsTab
import io.github.brunoalumn.skysplit.ui.radar.RadarTab
import io.github.brunoalumn.skysplit.ui.sheets.CitySheet
import io.github.brunoalumn.skysplit.ui.sheets.ModelsSheet
import io.github.brunoalumn.skysplit.ui.sheets.SettingsSheet
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

@Composable
fun SkysplitApp(
    state: SkysplitUiState,
    actions: SkysplitActions,
    isTabletop: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val backdrop = rememberOptionalGlassBackdrop()

    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(colors.paper),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureGlassBackdrop(backdrop),
            ) {
                when (state.activeTab) {
                    SkysplitTab.MODELS -> ModelsTab(state = state, actions = actions)
                    SkysplitTab.RADAR -> RadarTab(state = state, actions = actions, isTabletop = isTabletop)
                    SkysplitTab.ACCURACY -> AccuracyTab(state = state, actions = actions)
                }
            }

            GlassNavBar(
                selectedTab = state.activeTab,
                onSelectTab = actions::selectTab,
                backdrop = backdrop,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth(),
            )
        }

        when (state.activeSheet) {
            ActiveSheet.NONE -> Unit
            ActiveSheet.CITY -> CitySheet(state = state, actions = actions, onDismiss = actions::dismissSheet)
            ActiveSheet.MODELS -> ModelsSheet(state = state, actions = actions, onDismiss = actions::dismissSheet)
            ActiveSheet.SETTINGS -> SettingsSheet(state = state, actions = actions, onDismiss = actions::dismissSheet)
        }
    }
}
