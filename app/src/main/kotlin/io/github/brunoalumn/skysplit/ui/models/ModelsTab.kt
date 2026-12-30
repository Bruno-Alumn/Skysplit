package io.github.brunoalumn.skysplit.ui.models

import android.text.format.DateFormat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.engine.SevereWeatherEngine
import io.github.brunoalumn.skysplit.core.model.ActiveSheet
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ComparisonData
import io.github.brunoalumn.skysplit.core.model.RainNowcast
import io.github.brunoalumn.skysplit.core.model.RainNowcastSource
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import io.github.brunoalumn.skysplit.core.model.WeatherAdvisory
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.shell.FoldPostureState
import io.github.brunoalumn.skysplit.ui.shell.LayoutPosture
import io.github.brunoalumn.skysplit.ui.shell.resolveBottomChromeClearanceDp
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val STALE_CACHE_MILLIS = 90L * 60L * 1000L

/**
 * Pure decision for linked scrubbing from global-hour charts (Solar Arc, 48h Pressure):
 * - Never toggles off on repeated same-hour drag events (non-toggling).
 * - Preserves the active day window when [targetGlobalHourIndex] lies within it.
 * - Switches back to the default 48h horizon (`dayIndex = 0`) only when [currentSelectedDayIndex]
 *   is non-zero and [targetGlobalHourIndex] falls outside [activeWindow].
 */
internal data class LinkedScrubDecision(
    val switchToDefaultHorizon: Boolean,
    val nextHourIndex: Int?,
)

internal fun resolveLinkedScrubDecision(
    targetGlobalHourIndex: Int?,
    currentSelectedDayIndex: Int,
    activeWindow: HourlyWindow?,
): LinkedScrubDecision {
    if (targetGlobalHourIndex == null) {
        return LinkedScrubDecision(
            switchToDefaultHorizon = false,
            nextHourIndex = null,
        )
    }
    val sanitized = targetGlobalHourIndex.coerceAtLeast(0)
    val inActiveWindow = activeWindow != null &&
        sanitized >= activeWindow.startGlobalIndex &&
        sanitized < activeWindow.startGlobalIndex + activeWindow.points.size
    return LinkedScrubDecision(
        switchToDefaultHorizon = currentSelectedDayIndex != 0 && !inActiveWindow,
        nextHourIndex = sanitized,
    )
}

/**
 * Signature Skysplit 2.0 Models / Forecast home experience.
 * Adapts seamlessly across compact portrait phones, landscape side-rail layouts,
 * unfolded/book-posture split screens, and tabletop foldables.
 */
@Composable
fun ModelsTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
    posture: FoldPostureState = FoldPostureState(),
    demoExpandPressure: Boolean = false,
    demoExpandAdvisories: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pullState = rememberPullToRefreshState()

    val is24HourSystem = remember(context) { DateFormat.is24HourFormat(context) }
    val use24Hour = remember(state.settings.clockFormat, is24HourSystem) {
        resolve24Hour(state.settings.clockFormat, is24HourSystem)
    }

    var isScrubbingActively by remember { mutableStateOf(false) }
    var focusedModel by rememberSaveable(
        stateSaver = Saver<WeatherModel?, String>(
            save = { it?.name.orEmpty() },
            restore = { saved -> saved.takeIf { it.isNotEmpty() }?.let { n -> WeatherModel.entries.firstOrNull { it.name == n } } },
        ),
    ) { mutableStateOf<WeatherModel?>(null) }

    val comparison = state.comparisonData
    val activeFocusedModel = focusedModel?.takeIf { comparison != null && it in comparison.models }
    val onToggleFocusedModel: (WeatherModel) -> Unit = remember {
        { model -> focusedModel = if (focusedModel == model) null else model }
    }
    // Key on structural hourly/days fields so metric-only switches (biggestSplit update) don't recompute window/advisories.
    val window = remember(comparison?.hourly, comparison?.days, comparison?.city?.timeZoneId, state.selectedDayIndex) {
        comparison?.let { hourlyWindowForSelection(it, state.selectedDayIndex) }
    }

    val rainNowcast = remember(
        comparison?.hourly,
        state.radarState.radarNowcastStartMillis,
        state.radarState.radarNowcastPeakMmH,
    ) {
        comparison?.let {
            ConsensusEngine.rainApproachingNowcast(
                hourly = it.hourly,
                nowMillis = System.currentTimeMillis(),
                radarStartMillis = state.radarState.radarNowcastStartMillis,
                radarPeakRateMmH = state.radarState.radarNowcastPeakMmH,
            )
        }
    }

    val severeAdvisories = remember(
        comparison?.hourly,
        comparison?.models,
        comparison?.city?.id,
        comparison?.lastUpdatedMillis,
        state.officialWarnings,
        state.settings.tempUnit,
        state.settings.windUnit,
        state.settings.precipUnit,
        use24Hour,
    ) {
        SevereWeatherEngine.evaluate(
            comparison = comparison,
            officialWarnings = state.officialWarnings,
            nowMillis = System.currentTimeMillis(),
            tempUnit = state.settings.tempUnit,
            windUnit = state.settings.windUnit,
            precipUnit = state.settings.precipUnit,
            clockFormat = if (use24Hour) ClockFormat.H24 else ClockFormat.H12,
        )
    }

    val activeLocalIndex by remember(window, state.selectedHourIndex) {
        derivedStateOf {
            val globalIdx = state.selectedHourIndex ?: return@derivedStateOf null
            val w = window ?: return@derivedStateOf null
            val local = globalIdx - w.startGlobalIndex
            if (local in w.points.indices) local else null
        }
    }

    val scrubbedHour by remember(window, activeLocalIndex) {
        derivedStateOf {
            val idx = activeLocalIndex ?: return@derivedStateOf null
            window?.points?.getOrNull(idx)
        }
    }

    val onScrubLocalIndex: (Int?) -> Unit = remember(window, actions) {
        { localIdx ->
            val w = window
            if (localIdx == null || w == null) {
                actions.selectHour(null)
            } else {
                actions.selectHour(w.startGlobalIndex + localIdx)
            }
        }
    }

    val latestSelectedDayIndex by rememberUpdatedState(state.selectedDayIndex)
    val latestSelectedHourIndex by rememberUpdatedState(state.selectedHourIndex)
    val latestWindow by rememberUpdatedState(window)
    val latestComparison by rememberUpdatedState(comparison)
    val latestSelectedMetric by rememberUpdatedState(state.selectedMetric)
    val latestSettings by rememberUpdatedState(state.settings)
    val latestIsDark by rememberUpdatedState(colors.isDark)
    val latestUse24Hour by rememberUpdatedState(use24Hour)

    val onRefresh = remember(actions) { actions::refresh }
    val onUseCurrentLocation = remember(actions) { actions::useCurrentLocation }
    val onSelectMetric = remember(actions) { actions::selectMetric }
    val onSelectDay = remember(actions) { actions::selectDay }
    val onSetMatrixStepHours = remember(actions) { actions::setMatrixStepHours }
    val onSelectOutdoorPreset = remember(actions) { actions::selectOutdoorPreset }
    val onUpdateCustomOutdoorThresholds = remember(actions) { actions::updateCustomOutdoorThresholds }
    val onSetAqiScale = remember(actions) { actions::setAqiScale }

    val onScrubActiveChange: (Boolean) -> Unit = remember { { isScrubbingActively = it } }
    val onClearPinnedHour: () -> Unit = remember(actions) { { actions.selectHour(null) } }
    val onBackTo48h: () -> Unit = remember(actions) { { actions.selectDay(0) } }
    val onOpenModels: () -> Unit = remember(actions) { { actions.openSheet(ActiveSheet.MODELS) } }
    val onOpenAemetSettings: () -> Unit = remember(actions) { actions::openAemetSettings }
    val onOpenCities: () -> Unit = remember(actions) { { actions.openSheet(ActiveSheet.CITY) } }
    val onOpenRadar: () -> Unit = remember(actions) { { actions.selectTab(SkysplitTab.RADAR) } }
    val onJumpToHour: (Int) -> Unit = remember(actions) {
        { globalIdx ->
            if (latestSelectedDayIndex != 0) actions.selectDay(0)
            actions.selectHour(globalIdx)
        }
    }
    val onToggleHour: (Int) -> Unit = remember(actions) {
        { globalIdx ->
            if (latestSelectedDayIndex != 0) actions.selectDay(0)
            actions.selectHour(if (latestSelectedHourIndex == globalIdx) null else globalIdx)
        }
    }
    val onScrubGlobalHour: (Int?) -> Unit = remember(actions) {
        { globalIdx ->
            val decision = resolveLinkedScrubDecision(
                targetGlobalHourIndex = globalIdx,
                currentSelectedDayIndex = latestSelectedDayIndex,
                activeWindow = latestWindow,
            )
            if (decision.switchToDefaultHorizon) {
                actions.selectDay(0)
            }
            actions.selectHour(decision.nextHourIndex)
        }
    }

    val onShareClick: () -> Unit = remember(actions, context, scope) {
        {
            val currentComparison = latestComparison
            if (currentComparison != null) {
                scope.launch {
                    val shared = ShareCardRenderer.shareComparisonCard(
                        context = context,
                        comparison = currentComparison,
                        metric = latestSelectedMetric,
                        selectedDayIndex = latestSelectedDayIndex,
                        settings = latestSettings,
                        isDark = latestIsDark,
                        use24Hour = latestUse24Hour,
                    )
                    if (!shared) actions.shareComparison()
                }
            } else {
                actions.shareComparison()
            }
        }
    }

    val aemetCtaState = remember(
        comparison?.city,
        state.settings.enabledModels,
        state.syncState.hasAemetKey,
        comparison?.forecasts,
    ) {
        resolveAemetInlineCtaState(
            city = comparison?.city,
            enabledModels = state.settings.enabledModels,
            hasAemetKey = state.syncState.hasAemetKey,
            aemetForecastError = comparison?.forecasts?.get(WeatherModel.AEMET)?.error,
        )
    }

    val stableCallbacks = remember(
        onRefresh,
        onSelectMetric,
        onSelectDay,
        onSetMatrixStepHours,
        onSelectOutdoorPreset,
        onUpdateCustomOutdoorThresholds,
        onSetAqiScale,
    ) {
        ModelsTabCallbacks(
            onRefresh = onRefresh,
            onSelectMetric = onSelectMetric,
            onSelectDay = onSelectDay,
            onSetMatrixStepHours = onSetMatrixStepHours,
            onSelectOutdoorPreset = onSelectOutdoorPreset,
            onUpdateCustomOutdoorThresholds = onUpdateCustomOutdoorThresholds,
            onSetAqiScale = onSetAqiScale,
        )
    }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing && comparison != null,
        onRefresh = onRefresh,
        state = pullState,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = state.isRefreshing && comparison != null,
                containerColor = colors.wash,
                color = colors.ink,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        },
        modifier = modifier
            .fillMaxSize()
            .background(colors.paper),
    ) {
        when {
            comparison == null && (!state.isHydrated || state.isRefreshing) -> {
                ModelsSkeletonLoading(
                    modifier = Modifier.fillMaxSize(),
                )
            }
            comparison == null && state.errorMessage != null -> {
                ModelsErrorState(
                    message = state.errorMessage,
                    onRetry = onRefresh,
                    onChooseCity = onOpenCities,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            comparison == null -> {
                ModelsEmptyState(
                    onChooseCity = onOpenCities,
                    onUseCurrentLocation = onUseCurrentLocation,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                val activeWindow = window ?: HourlyWindow(emptyList(), 0, isSingleDay = false)
                val fontScale = LocalDensity.current.fontScale
                val bottomChromeClearance = resolveBottomChromeClearanceDp(
                    usesSideRail = posture.usesSideRail,
                    fontScale = fontScale,
                ).dp

                when (posture.posture) {
                    LayoutPosture.WIDE_SPLIT -> WideSplitModelsContent(
                        state = state,
                        comparison = comparison,
                        rainNowcast = rainNowcast,
                        severeAdvisories = severeAdvisories,
                        window = activeWindow,
                        activeLocalIndex = activeLocalIndex,
                        scrubbedHour = scrubbedHour,
                        isScrubbingActively = isScrubbingActively,
                        focusedModel = activeFocusedModel,
                        onToggleFocusedModel = onToggleFocusedModel,
                        aemetCtaState = aemetCtaState,
                        onConfigureAemetKey = onOpenAemetSettings,
                        onScrubLocalIndex = onScrubLocalIndex,
                        onScrubActiveChange = onScrubActiveChange,
                        onClearPinnedHour = onClearPinnedHour,
                        onBackTo48h = onBackTo48h,
                        onOpenModels = onOpenModels,
                        onOpenRadar = onOpenRadar,
                        onJumpToHour = onJumpToHour,
                        onToggleHour = onToggleHour,
                        onScrubGlobalHour = onScrubGlobalHour,
                        onShareClick = onShareClick,
                        use24Hour = use24Hour,
                        posture = posture,
                        bottomClearance = bottomChromeClearance,
                        demoExpandPressure = demoExpandPressure,
                        demoExpandAdvisories = demoExpandAdvisories,
                        callbacks = stableCallbacks,
                    )

                    LayoutPosture.TABLETOP -> TabletopModelsContent(
                        state = state,
                        comparison = comparison,
                        rainNowcast = rainNowcast,
                        severeAdvisories = severeAdvisories,
                        window = activeWindow,
                        activeLocalIndex = activeLocalIndex,
                        scrubbedHour = scrubbedHour,
                        isScrubbingActively = isScrubbingActively,
                        focusedModel = activeFocusedModel,
                        onToggleFocusedModel = onToggleFocusedModel,
                        aemetCtaState = aemetCtaState,
                        onConfigureAemetKey = onOpenAemetSettings,
                        onScrubLocalIndex = onScrubLocalIndex,
                        onScrubActiveChange = onScrubActiveChange,
                        onClearPinnedHour = onClearPinnedHour,
                        onBackTo48h = onBackTo48h,
                        onOpenModels = onOpenModels,
                        onOpenRadar = onOpenRadar,
                        onJumpToHour = onJumpToHour,
                        onToggleHour = onToggleHour,
                        onScrubGlobalHour = onScrubGlobalHour,
                        onShareClick = onShareClick,
                        use24Hour = use24Hour,
                        posture = posture,
                        bottomClearance = bottomChromeClearance,
                        demoExpandPressure = demoExpandPressure,
                        demoExpandAdvisories = demoExpandAdvisories,
                        callbacks = stableCallbacks,
                    )

                    LayoutPosture.COMPACT,
                    LayoutPosture.COMPACT_LANDSCAPE -> CompactModelsContent(
                        state = state,
                        comparison = comparison,
                        rainNowcast = rainNowcast,
                        severeAdvisories = severeAdvisories,
                        window = activeWindow,
                        activeLocalIndex = activeLocalIndex,
                        scrubbedHour = scrubbedHour,
                        isScrubbingActively = isScrubbingActively,
                        focusedModel = activeFocusedModel,
                        onToggleFocusedModel = onToggleFocusedModel,
                        aemetCtaState = aemetCtaState,
                        onConfigureAemetKey = onOpenAemetSettings,
                        onScrubLocalIndex = onScrubLocalIndex,
                        onScrubActiveChange = onScrubActiveChange,
                        onClearPinnedHour = onClearPinnedHour,
                        onBackTo48h = onBackTo48h,
                        onOpenModels = onOpenModels,
                        onOpenRadar = onOpenRadar,
                        onJumpToHour = onJumpToHour,
                        onToggleHour = onToggleHour,
                        onScrubGlobalHour = onScrubGlobalHour,
                        onShareClick = onShareClick,
                        use24Hour = use24Hour,
                        bottomClearance = bottomChromeClearance,
                        demoExpandPressure = demoExpandPressure,
                        demoExpandAdvisories = demoExpandAdvisories,
                        callbacks = stableCallbacks,
                    )
                }
            }
        }
    }
}

@androidx.compose.runtime.Immutable
private data class ModelsTabCallbacks(
    val onRefresh: () -> Unit,
    val onSelectMetric: (io.github.brunoalumn.skysplit.core.model.MetricKind) -> Unit,
    val onSelectDay: (Int) -> Unit,
    val onSetMatrixStepHours: (Int) -> Unit,
    val onSelectOutdoorPreset: (io.github.brunoalumn.skysplit.core.model.OutdoorPreset) -> Unit,
    val onUpdateCustomOutdoorThresholds: (io.github.brunoalumn.skysplit.core.model.CustomOutdoorThresholds) -> Unit,
    val onSetAqiScale: (io.github.brunoalumn.skysplit.core.model.AqiScale) -> Unit,
)

@Composable
private fun CompactModelsContent(
    state: SkysplitUiState,
    comparison: ComparisonData,
    rainNowcast: RainNowcast?,
    severeAdvisories: List<WeatherAdvisory>,
    window: HourlyWindow,
    activeLocalIndex: Int?,
    scrubbedHour: io.github.brunoalumn.skysplit.core.model.HourlyConsensus?,
    isScrubbingActively: Boolean,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
    aemetCtaState: AemetInlineCtaState?,
    onConfigureAemetKey: () -> Unit,
    onScrubLocalIndex: (Int?) -> Unit,
    onScrubActiveChange: (Boolean) -> Unit,
    onClearPinnedHour: () -> Unit,
    onBackTo48h: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenRadar: () -> Unit,
    onJumpToHour: (Int) -> Unit,
    onToggleHour: (Int) -> Unit,
    onScrubGlobalHour: (Int?) -> Unit,
    onShareClick: () -> Unit,
    use24Hour: Boolean,
    bottomClearance: androidx.compose.ui.unit.Dp,
    demoExpandPressure: Boolean,
    demoExpandAdvisories: Boolean,
    callbacks: ModelsTabCallbacks,
) {
    val colors = LocalSkysplitColors.current

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            userScrollEnabled = !isScrubbingActively,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 14.dp,
                bottom = bottomClearance,
            ),
        ) {
            item(key = "status_banner") {
                OfflineOrPartialBanner(
                    comparison = comparison,
                    errorMessage = state.errorMessage,
                    suppressAemetFailure = aemetCtaState != null,
                    onRetry = callbacks.onRefresh,
                )
            }

            if (severeAdvisories.isNotEmpty() && scrubbedHour == null) {
                item(key = "severe_advisory") {
                    SevereAdvisoryStrip(
                        advisories = severeAdvisories,
                        timeZoneId = comparison.city.timeZoneId,
                        use24Hour = use24Hour,
                        onJumpToHour = onJumpToHour,
                        initialExpanded = demoExpandAdvisories,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            item(key = "hero") {
                ConsensusHero(
                    comparison = comparison,
                    metric = state.selectedMetric,
                    scrubbedHour = scrubbedHour,
                    isScrubbingActively = isScrubbingActively,
                    onClearPinnedHour = onClearPinnedHour,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    focusedModel = focusedModel,
                    onToggleFocusedModel = onToggleFocusedModel,
                    aemetCtaState = aemetCtaState,
                    onConfigureAemetKey = onConfigureAemetKey,
                )
                if (rainNowcast != null && scrubbedHour == null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    RainApproachingChip(
                        nowcast = rainNowcast,
                        timeZoneId = comparison.city.timeZoneId,
                        use24Hour = use24Hour,
                        onOpenRadar = onOpenRadar,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            item(key = "chart") {
                if (state.selectedDayIndex > 0) {
                    val selectedDay = comparison.days.getOrNull(state.selectedDayIndex)
                    val label = remember(selectedDay?.startMillis, comparison.city.timeZoneId, state.selectedDayIndex) {
                        selectedDay?.let {
                            formatWeekday(it.startMillis, comparison.city.timeZoneId, short = true)
                        } ?: "Day ${state.selectedDayIndex + 1}"
                    }
                    SelectedDayBanner(
                        dayLabel = label,
                        onBackTo48h = onBackTo48h,
                    )
                }

                MultiModelChart(
                    comparison = comparison,
                    window = window,
                    metric = state.selectedMetric,
                    activeLocalIndex = activeLocalIndex,
                    onScrubIndexChange = onScrubLocalIndex,
                    onScrubActiveChange = onScrubActiveChange,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    focusedModel = focusedModel,
                )

                Spacer(modifier = Modifier.height(4.dp))

                ChartThumbControls(
                    selectedMetric = state.selectedMetric,
                    enabledModelCount = state.settings.enabledModels.size,
                    activeModelCount = comparison.models.size,
                    onSelectMetric = callbacks.onSelectMetric,
                    onOpenModels = onOpenModels,
                    onShare = onShareClick,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            item(key = "insights") {
                InsightsSection(
                    comparison = comparison,
                    metric = state.selectedMetric,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    selectedGlobalHourIndex = state.selectedHourIndex,
                    onJumpToHour = onToggleHour,
                    onSelectOutdoorPreset = callbacks.onSelectOutdoorPreset,
                    onUpdateCustomOutdoorThresholds = callbacks.onUpdateCustomOutdoorThresholds,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            item(key = "atmosphere_solar") {
                AtmosphereSolarSection(
                    comparison = comparison,
                    activeGlobalHourIndex = state.selectedHourIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    airQuality = state.airQuality,
                    onSetAqiScale = callbacks.onSetAqiScale,
                    onScrubHour = onScrubGlobalHour,
                    onScrubActiveChange = onScrubActiveChange,
                    demoExpandPressure = demoExpandPressure,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            if (comparison.rainTimeline != null &&
                comparison.rainTimeline.rows.isNotEmpty() &&
                !comparison.rainTimeline.isDry
            ) {
                item(key = "rain_timeline") {
                    RainTimelineSection(
                        comparison = comparison,
                        activeGlobalHourIndex = state.selectedHourIndex,
                        use24Hour = use24Hour,
                        precipUnit = state.settings.precipUnit,
                        onSelectHour = onToggleHour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            if (comparison.days.isNotEmpty()) {
                item(key = "days_ahead") {
                    DaysAheadSection(
                        comparison = comparison,
                        selectedDayIndex = state.selectedDayIndex,
                        settings = state.settings,
                        onSelectDay = callbacks.onSelectDay,
                        use24Hour = use24Hour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            item(key = "hourly_matrix") {
                HourlyMatrixSection(
                    comparison = comparison,
                    window = window,
                    metric = state.selectedMetric,
                    stepHours = state.matrixStepHours,
                    activeLocalIndex = activeLocalIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    onStepHoursChange = callbacks.onSetMatrixStepHours,
                    onSelectLocalIndex = onScrubLocalIndex,
                )
            }

            item(key = "nav_spacer") {
                Spacer(modifier = Modifier.navigationBarsPadding())
            }
        }
    }
}

/**
 * Unfolded / tablet / vertical-hinge book posture:
 * Left pane = Hero + scrubbable Chart + Metric Switcher (pinned, independently scrollable if short).
 * Right pane = Insights + Rain Timeline + Days Ahead + Hourly Matrix (independent LazyColumn).
 * Respects exact vertical hinge width so content never crosses the fold!
 */
@Composable
private fun WideSplitModelsContent(
    state: SkysplitUiState,
    comparison: ComparisonData,
    rainNowcast: RainNowcast?,
    severeAdvisories: List<WeatherAdvisory>,
    window: HourlyWindow,
    activeLocalIndex: Int?,
    scrubbedHour: io.github.brunoalumn.skysplit.core.model.HourlyConsensus?,
    isScrubbingActively: Boolean,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
    aemetCtaState: AemetInlineCtaState?,
    onConfigureAemetKey: () -> Unit,
    onScrubLocalIndex: (Int?) -> Unit,
    onScrubActiveChange: (Boolean) -> Unit,
    onClearPinnedHour: () -> Unit,
    onBackTo48h: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenRadar: () -> Unit,
    onJumpToHour: (Int) -> Unit,
    onToggleHour: (Int) -> Unit,
    onScrubGlobalHour: (Int?) -> Unit,
    onShareClick: () -> Unit,
    use24Hour: Boolean,
    posture: FoldPostureState,
    bottomClearance: androidx.compose.ui.unit.Dp,
    demoExpandPressure: Boolean,
    demoExpandAdvisories: Boolean,
    callbacks: ModelsTabCallbacks,
) {
    val colors = LocalSkysplitColors.current
    val hingeGap = posture.hingeBoundsDp
        ?.let { (it.right - it.left).coerceIn(16.dp, 64.dp) }
        ?: 1.dp
    val leftWeight = posture.splitRatio.coerceIn(0.42f, 0.54f)
    val rightWeight = (1f - leftWeight).coerceAtLeast(0.42f)

    Row(modifier = Modifier.fillMaxSize()) {
        // Left pane: Hero + Chart + Thumb Controls
        Column(
            modifier = Modifier
                .weight(leftWeight)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState(), enabled = !isScrubbingActively)
                .padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = bottomClearance)
                .navigationBarsPadding(),
        ) {
            OfflineOrPartialBanner(
                comparison = comparison,
                errorMessage = state.errorMessage,
                suppressAemetFailure = aemetCtaState != null,
                onRetry = callbacks.onRefresh,
            )

            if (severeAdvisories.isNotEmpty() && scrubbedHour == null) {
                SevereAdvisoryStrip(
                    advisories = severeAdvisories,
                    timeZoneId = comparison.city.timeZoneId,
                    use24Hour = use24Hour,
                    onJumpToHour = onJumpToHour,
                    initialExpanded = demoExpandAdvisories,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }

            ConsensusHero(
                comparison = comparison,
                metric = state.selectedMetric,
                scrubbedHour = scrubbedHour,
                isScrubbingActively = isScrubbingActively,
                onClearPinnedHour = onClearPinnedHour,
                settings = state.settings,
                use24Hour = use24Hour,
                focusedModel = focusedModel,
                onToggleFocusedModel = onToggleFocusedModel,
                aemetCtaState = aemetCtaState,
                onConfigureAemetKey = onConfigureAemetKey,
            )

            if (rainNowcast != null && scrubbedHour == null) {
                Spacer(modifier = Modifier.height(8.dp))
                RainApproachingChip(
                    nowcast = rainNowcast,
                    timeZoneId = comparison.city.timeZoneId,
                    use24Hour = use24Hour,
                    onOpenRadar = onOpenRadar,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (state.selectedDayIndex > 0) {
                val selectedDay = comparison.days.getOrNull(state.selectedDayIndex)
                val label = remember(selectedDay?.startMillis, comparison.city.timeZoneId, state.selectedDayIndex) {
                    selectedDay?.let {
                        formatWeekday(it.startMillis, comparison.city.timeZoneId, short = true)
                    } ?: "Day ${state.selectedDayIndex + 1}"
                }
                SelectedDayBanner(
                    dayLabel = label,
                    onBackTo48h = onBackTo48h,
                )
            }

            MultiModelChart(
                comparison = comparison,
                window = window,
                metric = state.selectedMetric,
                activeLocalIndex = activeLocalIndex,
                onScrubIndexChange = onScrubLocalIndex,
                onScrubActiveChange = onScrubActiveChange,
                settings = state.settings,
                use24Hour = use24Hour,
                chartHeight = 224.dp,
                focusedModel = focusedModel,
            )

            Spacer(modifier = Modifier.height(6.dp))

            ChartThumbControls(
                selectedMetric = state.selectedMetric,
                enabledModelCount = state.settings.enabledModels.size,
                activeModelCount = comparison.models.size,
                onSelectMetric = callbacks.onSelectMetric,
                onOpenModels = onOpenModels,
                onShare = onShareClick,
            )
        }

        // Hinge clearance or crisp vertical hairline
        if (posture.isBookPosture) {
            Spacer(modifier = Modifier.width(hingeGap))
        } else {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(colors.hairline),
            )
        }

        // Right pane: Insights + Rain Timeline + Days Ahead + Hourly Matrix
        LazyColumn(
            userScrollEnabled = !isScrubbingActively,
            modifier = Modifier
                .weight(rightWeight)
                .fillMaxHeight(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = bottomClearance,
            ),
        ) {
            item(key = "wide_insights") {
                InsightsSection(
                    comparison = comparison,
                    metric = state.selectedMetric,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    selectedGlobalHourIndex = state.selectedHourIndex,
                    onJumpToHour = onToggleHour,
                    onSelectOutdoorPreset = callbacks.onSelectOutdoorPreset,
                    onUpdateCustomOutdoorThresholds = callbacks.onUpdateCustomOutdoorThresholds,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            item(key = "wide_atmosphere_solar") {
                AtmosphereSolarSection(
                    comparison = comparison,
                    activeGlobalHourIndex = state.selectedHourIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    airQuality = state.airQuality,
                    onSetAqiScale = callbacks.onSetAqiScale,
                    onScrubHour = onScrubGlobalHour,
                    onScrubActiveChange = onScrubActiveChange,
                    demoExpandPressure = demoExpandPressure,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            if (comparison.rainTimeline != null &&
                comparison.rainTimeline.rows.isNotEmpty() &&
                !comparison.rainTimeline.isDry
            ) {
                item(key = "wide_rain") {
                    RainTimelineSection(
                        comparison = comparison,
                        activeGlobalHourIndex = state.selectedHourIndex,
                        use24Hour = use24Hour,
                        precipUnit = state.settings.precipUnit,
                        onSelectHour = onToggleHour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            if (comparison.days.isNotEmpty()) {
                item(key = "wide_days") {
                    DaysAheadSection(
                        comparison = comparison,
                        selectedDayIndex = state.selectedDayIndex,
                        settings = state.settings,
                        onSelectDay = callbacks.onSelectDay,
                        use24Hour = use24Hour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            item(key = "wide_matrix") {
                HourlyMatrixSection(
                    comparison = comparison,
                    window = window,
                    metric = state.selectedMetric,
                    stepHours = state.matrixStepHours,
                    activeLocalIndex = activeLocalIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    onStepHoursChange = callbacks.onSetMatrixStepHours,
                    onSelectLocalIndex = onScrubLocalIndex,
                )
                Spacer(modifier = Modifier.navigationBarsPadding())
            }
        }
    }
}

/**
 * Tabletop posture (horizontal hinge half-open):
 * Top pane above hinge = Hero + Chart side-by-side ambient display.
 * Bottom pane below hinge = Metric Switcher + Insights + Rain Timeline + Days Ahead + Hourly Matrix.
 */
@Composable
private fun TabletopModelsContent(
    state: SkysplitUiState,
    comparison: ComparisonData,
    rainNowcast: RainNowcast?,
    severeAdvisories: List<WeatherAdvisory>,
    window: HourlyWindow,
    activeLocalIndex: Int?,
    scrubbedHour: io.github.brunoalumn.skysplit.core.model.HourlyConsensus?,
    isScrubbingActively: Boolean,
    focusedModel: WeatherModel?,
    onToggleFocusedModel: (WeatherModel) -> Unit,
    aemetCtaState: AemetInlineCtaState?,
    onConfigureAemetKey: () -> Unit,
    onScrubLocalIndex: (Int?) -> Unit,
    onScrubActiveChange: (Boolean) -> Unit,
    onClearPinnedHour: () -> Unit,
    onBackTo48h: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenRadar: () -> Unit,
    onJumpToHour: (Int) -> Unit,
    onToggleHour: (Int) -> Unit,
    onScrubGlobalHour: (Int?) -> Unit,
    onShareClick: () -> Unit,
    use24Hour: Boolean,
    posture: FoldPostureState,
    bottomClearance: androidx.compose.ui.unit.Dp,
    demoExpandPressure: Boolean,
    demoExpandAdvisories: Boolean,
    callbacks: ModelsTabCallbacks,
) {
    val colors = LocalSkysplitColors.current
    val topWeight = posture.splitRatio.coerceIn(0.36f, 0.56f)
    val bottomWeight = (1f - topWeight).coerceAtLeast(0.40f)
    val hingeGap = posture.hingeBoundsDp
        ?.let { (it.bottom - it.top).coerceIn(12.dp, 64.dp) }
        ?: 1.dp

    Column(modifier = Modifier.fillMaxSize()) {
        // Top half above hinge: Hero + Chart side-by-side
        Row(
            modifier = Modifier
                .weight(topWeight)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(0.42f)
                    .verticalScroll(rememberScrollState(), enabled = !isScrubbingActively),
            ) {
                ConsensusHero(
                    comparison = comparison,
                    metric = state.selectedMetric,
                    scrubbedHour = scrubbedHour,
                    isScrubbingActively = isScrubbingActively,
                    onClearPinnedHour = onClearPinnedHour,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    compact = true,
                    focusedModel = focusedModel,
                    onToggleFocusedModel = onToggleFocusedModel,
                    aemetCtaState = aemetCtaState,
                    onConfigureAemetKey = onConfigureAemetKey,
                )
            }

            Column(
                modifier = Modifier
                    .weight(0.58f)
                    .verticalScroll(rememberScrollState(), enabled = !isScrubbingActively),
            ) {
                if (state.selectedDayIndex > 0) {
                    val selectedDay = comparison.days.getOrNull(state.selectedDayIndex)
                    val label = remember(selectedDay?.startMillis, comparison.city.timeZoneId, state.selectedDayIndex) {
                        selectedDay?.let {
                            formatWeekday(it.startMillis, comparison.city.timeZoneId, short = true)
                        } ?: "Day ${state.selectedDayIndex + 1}"
                    }
                    SelectedDayBanner(
                        dayLabel = label,
                        onBackTo48h = onBackTo48h,
                    )
                }
                MultiModelChart(
                    comparison = comparison,
                    window = window,
                    metric = state.selectedMetric,
                    activeLocalIndex = activeLocalIndex,
                    onScrubIndexChange = onScrubLocalIndex,
                    onScrubActiveChange = onScrubActiveChange,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    chartHeight = 164.dp,
                    focusedModel = focusedModel,
                )
            }
        }

        // Hinge clearance
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(hingeGap)
                .background(if (hingeGap <= 2.dp) colors.hairline else colors.paper),
        )

        // Bottom half below hinge: Thumb controls + Insights + Days Ahead + Matrix
        LazyColumn(
            userScrollEnabled = !isScrubbingActively,
            modifier = Modifier
                .weight(bottomWeight)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = 18.dp,
                end = 18.dp,
                top = 8.dp,
                bottom = bottomClearance,
            ),
        ) {
            item(key = "tabletop_controls") {
                OfflineOrPartialBanner(
                    comparison = comparison,
                    errorMessage = state.errorMessage,
                    suppressAemetFailure = aemetCtaState != null,
                    onRetry = callbacks.onRefresh,
                )
                if (severeAdvisories.isNotEmpty() && scrubbedHour == null) {
                    SevereAdvisoryStrip(
                        advisories = severeAdvisories,
                        timeZoneId = comparison.city.timeZoneId,
                        use24Hour = use24Hour,
                        onJumpToHour = onJumpToHour,
                        initialExpanded = demoExpandAdvisories,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                if (rainNowcast != null && scrubbedHour == null) {
                    RainApproachingChip(
                        nowcast = rainNowcast,
                        timeZoneId = comparison.city.timeZoneId,
                        use24Hour = use24Hour,
                        onOpenRadar = onOpenRadar,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                ChartThumbControls(
                    selectedMetric = state.selectedMetric,
                    enabledModelCount = state.settings.enabledModels.size,
                    activeModelCount = comparison.models.size,
                    onSelectMetric = callbacks.onSelectMetric,
                    onOpenModels = onOpenModels,
                    onShare = onShareClick,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            item(key = "tabletop_insights") {
                InsightsSection(
                    comparison = comparison,
                    metric = state.selectedMetric,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    selectedGlobalHourIndex = state.selectedHourIndex,
                    onJumpToHour = onToggleHour,
                    onSelectOutdoorPreset = callbacks.onSelectOutdoorPreset,
                    onUpdateCustomOutdoorThresholds = callbacks.onUpdateCustomOutdoorThresholds,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            item(key = "tabletop_atmosphere_solar") {
                AtmosphereSolarSection(
                    comparison = comparison,
                    activeGlobalHourIndex = state.selectedHourIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    airQuality = state.airQuality,
                    onSetAqiScale = callbacks.onSetAqiScale,
                    onScrubHour = onScrubGlobalHour,
                    onScrubActiveChange = onScrubActiveChange,
                    demoExpandPressure = demoExpandPressure,
                )
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
            }

            if (comparison.rainTimeline != null &&
                comparison.rainTimeline.rows.isNotEmpty() &&
                !comparison.rainTimeline.isDry
            ) {
                item(key = "tabletop_rain") {
                    RainTimelineSection(
                        comparison = comparison,
                        activeGlobalHourIndex = state.selectedHourIndex,
                        use24Hour = use24Hour,
                        precipUnit = state.settings.precipUnit,
                        onSelectHour = onToggleHour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            if (comparison.days.isNotEmpty()) {
                item(key = "tabletop_days") {
                    DaysAheadSection(
                        comparison = comparison,
                        selectedDayIndex = state.selectedDayIndex,
                        settings = state.settings,
                        onSelectDay = callbacks.onSelectDay,
                        use24Hour = use24Hour,
                    )
                    HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                }
            }

            item(key = "tabletop_matrix") {
                HourlyMatrixSection(
                    comparison = comparison,
                    window = window,
                    metric = state.selectedMetric,
                    stepHours = state.matrixStepHours,
                    activeLocalIndex = activeLocalIndex,
                    settings = state.settings,
                    use24Hour = use24Hour,
                    onStepHoursChange = callbacks.onSetMatrixStepHours,
                    onSelectLocalIndex = onScrubLocalIndex,
                )
                Spacer(modifier = Modifier.navigationBarsPadding())
            }
        }
    }
}

@Composable
private fun RainApproachingChip(
    nowcast: RainNowcast,
    timeZoneId: String,
    use24Hour: Boolean,
    onOpenRadar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val (countdown, detail) = remember(nowcast, timeZoneId, use24Hour) {
        val cd = ConsensusEngine.formatNowcastCountdown(
            minutesUntilStart = nowcast.minutesUntilStart,
            approximate = nowcast.source == RainNowcastSource.MODELS,
        )
        val startClock = formatChartAxisHour(nowcast.startMillis, timeZoneId, use24Hour)
        val d = buildString {
            append(startClock)
            when (nowcast.source) {
                RainNowcastSource.RADAR -> append(" · Radar")
                RainNowcastSource.RADAR_AND_MODELS -> {
                    if (nowcast.totalModelCount > 0) {
                        append(" · Radar & ${nowcast.rainyModelCount}/${nowcast.totalModelCount} ${Formatters.pluralize(nowcast.totalModelCount, "model", "models")}")
                    } else {
                        append(" · Radar & models")
                    }
                }
                RainNowcastSource.MODELS -> {
                    if (nowcast.totalModelCount > 0) {
                        append(" · ${nowcast.rainyModelCount}/${nowcast.totalModelCount} ${Formatters.pluralize(nowcast.totalModelCount, "model", "models")}")
                    }
                }
            }
            if (nowcast.intensityTier != io.github.brunoalumn.skysplit.core.model.RainIntensityTier.LIGHT) {
                append(" · ${nowcast.intensityTier.label}")
            }
        }
        cd to d
    }

    val rainHeadline = "${stringResource(R.string.rain_approaching)} $countdown"
    val spokenDetail = detail.replace(" · ", ", ")
    val fontScale = LocalDensity.current.fontScale
    val glyphT = ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)
    val detailLines = remember(detail, fontScale) {
        splitMiddotSeparatedLines(detail, fontScale)
    }
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.rainColor.copy(alpha = if (colors.isDark) 0.16f else 0.09f))
            .border(1.dp, colors.rainColor.copy(alpha = if (colors.isDark) 0.36f else 0.24f), RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onOpenRadar)
            .semantics(mergeDescendants = true) {
                contentDescription = "$rainHeadline, $spokenDetail. Tap to open Radar."
            }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            RainDropGlyph(color = colors.rainColor, filled = true, size = (14f + 6f * glyphT).dp)
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = bindNonBreakingWeatherUnits(rainHeadline),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                detailLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.open_radar_action),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.rainColor,
                maxLines = 1,
            )
            ChevronRightGlyph(color = colors.rainColor, size = (12f + 5f * glyphT).dp)
        }
    }
}

@Composable
private fun OfflineOrPartialBanner(
    comparison: ComparisonData,
    errorMessage: String?,
    onRetry: () -> Unit,
    suppressAemetFailure: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The age on screen has to grow while the banner stays there.
    val nowMillis by produceState(System.currentTimeMillis(), comparison.lastUpdatedMillis, errorMessage, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(60_000L)
            }
        }
    }
    val isStale = comparison.lastUpdatedMillis > 0L && (nowMillis - comparison.lastUpdatedMillis) > STALE_CACHE_MILLIS
    val failed = remember(comparison.failedModels, suppressAemetFailure) {
        if (suppressAemetFailure) {
            comparison.failedModels.filter { it != WeatherModel.AEMET }
        } else {
            comparison.failedModels.toList()
        }
    }
    val failedSummary = remember(failed) {
        if (failed.isEmpty()) "" else "${failed.joinToString(", ") { it.shortName }} unavailable"
    }

    val isError = errorMessage != null
    val bannerText = when {
        errorMessage != null -> {
            val age = formatRelativeAge(comparison.lastUpdatedMillis, nowMillis)
            if (age.isNotEmpty()) "${stringResource(R.string.offline_cached, age)} · $errorMessage" else errorMessage
        }
        isStale -> stringResource(R.string.offline_cached, formatRelativeAge(comparison.lastUpdatedMillis, nowMillis))
        failedSummary.isNotEmpty() -> failedSummary
        else -> null
    } ?: return

    val fontScale = LocalDensity.current.fontScale
    val bannerLines = remember(bannerText, fontScale) {
        splitMiddotSeparatedLines(bannerText, fontScale)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = bannerText.replace(" · ", ", ")
                    },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusDotSize = (6.5f + 3.5f * ((fontScale.coerceIn(1f, 2f) - 1f)).coerceIn(0f, 1f)).dp
                Box(
                    modifier = Modifier
                        .size(statusDotSize)
                        .clip(CircleShape)
                        .background(if (isError) colors.danger else colors.caution),
                )
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    bannerLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.softInk,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRetry)
                    .semantics { contentDescription = "Retry forecast refresh" }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.action_retry),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.ink,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
    }
}

@Composable
private fun ModelsSkeletonLoading(modifier: Modifier = Modifier) {
    val colors = LocalSkysplitColors.current
    val transition = rememberInfiniteTransition(label = "SkeletonPulse")
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "SkeletonAlpha",
    )
    val shimmer = colors.wash.copy(alpha = pulse)

    Column(
        modifier = modifier
            .widthIn(max = 640.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "Loading forecast"
            }
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .width(110.dp)
                .height(12.dp)
                .clip(CircleShape)
                .background(shimmer),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(124.dp)
                    .height(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(shimmer),
            )
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(116.dp)
                        .height(22.dp)
                        .clip(CircleShape)
                        .background(shimmer),
                )
                Box(
                    modifier = Modifier
                        .width(92.dp)
                        .height(20.dp)
                        .clip(CircleShape)
                        .background(shimmer),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(196.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(shimmer),
        )
        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
        repeat(4) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(shimmer),
            )
        }
    }
}

@Composable
private fun ModelsEmptyState(
    onChooseCity: () -> Unit,
    onUseCurrentLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(start = 28.dp, end = 28.dp, top = 32.dp, bottom = 108.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 360.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            WeatherConditionGlyph(weatherCode = 2, isDaylight = true, size = 44.dp)
            Text(
                text = stringResource(R.string.choose_city_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.choose_city_body),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.softInk,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .background(colors.ink)
                    .clickable(role = Role.Button, onClick = onChooseCity)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.choose_city_cta),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.paper,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .border(1.dp, colors.strongLine, CircleShape)
                    .clickable(role = Role.Button, onClick = onUseCurrentLocation)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.current_location),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                )
            }
        }
    }
}

@Composable
private fun ModelsErrorState(
    message: String,
    onRetry: () -> Unit,
    onChooseCity: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(start = 28.dp, end = 28.dp, top = 32.dp, bottom = 108.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 360.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AlertTriangleGlyph(color = colors.softInk, size = 30.dp)
            Text(
                text = "Forecast unavailable",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.softInk,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(colors.ink)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.action_retry),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.paper,
                    )
                }
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .border(1.dp, colors.strongLine, CircleShape)
                        .clickable(role = Role.Button, onClick = onChooseCity)
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.action_cities),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                    )
                }
            }
        }
    }
}
