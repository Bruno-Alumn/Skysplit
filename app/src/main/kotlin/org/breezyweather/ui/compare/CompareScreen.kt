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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import org.breezyweather.ui.common.widgets.cardBorder
import org.breezyweather.ui.compare.components.AccuracyPane
import org.breezyweather.ui.compare.components.CompareChart
import org.breezyweather.ui.compare.components.CompareMatrix
import org.breezyweather.ui.compare.components.CompareMenu
import org.breezyweather.ui.compare.components.CompareSummary
import org.breezyweather.ui.compare.components.DaysAhead
import org.breezyweather.ui.compare.components.MetricSwitcher
import org.breezyweather.ui.compare.components.ModelChips
import org.breezyweather.ui.compare.components.ModelDetailsSheet
import org.breezyweather.ui.compare.components.PresetChips
import org.breezyweather.ui.compare.components.RainTimelineSection
import org.breezyweather.ui.compare.components.StepSwitcher
import org.breezyweather.ui.compare.components.TabSwitcher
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
 * Space around cards, and between them
 */
private val CardSpacing = 12.dp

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

    LifecycleResumeEffect(viewModel) {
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
                    onBackPressed = onBackPressed,
                    onTabSelect = viewModel::selectTab,
                    onFocusHandled = viewModel::onFocusHandled,
                    onLocationSelect = { viewModel.selectLocation(it.formattedId) },
                    onRefresh = { viewModel.refresh(force = true) },
                    onPresetSelect = viewModel::setPreset,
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
                                // Not translated yet
                                CompareShare.Result.FAILED -> "Couldn’t create the image"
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

internal class CompareActions(
    val onBackPressed: () -> Unit = {},
    val onTabSelect: (CompareTab) -> Unit = {},
    val onFocusHandled: () -> Unit = {},
    val onLocationSelect: (Location) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onPresetSelect: (ComparePreset) -> Unit = {},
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
    Material3Scaffold(
        topBar = {
            TopAppBar(
                title = { LocationSelector(data?.location, locations, actions.onLocationSelect) },
                navigationIcon = {
                    IconButton(onClick = actions.onBackPressed) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                actions = {
                    // An image of what models say, for those who don’t have the app
                    IconButton(onClick = actions.onShare, enabled = data?.isEmpty == false && !isSharing) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = stringResource(R.string.action_share)
                        )
                    }
                    IconButton(onClick = actions.onRefresh, enabled = data != null && !isRefreshing) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sync),
                            contentDescription = stringResource(R.string.action_refresh)
                        )
                    }
                    CompareMenu(snackbarHostState)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddings ->
        // Each tab keeps its state while another one is displayed
        val stateHolder = rememberSaveableStateHolder()
        val contentPadding = PaddingValues(top = 4.dp, bottom = paddings.calculateBottomPadding() + 16.dp)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                // Navigation bar and display cutout can be on the sides
                .padding(
                    start = paddings.calculateStartPadding(LocalLayoutDirection.current),
                    top = paddings.calculateTopPadding(),
                    end = paddings.calculateEndPadding(LocalLayoutDirection.current)
                )
        ) {
            TabSwitcher(
                tabs = CompareTab.available,
                selected = tab,
                onSelect = actions.onTabSelect,
                modifier = Modifier
                    .widthIn(max = MaxContentWidth)
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp)
            )
            when {
                data == null -> BoxWithConstraints(
                    contentAlignment = Alignment.TopCenter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    LoadingContent(isTwoPane = CompareLayout.isTwoPane(maxWidth.value))
                }
                // Another location starts from the current hour, with its own scroll positions
                else -> stateHolder.SaveableStateProvider("${tab.name}&${data.location.formattedId}") {
                    when (tab) {
                        CompareTab.MODELS -> PullToRefreshBox(
                            isRefreshing = isRefreshing,
                            onRefresh = actions.onRefresh
                        ) {
                            CompareList(
                                data = data,
                                options = options,
                                bestModelId = accuracy?.bestModelId,
                                focusTime = focusTime,
                                outdoorPreset = outdoorPreset,
                                actions = actions,
                                contentPadding = contentPadding
                            )
                        }
                        // It can be moved in all directions, so there is no pull to refresh
                        CompareTab.RADAR -> RadarPane(
                            data = data,
                            contentPadding = contentPadding
                        )
                        CompareTab.ACCURACY -> PullToRefreshBox(
                            isRefreshing = isRefreshing,
                            onRefresh = actions.onRefresh
                        ) {
                            AccuracyPane(
                                data = data,
                                report = accuracy,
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
private fun CompareMenu(snackbarHostState: SnackbarHostState) {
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

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enableAlerts()
    }
    Box {
        IconButton(onClick = { isExpanded = true }) {
            Icon(
                painter = painterResource(R.drawable.ic_more_vert),
                contentDescription = stringResource(R.string.action_more)
            )
        }
        CompareMenu(isExpanded = isExpanded, onDismiss = { isExpanded = false }) {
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
                leadingIcon = { Icon(painterResource(R.drawable.ic_notifications), contentDescription = null) },
                trailingIcon = { Checkbox(checked = isAlertEnabled, onCheckedChange = null) },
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
                .clip(RoundedCornerShape(12.dp))
                .clickable(
                    enabled = locations.size > 1,
                    onClickLabel = stringResource(R.string.action_location_list),
                    onClick = { isExpanded = true }
                )
                .padding(vertical = 4.dp, horizontal = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = location?.getPlace(context).orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.compare_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            if (locations.size > 1) {
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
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

@Composable
private fun CompareList(
    data: CompareData,
    options: CompareOptions,
    bestModelId: String?,
    focusTime: Long?,
    outdoorPreset: OutdoorPreset,
    actions: CompareActions,
    contentPadding: PaddingValues,
) {
    // Changes when a foldable is unfolded, or when the window is resized: what is selected is kept
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        CompareList(
            data = data,
            options = options,
            bestModelId = bestModelId,
            focusTime = focusTime,
            outdoorPreset = outdoorPreset,
            actions = actions,
            contentPadding = contentPadding,
            isTwoPane = CompareLayout.isTwoPane(maxWidth.value),
            chartHeight = CompareLayout.chartHeight(CompareLayout.isTwoPane(maxWidth.value), maxHeight.value).dp
        )
    }
}

/**
 * @param isTwoPane whether the chart and the table are side by side, rather than one above the other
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
    isTwoPane: Boolean,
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
            val visibleDay = data.dayOffsetAt(hour)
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
    // With two panes, the chart is the first card of the item which follows models
    val chartItemIndex = if (isTwoPane) TWO_PANE_CHART_ITEM_INDEX else CHART_ITEM_INDEX

    // Coming from a notification
    LaunchedEffect(focusTime, data.isEmpty) {
        if (focusTime == null || data.isEmpty) return@LaunchedEffect
        val hour = ((focusTime - currentData.comparison.grid.start) / HOUR_IN_MILLIS).toInt()
        if (hour in currentData.comparison.grid.indices) {
            showHour(hour)
            synchronizer.scrollTo(currentData, currentStep, hour, animate = false)
            listState.scrollToItem(chartItemIndex)
        }
        actions.onFocusHandled()
    }

    val showDay = { offset: Int ->
        selectedDay = offset
        cursorTime = null
        synchronizer.scrollTo(currentData, currentStep, currentData.days[offset].firstIndex, animate = false)
    }
    val showHourInChart = { hour: Int ->
        showHour(hour)
        synchronizer.scrollTo(currentData, currentStep, hour, animate = false)
        scope.launch { listState.animateScrollToItem(chartItemIndex) }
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
    val chartSection: @Composable ColumnScope.() -> Unit = {
        MetricSwitcher(
            selected = options.metric,
            onSelect = actions.onMetricSelect,
            modifier = Modifier.padding(12.dp)
        )
        DayTabs(
            data = data,
            selected = day.offset,
            formatter = formatter,
            onSelect = showDay
        )
        val range = remember(data.days, day.offset) { getChartRange(data, day.offset) }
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
            modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
            height = chartHeight,
            // Like the table, which displays it below temperatures
            showRain = options.secondaryMetric == CompareMetric.PRECIPITATION
        )
    }
    val daysSection: @Composable ColumnScope.() -> Unit = {
        DaysAhead(
            data = data,
            selectedDay = day.offset,
            formatter = formatter,
            onDaySelect = {
                showDay(it)
                scope.launch { listState.animateScrollToItem(chartItemIndex) }
            }
        )
    }
    val rainTimeline = remember(data) { RainTimeline.create(data.comparison) }
    val tableSection: @Composable ColumnScope.() -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp)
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
    val contentWidth = Modifier
        .widthIn(max = CompareLayout.maxContentWidth(isTwoPane).dp)
        .fillMaxWidth()

    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(CardSpacing),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "presets") {
            PresetChips(
                selected = options.preset,
                onSelect = actions.onPresetSelect,
                modifier = contentWidth
            )
        }
        when {
            data.isEmpty -> {
                item(key = "models") {
                    ModelSection(data, bestModelId, actions, contentWidth, onShowDetails = { isShowingDetails = true })
                }
                item(key = "empty") {
                    if (data.isLoading) LoadingContent(isTwoPane) else ErrorContent(data, actions.onRefresh)
                }
            }
            // The chart and the table are next to each other, to see the hour selected in one in the other. What
            // models agree on now is below, as it’s also what the chart starts with.
            isTwoPane -> {
                item(key = "models") {
                    ModelSection(data, bestModelId, actions, contentWidth, onShowDetails = { isShowingDetails = true })
                }
                item(key = "panes") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(CardSpacing),
                        modifier = contentWidth.padding(horizontal = CardSpacing)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(CardSpacing),
                            modifier = Modifier.weight(1f)
                        ) {
                            PaneCard(content = chartSection)
                            PaneCard(content = summarySection)
                            if (rainTimeline != null) {
                                PaneCard {
                                    RainTimelineSection(data, rainTimeline, formatter, cursorHour, showHourInChart)
                                }
                            }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(CardSpacing),
                            modifier = Modifier.weight(1f)
                        ) {
                            PaneCard(content = tableSection)
                            PaneCard(content = daysSection)
                        }
                    }
                }
            }
            else -> {
                item(key = "summary") {
                    CompareCard(content = summarySection)
                }
                item(key = "models") {
                    ModelSection(data, bestModelId, actions, contentWidth, onShowDetails = { isShowingDetails = true })
                }
                item(key = "chart") {
                    CompareCard(content = chartSection)
                }
                item(key = "days") {
                    CompareCard(content = daysSection)
                }
                if (rainTimeline != null) {
                    item(key = "rain") {
                        CompareCard {
                            RainTimelineSection(data, rainTimeline, formatter, cursorHour, showHourInChart)
                        }
                    }
                }
                item(key = "table") {
                    CompareCard(content = tableSection)
                }
            }
        }
        item(key = "attribution") {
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

private const val CHART_ITEM_INDEX = 3
private const val TWO_PANE_CHART_ITEM_INDEX = 2

@Composable
private fun ModelSection(
    data: CompareData,
    bestModelId: String?,
    actions: CompareActions,
    modifier: Modifier = Modifier,
    onShowDetails: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        ModelChips(
            data = data,
            bestModelId = bestModelId,
            onToggle = actions.onModelToggle,
            onShowDetails = onShowDetails,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onShowDetails, modifier = Modifier.padding(end = 8.dp)) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = stringResource(R.string.compare_models_details),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DayTabs(
    data: CompareData,
    selected: Int,
    formatter: CompareFormatter,
    onSelect: (Int) -> Unit,
) {
    PrimaryScrollableTabRow(
        selectedTabIndex = selected,
        edgePadding = 12.dp,
        minTabWidth = 72.dp,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        divider = {}
    ) {
        data.days.forEach { day ->
            Tab(
                selected = day.offset == selected,
                onClick = { onSelect(day.offset) },
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = {
                    Text(
                        text = formatter.day(data.comparison.grid.timeAt(day.firstIndex), day.offset),
                        maxLines = 1
                    )
                }
            )
        }
    }
}

@Composable
internal fun CompareCard(content: @Composable ColumnScope.() -> Unit) {
    PaneCard(
        modifier = Modifier
            .widthIn(max = MaxContentWidth)
            .fillMaxWidth()
            .padding(horizontal = CardSpacing),
        content = content
    )
}

/**
 * Card which takes the width of its pane
 */
@Composable
private fun PaneCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        border = cardBorder(),
        modifier = modifier.fillMaxWidth(),
        content = content
    )
}

/**
 * Has about the same layout as the content, to avoid jumps
 */
@Composable
private fun LoadingContent(isTwoPane: Boolean) {
    if (isTwoPane) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(CardSpacing),
            modifier = Modifier
                .widthIn(max = CompareLayout.MAX_TWO_PANE_WIDTH.dp)
                .fillMaxWidth()
                .padding(horizontal = CardSpacing)
        ) {
            repeat(2) {
                PaneCard(modifier = Modifier.weight(1f)) { LoadingLines() }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(CardSpacing)) {
            CompareCard { Box(modifier = Modifier.height(220.dp)) }
            CompareCard { LoadingLines() }
        }
    }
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
private fun ErrorContent(data: CompareData, onRetry: () -> Unit) {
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
        }
    }
}
