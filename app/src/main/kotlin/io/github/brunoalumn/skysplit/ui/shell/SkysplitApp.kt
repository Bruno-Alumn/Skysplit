package io.github.brunoalumn.skysplit.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.CityGlanceEngine
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import kotlin.math.roundToInt
import io.github.brunoalumn.skysplit.ui.accuracy.AccuracyTab
import io.github.brunoalumn.skysplit.ui.glass.GlassNavBar
import io.github.brunoalumn.skysplit.ui.glass.GlassRail
import io.github.brunoalumn.skysplit.ui.glass.LocalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.captureGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.rememberOptionalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.resolveGlassNavBarContainerMetrics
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

internal data class TopBarCityTitleStyle(
    val fontSizeSp: Float,
    val lineHeightSp: Float,
    val maxLines: Int,
)

@Immutable
internal data class TopBarGlyphMetrics(
    val locationPinDp: Float,
    val titleRowSpacingDp: Float,
    val chevronDownDp: Float,
    val pagerDotHeightDp: Float,
    val pagerActiveDotWidthDp: Float,
    val pagerDotSpacingDp: Float,
    val pagerTopSpacingDp: Float,
    val pagerStartPaddingDp: Float,
    val refreshGlyphDp: Float,
    val refreshSpinnerDp: Float,
    val settingsGlyphDp: Float,
    val updateBadgeDotDp: Float,
    val updateBadgeInsetDp: Float,
)

/**
 * Resolves proportional micro-glyph and page-indicator dot sizing for [SkysplitTopBar] across
 * `1.0x–2.0x` font scales (clamped sensibly above `2.0x`) so the location pin, dropdown chevron,
 * page indicator dots, and trailing action glyphs sit in optical harmony beside scaled city titles
 * while keeping `1.0x` sharp and preserving `>= 48dp` action touch targets without crowding.
 */
internal fun resolveTopBarGlyphMetrics(fontScale: Float): TopBarGlyphMetrics {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale.coerceIn(1f, 2f) else 1f
    val t = ((safeScale - 1f) / 1.0f).coerceIn(0f, 1f)
    val locationPinDp = 15f + 5.5f * t
    val titleRowSpacingDp = 6f + 2f * t
    return TopBarGlyphMetrics(
        locationPinDp = locationPinDp,
        titleRowSpacingDp = titleRowSpacingDp,
        chevronDownDp = 13f + 4.5f * t,
        pagerDotHeightDp = 3.5f + 2.0f * t,
        pagerActiveDotWidthDp = 10f + 5.0f * t,
        pagerDotSpacingDp = 4f + 2.0f * t,
        pagerTopSpacingDp = 3f + 1.5f * t,
        pagerStartPaddingDp = locationPinDp + titleRowSpacingDp,
        refreshGlyphDp = 17f + 4.0f * t,
        refreshSpinnerDp = 16f + 4.0f * t,
        settingsGlyphDp = 20f + 4.0f * t,
        updateBadgeDotDp = 7f + 1.5f * t,
        updateBadgeInsetDp = 11f - 1.5f * t,
    )
}

/**
 * Resolves top-bar city title typography so long multi-word city names (e.g.
 * `"San Sebastián de los Reyes"`) wrap cleanly on word boundaries without mid-word clipping
 * across 360dp phones and 701dp foldables from 1.0x through 2.0x font scale.
 */
internal fun resolveTopBarCityTitleStyle(
    fontScale: Float,
    baseFontSizeSp: Float = 16f,
): TopBarCityTitleStyle {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    val maxMultiplier = 1.41f
    val effectiveFontSp = if (safeScale > maxMultiplier) {
        baseFontSizeSp * maxMultiplier / safeScale
    } else {
        baseFontSizeSp
    }
    return TopBarCityTitleStyle(
        fontSizeSp = effectiveFontSp,
        lineHeightSp = effectiveFontSp * 1.22f,
        maxLines = 2,
    )
}

internal fun resolveBottomScrimHeightDp(fontScale: Float): Float {
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return if (safeScale >= 1.5f) 112f else 100f
}

/**
 * Resolves bottom scroll clearance under the floating [GlassNavBar] and paper fade scrim so the
 * final row of Models (Hourly Matrix) or Accuracy clears both the bar and scrim cleanly on Phone
 * and 701dp Foldable across 1.0x–2.0x font scales.
 */
internal fun resolveBottomChromeClearanceDp(
    usesSideRail: Boolean,
    fontScale: Float,
): Float {
    if (usesSideRail) return 24f
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    return if (safeScale >= 1.5f) 132f else 118f
}

@Composable
fun SkysplitApp(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
    isTabletop: Boolean = false,
    demoAccuracyScrubIndex: Int? = null,
    demoExpandPressure: Boolean = false,
    demoExpandAdvisories: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val backdrop = rememberOptionalGlassBackdrop()
    val onOpenCities = remember(actions) { { actions.openSheet(ActiveSheet.CITY) } }
    val onOpenSettings = remember(actions) { { actions.openSheet(ActiveSheet.SETTINGS) } }
    val onStepCity = remember(actions) { actions::stepCity }
    val onRefresh = remember(actions) { actions::refresh }
    val onSelectTab = remember(actions) { actions::selectTab }
    val onDismissSheet = remember(actions) { actions::dismissSheet }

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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureGlassBackdrop(backdrop),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showTopBar) {
                        SkysplitTopBar(
                            activeCity = state.activeCity,
                            currentLocationCity = state.currentLocationCity,
                            savedCities = state.savedCities,
                            isUsingCurrentLocation = state.isUsingCurrentLocation,
                            isRefreshing = state.isRefreshing,
                            hasUpdate = state.updateState.availableVersion != null,
                            onOpenCities = onOpenCities,
                            onStepCity = onStepCity,
                            onRefresh = onRefresh,
                            onOpenSettings = onOpenSettings,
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
                                demoExpandPressure = demoExpandPressure,
                                demoExpandAdvisories = demoExpandAdvisories,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = sideRailInset),
                            )
                            SkysplitTab.RADAR -> RadarTab(
                                state = state,
                                actions = actions,
                                isTabletop = postureState.isTabletop,
                                usesSideRail = postureState.usesSideRail,
                                modifier = Modifier.fillMaxSize(),
                            )
                            SkysplitTab.ACCURACY -> AccuracyTab(
                                state = state,
                                actions = actions,
                                posture = postureState,
                                demoScrubIndex = demoAccuracyScrubIndex,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = sideRailInset),
                            )
                        }
                    }
                }

                // Bottom paper-to-transparent scrim on non-Radar tabs (captured inside backdrop)
                // so scrolled text & pills fade cleanly before reaching GlassNavBar or the gesture bar.
                if (!postureState.usesSideRail && state.activeTab != SkysplitTab.RADAR) {
                    val scrimHeight = resolveBottomScrimHeightDp(LocalDensity.current.fontScale).dp
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.28f to colors.paper.copy(alpha = 0.88f),
                                        0.46f to colors.paper,
                                        1.0f to colors.paper,
                                    ),
                                ),
                            )
                            .navigationBarsPadding()
                            .height(scrimHeight),
                    )
                }
            }

            // Floating Liquid Glass navigation chrome
            if (postureState.usesSideRail) {
                GlassRail(
                    selectedTab = state.activeTab,
                    onSelectTab = onSelectTab,
                    backdrop = backdrop,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(start = 10.dp),
                )
            } else {
                val navContainer = resolveGlassNavBarContainerMetrics(
                    windowWidthDp = maxWidth.value,
                    fontScale = LocalDensity.current.fontScale,
                )
                GlassNavBar(
                    selectedTab = state.activeTab,
                    onSelectTab = onSelectTab,
                    backdrop = backdrop,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = navContainer.horizontalPaddingDp.dp, vertical = 12.dp)
                        .widthIn(max = navContainer.maxWidthDp.dp)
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
                onDismiss = onDismissSheet,
            )
            ActiveSheet.MODELS -> ModelsSheet(
                state = state,
                actions = actions,
                onDismiss = onDismissSheet,
            )
            ActiveSheet.SETTINGS -> SettingsSheet(
                state = state,
                actions = actions,
                onDismiss = onDismissSheet,
            )
        }
    }
}

@Composable
private fun SkysplitTopBar(
    activeCity: City?,
    currentLocationCity: City?,
    savedCities: List<City>,
    isUsingCurrentLocation: Boolean,
    isRefreshing: Boolean,
    hasUpdate: Boolean,
    onOpenCities: () -> Unit,
    onStepCity: (Int) -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val switchableCities = remember(currentLocationCity, savedCities, activeCity) {
        CityGlanceEngine.switchableCities(
            currentLocationCity = currentLocationCity,
            savedCities = savedCities,
            activeCity = activeCity,
        )
    }
    val activeIndex = remember(switchableCities, activeCity) {
        CityGlanceEngine.activeCityIndex(switchableCities, activeCity)
    }
    val canSwitchCities = switchableCities.size >= 2 && activeIndex >= 0
    val canStepPrev = canSwitchCities && activeIndex > 0
    val canStepNext = canSwitchCities && activeIndex < switchableCities.lastIndex

    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var lastStepDirection by remember { mutableIntStateOf(1) }
    val latestActiveCity by rememberUpdatedState(activeCity)
    val latestSwitchableCities by rememberUpdatedState(switchableCities)
    val latestOnStepCity by rememberUpdatedState(onStepCity)
    val swipeThresholdPx = with(density) { 40.dp.toPx() }
    val maxNudgePx = with(density) { 14.dp.toPx() }

    val cityTitle = activeCity?.name
        ?: if (isUsingCurrentLocation) {
            stringResource(R.string.current_location)
        } else {
            stringResource(R.string.app_name)
        }
    val citiesCd = stringResource(R.string.action_cities)
    val prevCityLabel = stringResource(R.string.action_previous_city)
    val nextCityLabel = stringResource(R.string.action_next_city)
    val positionCd = if (canSwitchCities) {
        stringResource(R.string.city_position_cd, activeIndex + 1, switchableCities.size)
    } else {
        null
    }
    val citySelectorCd = if (positionCd != null) {
        "$citiesCd: $cityTitle, $positionCd"
    } else {
        "$citiesCd: $cityTitle"
    }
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
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val titleStyleMetrics = remember(density.fontScale) {
                resolveTopBarCityTitleStyle(fontScale = density.fontScale)
            }
            val glyphMetrics = remember(density.fontScale) {
                resolveTopBarGlyphMetrics(fontScale = density.fontScale)
            }
            // Left: tappable & horizontally swipeable City selector (>= 48dp height) with subtle dot indicator
            Box(
                modifier = Modifier
                    .weight(1f)
                    .pointerInput(canSwitchCities, isRtl) {
                        if (!canSwitchCities) return@pointerInput
                        var totalDrag = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                totalDrag = 0f
                                dragOffsetPx = 0f
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                totalDrag += dragAmount
                                dragOffsetPx = (totalDrag * 0.28f).coerceIn(-maxNudgePx, maxNudgePx)
                            },
                            onDragCancel = {
                                totalDrag = 0f
                                dragOffsetPx = 0f
                            },
                            onDragEnd = {
                                // Natural pager direction: swipe left -> next city (+1); mirrored in RTL.
                                val rawDelta = when {
                                    totalDrag <= -swipeThresholdPx -> 1
                                    totalDrag >= swipeThresholdPx -> -1
                                    else -> 0
                                }
                                val delta = if (isRtl) -rawDelta else rawDelta
                                dragOffsetPx = 0f
                                totalDrag = 0f
                                if (delta != 0) {
                                    val target = CityGlanceEngine.stepCity(latestSwitchableCities, latestActiveCity, delta)
                                    if (target != null) {
                                        lastStepDirection = delta
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestOnStepCity(delta)
                                    }
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClick = onOpenCities)
                        .semantics {
                            contentDescription = citySelectorCd
                            if (canSwitchCities) {
                                val a11yActions = ArrayList<CustomAccessibilityAction>(2)
                                if (canStepPrev) {
                                    a11yActions.add(
                                        CustomAccessibilityAction(prevCityLabel) {
                                            lastStepDirection = -1
                                            onStepCity(-1)
                                            true
                                        },
                                    )
                                }
                                if (canStepNext) {
                                    a11yActions.add(
                                        CustomAccessibilityAction(nextCityLabel) {
                                            lastStepDirection = 1
                                            onStepCity(1)
                                            true
                                        },
                                    )
                                }
                                customActions = a11yActions
                            }
                        }
                        .absoluteOffset { IntOffset(dragOffsetPx.roundToInt(), 0) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.Start,
                ) {
                    AnimatedContent(
                        targetState = Pair(activeCity?.id ?: cityTitle, cityTitle),
                        transitionSpec = {
                            val dir = if (isRtl) -lastStepDirection else lastStepDirection
                            (
                                slideInHorizontally(animationSpec = tween(170)) { width ->
                                    (width * 0.18f * dir).roundToInt()
                                } + fadeIn(animationSpec = tween(150))
                                ) togetherWith (
                                slideOutHorizontally(animationSpec = tween(130)) { width ->
                                    (-width * 0.14f * dir).roundToInt()
                                } + fadeOut(animationSpec = tween(110))
                                )
                        },
                        label = "HeaderCityTitle",
                    ) { (_, animatedTitle) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(glyphMetrics.titleRowSpacingDp.dp),
                        ) {
                            LocationPinGlyph(
                                color = if (isUsingCurrentLocation) colors.ink else colors.softInk,
                                filled = isUsingCurrentLocation,
                                size = glyphMetrics.locationPinDp.dp,
                            )
                            Text(
                                text = animatedTitle,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = titleStyleMetrics.fontSizeSp.sp,
                                    lineHeight = titleStyleMetrics.lineHeightSp.sp,
                                ),
                                color = colors.ink,
                                maxLines = titleStyleMetrics.maxLines,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            ChevronDownGlyph(
                                color = colors.softInk,
                                size = glyphMetrics.chevronDownDp.dp,
                            )
                        }
                    }

                    if (canSwitchCities) {
                        Spacer(modifier = Modifier.height(glyphMetrics.pagerTopSpacingDp.dp))
                        CityPagerDots(
                            count = switchableCities.size,
                            activeIndex = activeIndex,
                            metrics = glyphMetrics,
                            modifier = Modifier.padding(start = glyphMetrics.pagerStartPaddingDp.dp),
                        )
                    }
                }
            }

            // Right: subtle refresh indicator/button + Settings gear with update dot badge
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        enabled = !isRefreshing,
                        role = Role.Button,
                        onClick = onRefresh,
                    )
                    .semantics {
                        contentDescription = refreshCd
                        if (isRefreshing) {
                            stateDescription = "Refreshing"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(glyphMetrics.refreshSpinnerDp.dp),
                        color = colors.softInk,
                        strokeWidth = 1.6.dp,
                    )
                } else {
                    RefreshGlyph(
                        color = colors.softInk,
                        size = glyphMetrics.refreshGlyphDp.dp,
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
                    size = glyphMetrics.settingsGlyphDp.dp,
                )
                if (hasUpdate) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(
                                top = glyphMetrics.updateBadgeInsetDp.dp,
                                end = glyphMetrics.updateBadgeInsetDp.dp,
                            )
                            .size(glyphMetrics.updateBadgeDotDp.dp)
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

/**
 * Ultra-subtle editorial pager indicator underneath the city title when 2+ cities are configured.
 * Collapses to a concise numeric counter (`2 / 9`) when more than 7 cities are saved.
 */
@Composable
private fun CityPagerDots(
    count: Int,
    activeIndex: Int,
    metrics: TopBarGlyphMetrics,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    if (count > 7) {
        Text(
            text = "${activeIndex + 1} / $count",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = colors.softInk,
            maxLines = 1,
            modifier = modifier,
        )
        return
    }
    val dotHeight = metrics.pagerDotHeightDp.dp
    val activeDotWidth = metrics.pagerActiveDotWidthDp.dp
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(metrics.pagerDotSpacingDp.dp),
    ) {
        for (i in 0 until count) {
            key(i) {
                val isActive = i == activeIndex
                val dotWidth by animateDpAsState(
                    targetValue = if (isActive) activeDotWidth else dotHeight,
                    animationSpec = tween(160),
                    label = "CityDotWidth",
                )
                Box(
                    modifier = Modifier
                        .width(dotWidth)
                        .height(dotHeight)
                        .clip(CircleShape)
                        .background(if (isActive) colors.ink else colors.strongLine),
                )
            }
        }
    }
}
