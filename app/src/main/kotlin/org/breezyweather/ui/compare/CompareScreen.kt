/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.compare

import android.Manifest
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import breezyweather.domain.location.model.Location
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.breezyweather.R
import org.breezyweather.common.extensions.setSystemBarStyle
import org.breezyweather.common.options.UpdateInterval
import org.breezyweather.domain.compare.AccuracyReport
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.RainTimeline
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.ui.common.widgets.Material3Scaffold
import org.breezyweather.ui.compare.components.AccuracyPane
import org.breezyweather.ui.compare.components.BottomTabs
import org.breezyweather.ui.compare.components.ChartReadout
import org.breezyweather.ui.compare.components.CompareChart
import org.breezyweather.ui.compare.components.CompareMatrix
import org.breezyweather.ui.compare.components.CompareMenu
import org.breezyweather.ui.compare.components.CompareSummary
import org.breezyweather.ui.compare.components.DaysAhead
import org.breezyweather.ui.compare.components.Glyphs
import org.breezyweather.ui.compare.components.InkSwitch
import org.breezyweather.ui.compare.components.MetricSwitcher
import org.breezyweather.ui.compare.components.ModelDetailsSheet
import org.breezyweather.ui.compare.components.PaneList
import org.breezyweather.ui.compare.components.RainTimelineSection
import org.breezyweather.ui.compare.components.RefreshLine
import org.breezyweather.ui.compare.components.SideTabs
import org.breezyweather.ui.compare.components.StepSwitcher
import org.breezyweather.ui.compare.components.TwoPanes
import org.breezyweather.ui.compare.components.optionalLayerBackdrop
import org.breezyweather.ui.compare.components.rememberHinge
import org.breezyweather.ui.compare.components.rememberOptionalLayerBackdrop
import org.breezyweather.ui.compare.radar.RadarPane
import org.breezyweather.ui.theme.ThemeManager
import org.breezyweather.ui.theme.compose.BreezyWeatherTheme
import kotlin.math.max
import kotlin.math.min

/**
 * On tablets, lines that are too long are hard to read
 */
internal val MaxContentWidth = CompareLayout.MAX_CONTENT_WIDTH.dp

/**
 * Width from which values are next to the chart when height is limited
 */
private val WideChartCardMinWidth = 560.dp

@Composable
internal fun CompareScreen(
    onBackPressed: () -> Unit,
    viewModel: CompareViewModel = viewModel(),
) {
    val data by viewModel.data.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val locations by viewModel.locations.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val tab by viewModel.tab.collectAsStateWithLifecycle()
    val accuracy by viewModel.accuracy.collectAsStateWithLifecycle()
    val focusTime by viewModel.focusTime.collectAsStateWithLifecycle()
    val outdoorPreset by viewModel.outdoorPreset.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    var isSharing by remember { mutableStateOf(false) }

    val currentOnBackPressed by rememberUpdatedState(onBackPressed)

    LifecycleResumeEffect(Unit) {
        viewModel.refresh(force = false)
        onPauseOrDispose { }
    }

    val location = data?.location
    val isLightTheme = if (location != null) {
        ThemeManager.isLightTheme(LocalContext.current, location)
    } else {
        !isSystemInDarkTheme()
    }
    val activity = LocalActivity.current
    LaunchedEffect(isLightTheme) {
        activity?.window?.setSystemBarStyle(isLightTheme)
    }
    // The list of apps is displayed above the activity
    val shareContext = activity ?: LocalContext.current

    BreezyWeatherTheme(!isLightTheme) {
        CompareTheme {
            CompareContent(
                data = data,
                options = options,
                locations = locations,
                isRefreshing = isRefreshing,
                tab = tab,
                accuracy = accuracy,
                focusTime = focusTime,
                outdoorPreset = outdoorPreset,
                isSharing = isSharing,
                snackbarHostState = snackbarHostState,
                actions = remember(viewModel, shareContext) {
                    CompareActions(
                        onBackPressed = { currentOnBackPressed() },
                        onTabSelect = viewModel::selectTab,
                        onFocusHandled = viewModel::onFocusHandled,
                        onLocationSelect = { viewModel.selectLocation(it.formattedId) },
                        onRefresh = { viewModel.refresh(force = true) },
                        onMetricSelect = viewModel::setMetric,
                        onStepSelect = viewModel::setStepHours,
                        onOutdoorPresetSelect = viewModel::setOutdoorPreset,
                        onShare = share@{
                            val current = viewModel.data.value ?: return@share
                            if (isSharing) return@share
                            isSharing = true
                            scope.launch {
                                val result = try {
                                    CompareShare.share(shareContext, current, viewModel.outdoorPreset.value)
                                } finally {
                                    isSharing = false
                                }
                                val message = when (result) {
                                    CompareShare.Result.SHARED -> null
                                    CompareShare.Result.NO_DATA -> resources.getString(R.string.compare_no_data)
                                    CompareShare.Result.NO_APP -> resources.getString(R.string.action_share_no_app)
                                    CompareShare.Result.FAILED -> resources.getString(R.string.compare_share_failed)
                                }
                                if (message != null) {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(message)
                                }
                            }
                        },
                        onModelToggle = {
                            if (!viewModel.toggleModel(it.id)) {
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(resources.getString(R.string.compare_keep_one_model))
                                }
                            }
                        }
                    )
                }
            )
        }
    }
}

internal class CompareActions(
    val onBackPressed: () -> Unit = {},
    val onTabSelect: (CompareTab) -> Unit = {},
    val onFocusHandled: () -> Unit = {},
    val onLocationSelect: (Location) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onMetricSelect: (CompareMetric) -> Unit = {},
    val onStepSelect: (Int) -> Unit = {},
    val onModelToggle: (CompareModel) -> Unit = {},
    val onOutdoorPresetSelect: (OutdoorPreset) -> Unit = {},
    val onShare: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompareContent(
    data: CompareData?,
    options: CompareOptions,
    locations: List<Location>,
    isRefreshing: Boolean,
    tab: CompareTab,
    accuracy: AccuracyReport?,
    focusTime: Long?,
    snackbarHostState: SnackbarHostState,
    actions: CompareActions,
    outdoorPreset: OutdoorPreset = OutdoorPreset.GENERAL,
    isSharing: Boolean = false,
) {
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val hasSideTabs = CompareLayout.hasSideTabs(windowHeight.value)
    // What tabs float above
    val paper = MaterialTheme.colorScheme.surface
    val backdrop = rememberOptionalLayerBackdrop {
        drawRect(paper)
        drawContent()
    }
    Material3Scaffold(
        topBar = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                    )
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp)
            ) {
                GlyphButton(Glyphs.Back, stringResource(R.string.action_back), actions.onBackPressed)
                Box(modifier = Modifier.weight(1f)) {
                    LocationSelector(data?.location, locations, actions.onLocationSelect)
                }
                // An image of what models say, for those who don’t have the app
                GlyphButton(
                    glyph = Glyphs.Share,
                    description = stringResource(R.string.action_share),
                    onClick = actions.onShare,
                    isEnabled = data?.isEmpty == false && !isSharing
                )
                CompareMenu(
                    snackbarHostState = snackbarHostState,
                    onRefresh = actions.onRefresh.takeIf { data != null && !isRefreshing }
                )
            }
        },
        bottomBar = {
            if (!hasSideTabs) {
                BottomTabs(
                    tabs = CompareTab.available,
                    selected = tab,
                    onSelect = actions.onTabSelect,
                    backdrop = backdrop,
                    isFaded = tab != CompareTab.RADAR
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddings ->
        // Each tab keeps its state while another one is displayed
        val stateHolder = rememberSaveableStateHolder()
        val tabsHeight = if (hasSideTabs) 0.dp else paddings.calculateBottomPadding()
        val contentPadding = PaddingValues(top = 4.dp, bottom = tabsHeight + 16.dp)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .optionalLayerBackdrop(backdrop)
                // Navigation bar and display cutout can be on the sides
                .padding(
                    start = paddings.calculateStartPadding(LocalLayoutDirection.current),
                    top = paddings.calculateTopPadding(),
                    end = paddings.calculateEndPadding(LocalLayoutDirection.current),
                    bottom = if (hasSideTabs) paddings.calculateBottomPadding() else 0.dp
                )
        ) {
            if (hasSideTabs) {
                SideTabs(
                    tabs = CompareTab.available,
                    selected = tab,
                    onSelect = actions.onTabSelect,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            var position by remember { mutableStateOf(Rect.Zero) }
            val hinge = rememberHinge(position)
            BoxWithConstraints(
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onGloballyPositioned { position = it.boundsInWindow() }
            ) {
                // Changes when a foldable is unfolded, or when the window is resized: what is selected is kept
                val availableHeight = (maxHeight - tabsHeight).value
                val panes = CompareLayout.panesOf(maxWidth.value, availableHeight, hinge)
                if (data == null) {
                    LoadingContent(panes, contentPadding)
                    return@BoxWithConstraints
                }
                // Another location starts from the current hour, with its own scroll positions
                stateHolder.SaveableStateProvider("${tab.name}&${data.location.formattedId}") {
                    when (tab) {
                        CompareTab.MODELS -> Refreshable(isRefreshing, actions.onRefresh) {
                            CompareList(
                                data = data,
                                options = options,
                                bestModelId = accuracy?.bestModelId,
                                focusTime = focusTime,
                                outdoorPreset = outdoorPreset,
                                actions = actions,
                                contentPadding = contentPadding,
                                panes = panes,
                                chartHeight = CompareLayout.chartHeight(panes.kind, availableHeight).dp
                            )
                        }
                        // It can be moved in all directions, so there is no pull to refresh
                        CompareTab.RADAR -> RadarPane(
                            data = data,
                            panes = panes,
                            contentPadding = contentPadding
                        )
                        CompareTab.ACCURACY -> Refreshable(isRefreshing, actions.onRefresh) {
                            AccuracyPane(
                                data = data,
                                report = accuracy,
                                panes = panes,
                                contentPadding = contentPadding
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Settings that only make sense here
 */
@Composable
private fun CompareMenu(snackbarHostState: SnackbarHostState, onRefresh: (() -> Unit)?) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val settings = remember(context) { SettingsManager.getInstance(context) }
    var isExpanded by remember { mutableStateOf(false) }
    // Can also be changed in settings
    var isAlertEnabled by remember(isExpanded) { mutableStateOf(settings.isDivergencePushEnabled) }

    fun enableAlerts() {
        settings.isDivergencePushEnabled = true
        isAlertEnabled = true
        scope.launch {
            snackbarHostState.showSnackbar(
                resources.getString(
                    when {
                        !NotificationManagerCompat.from(context).areNotificationsEnabled() ->
                            R.string.divergence_no_notifications
                        settings.updateInterval == UpdateInterval.INTERVAL_NEVER ->
                            R.string.divergence_no_background_updates
                        else -> R.string.divergence_enabled
                    }
                )
            )
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted || NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            enableAlerts()
        } else {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(resources.getString(R.string.divergence_no_notifications))
            }
        }
    }
    Box {
        GlyphButton(Glyphs.More, stringResource(R.string.action_more), onClick = { isExpanded = true })
        CompareMenu(isExpanded = isExpanded, onDismiss = { isExpanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_refresh)) },
                enabled = onRefresh != null,
                onClick = {
                    isExpanded = false
                    onRefresh?.invoke()
                }
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.settings_notifications_divergence_title))
                        Text(
                            text = stringResource(R.string.divergence_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                trailingIcon = { InkSwitch(isChecked = isAlertEnabled) },
                onClick = {
                    isExpanded = false
                    if (isAlertEnabled) {
                        settings.isDivergencePushEnabled = false
                        isAlertEnabled = false
                    } else if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !NotificationManagerCompat.from(context).areNotificationsEnabled()
                    ) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        enableAlerts()
                    }
                }
            )
        }
    }
}

@Composable
private fun LocationSelector(
    location: Location?,
    locations: List<Location>,
    onSelect: (Location) -> Unit,
) {
    var isExpanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(
                    enabled = locations.size > 1,
                    onClickLabel = stringResource(R.string.action_location_list),
                    onClick = { isExpanded = true }
                )
                .padding(vertical = 4.dp, horizontal = 8.dp)
        ) {
            Text(
                text = location?.getPlace(context).orEmpty(),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (locations.size > 1) {
                Icon(Glyphs.Expand, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        CompareMenu(isExpanded = isExpanded, onDismiss = { isExpanded = false }) {
            locations.forEach {
                DropdownMenuItem(
                    text = { Text(it.getPlace(context)) },
                    leadingIcon = if (it.isCurrentPosition) {
                        { Icon(painterResource(R.drawable.ic_location), contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        isExpanded = false
                        onSelect(it)
                    }
                )
            }
        }
    }
}

@Composable
private fun GlyphButton(
    glyph: ImageVector,
    description: String,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clickable(enabled = isEnabled, role = Role.Button, onClick = onClick)
    ) {
        Icon(
            imageVector = glyph,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isEnabled) 1f else 0.3f),
            modifier = Modifier.size(22.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(isRefreshing: Boolean, onRefresh: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        state = state,
        indicator = { RefreshLine(isRefreshing, pulled = { state.distanceFraction }) },
        content = content
    )
}

/**
 * Keeps the chart and the table on the same day
 */
private class DaySynchronizer(
    private val scope: CoroutineScope,
    val matrixState: LazyListState,
    firstVisibleHour: MutableIntState,
) {
    /**
     * First hour visible in the table. Used to stay at the same place when changing the step.
     */
    var firstVisibleHour by firstVisibleHour

    /**
     * When we scroll to a day, the table goes through others
     */
    var isScrolling by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun scrollTo(data: CompareData, stepHours: Int, hour: Int, animate: Boolean) {
        job?.cancel()
        // Scrolling waits for the table to be displayed, which may be much later on small screens
        firstVisibleHour = hour
        job = scope.launch {
            isScrolling = true
            try {
                val column = data.getColumns(stepHours).indexOfLast { it.firstIndex <= hour }.coerceAtLeast(0)
                if (animate) matrixState.animateScrollToItem(column) else matrixState.scrollToItem(column)
            } finally {
                isScrolling = false
            }
        }
    }

    /**
     * Scrolls as little as possible for the hour selected in the chart to be visible, with the next one
     */
    fun reveal(data: CompareData, stepHours: Int, hour: Int) {
        val columns = data.getColumns(stepHours)
        val column = columns.indexOfLast { it.firstIndex <= hour }.coerceAtLeast(0)
        job?.cancel()
        job = scope.launch {
            isScrolling = true
            try {
                val layout = matrixState.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.index == column }
                if (item == null) {
                    // Too far to see it coming, or the table is not on the screen
                    matrixState.scrollToItem((column - 1).coerceAtLeast(0))
                } else {
                    val delta = ChartMath.revealDelta(
                        itemStart = item.offset.toFloat(),
                        itemSize = item.size.toFloat(),
                        viewportStart = (layout.viewportStartOffset + layout.beforeContentPadding).toFloat(),
                        viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                        margin = item.size.toFloat()
                    )
                    if (delta != 0f) matrixState.animateScrollBy(delta)
                }
                columns.getOrNull(matrixState.firstVisibleItemIndex)?.let { firstVisibleHour = it.firstIndex }
            } finally {
                isScrolling = false
            }
        }
    }
}

/**
 * @param chartHeight ignored when the chart fills its pane
 */
@Composable
private fun CompareList(
    data: CompareData,
    options: CompareOptions,
    bestModelId: String?,
    focusTime: Long?,
    outdoorPreset: OutdoorPreset,
    actions: CompareActions,
    contentPadding: PaddingValues,
    panes: PaneLayout,
    chartHeight: Dp,
) {
    val formatter = rememberCompareFormatter(data.location)
    val listState = rememberLazyListState()
    val matrixState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Saved like the selected day, otherwise they would no longer match after a rotation
    val firstVisibleHour = rememberSaveable { mutableIntStateOf(0) }
    val synchronizer = remember { DaySynchronizer(scope, matrixState, firstVisibleHour) }
    var isShowingDetails by rememberSaveable { mutableStateOf(false) }

    val gridStart = data.comparison.grid.start
    var selectedDay by rememberSaveable { mutableIntStateOf(0) }
    // Hours are relative to the start of the grid, which changes every hour, so keep the time instead
    var cursorTime by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = data.days.getOrNull(selectedDay) ?: data.days.first()

    val currentData by rememberUpdatedState(data)
    val currentStep by rememberUpdatedState(options.stepHours)
    LaunchedEffect(synchronizer) {
        snapshotFlow { matrixState.firstVisibleItemIndex to matrixState.isScrollInProgress }
            .collect { (column, isScrollInProgress) ->
                if (!isScrollInProgress || synchronizer.isScrolling) return@collect
                val hour = currentData.getColumns(currentStep).getOrNull(column)?.firstIndex ?: return@collect
                synchronizer.firstVisibleHour = hour
                val visibleDay = currentData.dayOffsetAt(hour)
                if (visibleDay != selectedDay) {
                    selectedDay = visibleDay
                    cursorTime = null
                }
            }
    }
    LaunchedEffect(options.stepHours) {
        synchronizer.scrollTo(currentData, options.stepHours, synchronizer.firstVisibleHour, animate = false)
    }

    // Days and hours are relative to the start of the grid: stay on the same ones when time goes by
    var lastGridStart by rememberSaveable { mutableLongStateOf(gridStart) }
    LaunchedEffect(gridStart) {
        if (lastGridStart == gridStart) return@LaunchedEffect
        val elapsedHours = ((gridStart - lastGridStart) / HOUR_IN_MILLIS).toInt()
        lastGridStart = gridStart
        val hour = (synchronizer.firstVisibleHour - elapsedHours).coerceIn(currentData.comparison.grid.indices)
        if (selectedDay != 0) selectedDay = currentData.dayOffsetAt(hour)
        synchronizer.scrollTo(currentData, currentStep, hour, animate = false)
    }

    // The table may display tomorrow while the chart displays the next 24 hours
    val tableDay by remember(data, options.stepHours) {
        derivedStateOf {
            val hour = data.getColumns(options.stepHours).getOrNull(matrixState.firstVisibleItemIndex)?.firstIndex ?: 0
            val visibleDay = data.dayOffsetAt(hour).coerceIn(0, data.days.lastIndex)
            // On large screens, the last day may be too short to be the first one visible
            data.days[
                if (matrixState.canScrollForward) {
                    visibleDay
                } else {
                    max(
                        visibleDay,
                        min(selectedDay, data.days.lastIndex)
                    )
                }
            ]
        }
    }

    val cursorHour = { cursorTime?.let { ((it - gridStart) / HOUR_IN_MILLIS).toInt() } }
    val showHour = { hour: Int ->
        cursorTime = currentData.comparison.grid.timeAt(hour)
        selectedDay = when {
            // The chart doesn’t change when it already displays this hour
            hour in getChartRange(currentData, selectedDay) -> selectedDay
            // The first chart also displays the beginning of tomorrow
            hour in getChartRange(currentData, 0) -> 0
            else -> currentData.dayOffsetAt(hour)
        }
    }
    // It’s always the first card of the first pane, but it may have been scrolled away
    val showChart: suspend (Boolean) -> Unit = { animate ->
        val isVisible = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        if (panes.kind != PaneLayout.Kind.TABLETOP && !isVisible) {
            if (animate) listState.animateScrollToItem(0) else listState.scrollToItem(0)
        }
    }

    // Coming from a notification
    LaunchedEffect(focusTime, data.isEmpty) {
        if (focusTime == null || data.isEmpty) return@LaunchedEffect
        val hour = ((focusTime - currentData.comparison.grid.start) / HOUR_IN_MILLIS).toInt()
        if (hour in currentData.comparison.grid.indices) {
            showHour(hour)
            synchronizer.scrollTo(currentData, currentStep, hour, animate = false)
            showChart(false)
        }
        actions.onFocusHandled()
    }

    val showDay = { offset: Int ->
        val safeOffset = offset.coerceIn(0, currentData.days.lastIndex)
        selectedDay = safeOffset
        cursorTime = null
        synchronizer.scrollTo(currentData, currentStep, currentData.days[safeOffset].firstIndex, animate = false)
    }
    val showHourInChart = { hour: Int ->
        showHour(hour)
        synchronizer.scrollTo(currentData, currentStep, hour, animate = false)
        scope.launch { showChart(true) }
        Unit
    }

    val summarySection: @Composable ColumnScope.() -> Unit = {
        CompareSummary(
            data = data,
            metric = options.metric,
            formatter = formatter,
            onTimeClick = { time -> showHourInChart(((time - gridStart) / HOUR_IN_MILLIS).toInt()) },
            outdoorPreset = outdoorPreset,
            onOutdoorPresetSelect = actions.onOutdoorPresetSelect
        )
    }
    val metricSection = @Composable {
        MetricSwitcher(
            selected = options.metric,
            onSelect = actions.onMetricSelect,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
    }
    val range = remember(data.days, day.offset) { getChartRange(data, day.offset) }
    val readout = @Composable { modifier: Modifier ->
        ChartReadout(
            data = data,
            metric = options.metric,
            bestModelId = bestModelId,
            formatter = formatter,
            cursor = { cursorHour()?.takeIf { it in range } },
            // Around noon, except for today
            defaultHour = if (day.offset == 0) 0 else (range.first + 12).coerceAtMost(range.last),
            onShowModels = { isShowingDetails = true },
            modifier = modifier
        )
    }
    val chartCanvas = @Composable { modifier: Modifier ->
        CompareChart(
            data = data,
            metric = options.metric,
            range = range,
            formatter = formatter,
            cursor = { cursorHour()?.takeIf { it in range } },
            onCursorChange = { hour ->
                cursorTime = hour?.let { data.comparison.grid.timeAt(it) }
                // The table follows the cursor, which highlights the same hour in both
                if (hour != null) synchronizer.reveal(data, options.stepHours, hour)
            },
            modifier = modifier,
            // Like the table, which displays it below temperatures
            showRain = options.secondaryMetric == CompareMetric.PRECIPITATION
        )
    }
    val chartSection: @Composable ColumnScope.() -> Unit = {
        readout(Modifier.padding(top = 14.dp))
        chartCanvas(Modifier.height(chartHeight))
        // Below the chart, so that it’s still visible when choosing what it displays
        metricSection()
    }
    // As high as the half above the hinge, which can be much wider than high
    val tabletopChartSection: @Composable ColumnScope.() -> Unit = {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(vertical = 8.dp)) {
            if (maxWidth >= WideChartCardMinWidth) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    readout(Modifier.weight(5f))
                    chartCanvas(Modifier.weight(6f).fillMaxHeight())
                }
            } else {
                Column {
                    readout(Modifier.padding(top = 6.dp))
                    chartCanvas(Modifier.weight(1f))
                }
            }
        }
    }
    val daysSection: @Composable ColumnScope.() -> Unit = {
        DaysAhead(
            data = data,
            selectedDay = day.offset,
            formatter = formatter,
            onDaySelect = {
                showDay(it)
                scope.launch { showChart(true) }
            }
        )
    }
    val rainTimeline = remember(data) { RainTimeline.create(data.comparison) }
    val tableSection: @Composable ColumnScope.() -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 12.dp)
        ) {
            Text(
                text = stringResource(
                    R.string.compare_table_title,
                    formatter.day(
                        data.comparison.grid.timeAt(tableDay.firstIndex),
                        tableDay.offset,
                        full = true
                    )
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            StepSwitcher(stepHours = options.stepHours, onSelect = actions.onStepSelect)
        }
        // On small screens, the table may come back with an hour that was selected in the chart in the meantime
        LaunchedEffect(synchronizer) {
            cursorHour()?.let { synchronizer.reveal(currentData, currentStep, it) }
        }
        CompareMatrix(
            data = data,
            options = options,
            formatter = formatter,
            listState = matrixState,
            cursor = cursorHour,
            onHourSelect = { hour -> if (hour != null) showHour(hour) else cursorTime = null }
        )
    }
    val attribution = @Composable {
        Text(
            text = listOfNotNull(
                data.lastUpdate?.let { stringResource(R.string.compare_updated_at, formatter.time(it)) },
                stringResource(R.string.compare_attribution)
            ).joinToString("\n"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
        )
    }
    val chart: LazyListScope.() -> Unit = {
        item(key = "chart") { CompareCard(content = chartSection) }
    }
    val summary: LazyListScope.() -> Unit = {
        item(key = "summary") { CompareCard(content = summarySection) }
    }
    val days: LazyListScope.() -> Unit = {
        item(key = "days") { CompareCard(content = daysSection) }
    }
    val hours: LazyListScope.() -> Unit = {
        if (rainTimeline != null) {
            item(key = "rain") {
                CompareCard {
                    RainTimelineSection(data, rainTimeline, formatter, cursorHour, showHourInChart)
                }
            }
        }
        item(key = "table") { CompareCard(content = tableSection) }
        item(key = "attribution") { attribution() }
    }

    when {
        data.isEmpty -> if (data.isLoading) {
            LoadingContent(panes, contentPadding)
        } else {
            PaneList(contentPadding = contentPadding) {
                item { ErrorContent(data, actions.onRefresh, onShowModels = { isShowingDetails = true }) }
            }
        }
        panes.kind == PaneLayout.Kind.SINGLE -> PaneList(contentPadding = contentPadding, state = listState) {
            chart()
            days()
            summary()
            hours()
        }
        // The chart stays there while the other half is scrolled
        panes.kind == PaneLayout.Kind.SIDE_BY_SIDE -> TwoPanes(
            layout = panes,
            first = {
                PaneList(contentPadding = contentPadding, state = listState) {
                    chart()
                    summary()
                }
            },
            second = {
                PaneList(contentPadding = contentPadding) {
                    days()
                    hours()
                }
            }
        )
        // What is touched is on the half that is flat
        else -> TwoPanes(
            layout = panes,
            first = {
                Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize().padding(bottom = 8.dp)) {
                    CompareCard(modifier = Modifier.fillMaxHeight(), content = tabletopChartSection)
                }
            },
            second = {
                PaneList(contentPadding = contentPadding) {
                    item(key = "metric") {
                        Box(modifier = Modifier.widthIn(max = MaxContentWidth)) { metricSection() }
                    }
                    days()
                    summary()
                    hours()
                }
            }
        )
    }

    if (isShowingDetails) {
        ModelDetailsSheet(
            data = data,
            formatter = formatter,
            onToggle = actions.onModelToggle,
            onDismiss = { isShowingDetails = false }
        )
    }
}

/**
 * Next 24 hours for today, so that there is always something to see in the evening. Otherwise, from midnight to midnight.
 */
private fun getChartRange(data: CompareData, dayOffset: Int): IntRange {
    val day = data.days.getOrNull(dayOffset) ?: data.days.first()
    val lastIndex = data.comparison.grid.size - 1
    return if (day.offset == 0) 0..minOf(24, lastIndex) else day.firstIndex..minOf(day.lastIndex + 1, lastIndex)
}

@Composable
internal fun CompareCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Only spaces between sections: there is nothing to look at but data
    Column(
        modifier = modifier
            .widthIn(max = MaxContentWidth)
            .fillMaxWidth(),
        content = content
    )
}

/**
 * Has about the same layout as the content, to avoid jumps
 */
@Composable
private fun LoadingContent(panes: PaneLayout, contentPadding: PaddingValues) {
    val card = @Composable {
        PaneList(contentPadding = contentPadding) {
            item { CompareCard { LoadingLines() } }
        }
    }
    if (panes.kind == PaneLayout.Kind.SINGLE) card() else TwoPanes(panes, first = card, second = card)
}

@Composable
private fun LoadingLines() {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.height(340.dp).padding(16.dp)
    ) {
        repeat(4) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (it == 3) 0.6f else 1f)
                    .height(if (it == 0) 48.dp else 24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            )
        }
    }
}

@Composable
private fun ErrorContent(data: CompareData, onRetry: () -> Unit, onShowModels: () -> Unit) {
    val error = data.models.filter { it.id in data.selectedIds }.firstNotNullOfOrNull { data.statuses[it.id]?.error }
    CompareCard {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_cloud),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp)
            )
            Text(
                text = stringResource(error?.messageId ?: R.string.compare_no_data),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center
            )
            FilledTonalButton(onClick = onRetry) {
                Text(stringResource(R.string.compare_retry))
            }
            TextButton(onClick = onShowModels) {
                Text(stringResource(R.string.compare_models))
            }
        }
    }
}
