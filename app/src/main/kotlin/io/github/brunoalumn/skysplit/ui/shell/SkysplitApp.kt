package io.github.brunoalumn.skysplit.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.ui.accuracy.AccuracyTab
import io.github.brunoalumn.skysplit.ui.glass.GlassNavBar
import io.github.brunoalumn.skysplit.ui.glass.GlassRail
import io.github.brunoalumn.skysplit.ui.glass.LocalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.captureGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.rememberOptionalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.models.ChevronDownGlyph
import io.github.brunoalumn.skysplit.ui.models.LocationPinGlyph
import io.github.brunoalumn.skysplit.ui.models.ModelsTab
import io.github.brunoalumn.skysplit.ui.models.RefreshGlyph
import io.github.brunoalumn.skysplit.ui.models.SettingsGearGlyph
import io.github.brunoalumn.skysplit.ui.radar.RadarTab
import io.github.brunoalumn.skysplit.ui.sheets.CitySheet
import io.github.brunoalumn.skysplit.ui.sheets.ModelsSheet
import io.github.brunoalumn.skysplit.ui.sheets.SettingsSheet
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

@Composable
fun SkysplitApp(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
    isTabletop: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val backdrop = rememberOptionalGlassBackdrop()

    val canHandleBack = state.activeSheet != ActiveSheet.NONE ||
        (state.activeTab == SkysplitTab.MODELS && (state.selectedHourIndex != null || state.selectedDayIndex != 0)) ||
        state.activeTab != SkysplitTab.MODELS

    BackHandler(enabled = canHandleBack) {
        when {
            state.activeSheet != ActiveSheet.NONE -> actions.dismissSheet()
            state.activeTab == SkysplitTab.MODELS && state.selectedHourIndex != null -> actions.selectHour(null)
            state.activeTab == SkysplitTab.MODELS && state.selectedDayIndex != 0 -> actions.selectDay(0)
            state.activeTab != SkysplitTab.MODELS -> actions.selectTab(SkysplitTab.MODELS)
        }
    }

    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(colors.paper),
        ) {
            val postureState = rememberFoldPosture(
                windowWidthDp = maxWidth,
                windowHeightDp = maxHeight,
                forceTabletop = isTabletop,
            )
            val showTopBar = state.activeTab != SkysplitTab.RADAR
            val sideRailInset = if (postureState.usesSideRail) 78.dp else 0.dp

            // Main content layer captured into the Liquid Glass backdrop on API 31+
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .captureGlassBackdrop(backdrop),
            ) {
                if (showTopBar) {
                    SkysplitTopBar(
                        state = state,
                        onOpenCities = { actions.openSheet(ActiveSheet.CITY) },
                        onRefresh = actions::refresh,
                        onOpenSettings = { actions.openSheet(ActiveSheet.SETTINGS) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = sideRailInset),
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when (state.activeTab) {
                        SkysplitTab.MODELS -> ModelsTab(
                            state = state,
                            actions = actions,
                            posture = postureState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = sideRailInset),
                        )
                        SkysplitTab.RADAR -> RadarTab(
                            state = state,
                            actions = actions,
                            isTabletop = postureState.isTabletop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        SkysplitTab.ACCURACY -> AccuracyTab(
                            state = state,
                            actions = actions,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = sideRailInset),
                        )
                    }
                }
            }

            // Floating Liquid Glass navigation chrome
            if (postureState.usesSideRail) {
                GlassRail(
                    selectedTab = state.activeTab,
                    onSelectTab = actions::selectTab,
                    backdrop = backdrop,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(start = 10.dp),
                )
            } else {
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
        }

        // Clean bottom sheet host — each sheet owns its ModalBottomSheet container
        when (state.activeSheet) {
            ActiveSheet.NONE -> Unit
            ActiveSheet.CITY -> CitySheet(
                state = state,
                actions = actions,
                onDismiss = actions::dismissSheet,
            )
            ActiveSheet.MODELS -> ModelsSheet(
                state = state,
                actions = actions,
                onDismiss = actions::dismissSheet,
            )
            ActiveSheet.SETTINGS -> SettingsSheet(
                state = state,
                actions = actions,
                onDismiss = actions::dismissSheet,
            )
        }
    }
}

@Composable
private fun SkysplitTopBar(
    state: SkysplitUiState,
    onOpenCities: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val cityTitle = state.activeCity?.name
        ?: if (state.isUsingCurrentLocation) {
            stringResource(R.string.current_location)
        } else {
            stringResource(R.string.app_name)
        }
    val hasUpdate = state.updateState.availableVersion != null
    val citiesCd = stringResource(R.string.action_cities)
    val refreshCd = stringResource(R.string.action_refresh)
    val settingsCd = if (hasUpdate) {
        "${stringResource(R.string.action_settings)}, ${stringResource(R.string.update_available_cd)}"
    } else {
        stringResource(R.string.action_settings)
    }

    Column(
        modifier = modifier
            .background(colors.paper)
            .statusBarsPadding()
            .displayCutoutPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: tappable City selector (>= 48dp height), fills remaining width so right actions sit flush
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onOpenCities)
                        .semantics { contentDescription = "$citiesCd: $cityTitle" }
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LocationPinGlyph(
                        color = if (state.isUsingCurrentLocation) colors.ink else colors.softInk,
                        filled = state.isUsingCurrentLocation,
                        size = 15.dp,
                    )
                    Text(
                        text = cityTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ChevronDownGlyph(
                        color = colors.softInk,
                        size = 13.dp,
                    )
                }
            }

            // Right: subtle refresh indicator/button + Settings gear with update dot badge
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        enabled = !state.isRefreshing,
                        role = Role.Button,
                        onClick = onRefresh,
                    )
                    .semantics { contentDescription = refreshCd },
                contentAlignment = Alignment.Center,
            ) {
                if (state.isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = colors.softInk,
                        strokeWidth = 1.6.dp,
                    )
                } else {
                    RefreshGlyph(
                        color = colors.softInk,
                        size = 17.dp,
                    )
                }
            }

            Spacer(modifier = Modifier.width(2.dp))

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onOpenSettings)
                    .semantics { contentDescription = settingsCd },
                contentAlignment = Alignment.Center,
            ) {
                SettingsGearGlyph(
                    color = colors.ink,
                    size = 20.dp,
                )
                if (hasUpdate) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 11.dp, end = 11.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(colors.positive),
                    )
                }
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = colors.hairline,
        )
    }
}
