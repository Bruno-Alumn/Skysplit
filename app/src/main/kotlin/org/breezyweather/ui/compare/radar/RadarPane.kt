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

package org.breezyweather.ui.compare.radar

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import breezyweather.domain.weather.model.Wind
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.breezyweather.R
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.domain.radar.RadarCamera
import org.breezyweather.domain.radar.RadarFlight
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.WindStream
import org.breezyweather.domain.radar.WorldPoint
import org.breezyweather.domain.weather.model.getDirection
import org.breezyweather.sources.radar.RadarRepository
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.PaneLayout
import org.breezyweather.ui.compare.components.GlassStyle
import org.breezyweather.ui.compare.components.TwoPanes
import org.breezyweather.ui.compare.components.glass
import org.breezyweather.ui.compare.components.optionalLayerBackdrop
import org.breezyweather.ui.compare.components.rememberGlass
import org.breezyweather.ui.compare.components.rememberOptionalLayerBackdrop
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.rememberCompareFormatter
import kotlin.math.roundToInt

private const val REFRESH_INTERVAL = 5 * 60_000L
private const val LIVE_CHECK_INTERVAL = 30_000L

/**
 * At normal speed
 */
private const val FRAME_DURATION = 420L
private const val LAST_FRAME_DURATION = 1_200L
private const val MAX_FRAME_LOADING_TIME = 8_000L

/**
 * Share of the time of a frame that is spent turning into the next one
 */
private const val CROSSFADE_SHARE = 0.6f

/**
 * When a frame is chosen by hand, in milliseconds
 */
private const val SCRUB_CROSSFADE_DURATION = 120

/**
 * Time it takes to go back to the location, in milliseconds
 */
private const val FLIGHT_DURATION = 450

/**
 * For each level the map zooms out by on the way
 */
private const val FLIGHT_DURATION_PER_LEVEL = 220
private const val FLING_FRICTION = 1.4f

/**
 * In pixels per second
 */
private const val FLING_END_SPEED = 20f

/**
 * Below that, such as in landscape, there is not enough space for the map and everything above it
 */
private val MinPaneHeight = 340.dp
private val MinPaneWidthForSideControls = 560.dp
private val SideControlsWidth = 260.dp
private val MaxControlsWidth = 520.dp
private val PanelShape = RoundedCornerShape(26.dp)
private val ThumbSize = 20.dp

/**
 * Also the size of buttons that are next to it
 */
private val ScrubberHeight = 48.dp

/**
 * Colors used by RainViewer for each range of 5 dBZ, from the beginning to the end of the range. They change abruptly
 * from a range to the next one.
 */
private val RainBands = listOf(
    Color(0xFFCEC087) to Color(0xFFDED097),
    Color(0xFF88DDEE) to Color(0xFF1BAEE2),
    Color(0xFF00A3E0) to Color(0xFF007FB4),
    Color(0xFF0077AA) to Color(0xFF005B8E),
    Color(0xFF005588) to Color(0xFF004768),
    Color(0xFFFFEE00) to Color(0xFFFFB700),
    Color(0xFFFFAA00) to Color(0xFFFF8100),
    Color(0xFFFF4400) to Color(0xFFCD0D00),
    Color(0xFFC10000) to Color(0xFF5D0000),
    Color(0xFFFFAAFF) to Color(0xFFFF81FF),
    Color(0xFFFF77FF) to Color(0xFFFF4EFF)
)
private const val FIRST_BAND_DBZ = 10
private const val DBZ_PER_BAND = 5

/**
 * A number every 10 dBZ, and the unit instead of the last one
 */
private const val BANDS_PER_LABEL = 2
private const val DBZ_UNIT = "dBZ"

/**
 * Where it rains, and where it’s going
 */
@Composable
internal fun RadarPane(
    data: CompareData,
    panes: PaneLayout,
    contentPadding: PaddingValues,
    viewModel: RadarViewModel = viewModel(),
) {
    val formatter = rememberCompareFormatter(data.location)
    val location = remember(data.location.latitude, data.location.longitude) {
        WorldPoint.of(data.location.latitude, data.location.longitude)
    }
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val timeline = viewModel.timeline

    var size by remember { mutableStateOf(IntSize.Zero) }
    val viewport = remember(size, density) { RadarViewport(size, density) }
    var camera by rememberSaveable(location, stateSaver = RadarCameraSaver) {
        mutableStateOf(RadarCamera(location, RadarCamera.DEFAULT_ZOOM))
    }
    var cameraJob by remember { mutableStateOf<Job?>(null) }
    val flingDecay = remember { exponentialDecay<Offset>(FLING_FRICTION, FLING_END_SPEED) }

    // Null for the latest one, which changes when time goes by
    var selectedTime by rememberSaveable { mutableStateOf<Long?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    val speed = viewModel.playbackSpeed
    // Many tiles are needed for the animation, so wait until the user asks for it
    var isAnimationNeeded by rememberSaveable { mutableStateOf(false) }
    val isWindVisible = viewModel.isWindVisible
    val frameIndex = timeline?.let {
        it.frames.indexOfFirst { frame -> frame.time == selectedTime }.takeIf { index -> index >= 0 } ?: it.latestIndex
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh()
                delay(REFRESH_INTERVAL)
            }
        }
    }
    // An image must not be displayed as the current one forever if there is no new one
    var isLive by remember { mutableStateOf(true) }
    LaunchedEffect(lifecycleOwner, timeline) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (timeline != null) {
                isLive = timeline.isLive(System.currentTimeMillis())
                delay(LIVE_CHECK_INTERVAL)
            }
        }
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { isPlaying = false }
    }

    // Only changes when other tiles are needed, not each time the map moves
    val radarTiles by remember(viewport, location) {
        derivedStateOf { viewport.getRadarTiles(camera).map { it.id } }
    }

    fun getRadarUrls(timeline: RadarTimeline, index: Int) = radarTiles.map {
        timeline.getTileUrl(timeline.frames[index], it)
    }

    val loadedFrames by remember(timeline, viewport, location) {
        derivedStateOf {
            // Computed again when a tile is available
            viewModel.tileVersion
            if (timeline != null) {
                timeline.frames.indices.map { viewModel.areLoaded(getRadarUrls(timeline, it)) }
            } else {
                emptyList()
            }
        }
    }

    val currentFrameIndex by rememberUpdatedState(frameIndex)
    LaunchedEffect(viewport, timeline, viewModel.hasTimelineError, location) {
        snapshotFlow {
            val mapUrls = viewport.getMapTiles(camera).map { RadarRepository.getMapTileUrl(it.id) }
            // From the one being displayed, as it’s the order in which they will be needed
            val frames = if (timeline != null) {
                timeline.getLoadingOrder(currentFrameIndex ?: timeline.latestIndex).map { getRadarUrls(timeline, it) }
            } else {
                emptyList()
            }
            // Until the animation is needed, other frames are only taken if they are still on the device
            val needed = if (isAnimationNeeded) frames.size else 1
            (mapUrls + frames.take(needed).flatten()) to frames.drop(needed).flatten()
        }.collect { (urls, optionalUrls) -> viewModel.requestTiles(urls, optionalUrls) }
    }

    LaunchedEffect(isPlaying, speed, timeline, viewport, location) {
        if (!isPlaying || timeline == null) return@LaunchedEffect
        var index = currentFrameIndex ?: return@LaunchedEffect
        while (true) {
            val next = (index + 1) % timeline.frames.size
            // While the current one is displayed, so that the next one comes without a jolt
            viewModel.prepareTiles(getRadarUrls(timeline, next))
            delay((if (index == timeline.frames.lastIndex) LAST_FRAME_DURATION else FRAME_DURATION) / speed)
            // Better to be slow than to see rain blinking
            withTimeoutOrNull(MAX_FRAME_LOADING_TIME) {
                while (!viewModel.areSettled(getRadarUrls(timeline, next))) delay(50)
            }
            selectedTime = timeline.frames[next].time
            // The current one is only known once it’s displayed
            index = next
        }
    }

    fun moveTo(animationSpec: AnimationSpec<Float> = spring(), target: (progress: Float) -> RadarCamera) {
        cameraJob?.cancel()
        cameraJob = scope.launch {
            animate(0f, 1f, animationSpec = animationSpec) { progress, _ -> camera = target(progress) }
        }
    }

    fun zoomBy(levels: Double, focus: Offset = Offset.Zero) {
        val start = camera
        // Always stop at a level where the map is sharp
        val zoom = (start.zoom + levels).roundToInt().toDouble()
        moveTo { progress ->
            start.zoomTo(
                zoom = start.zoom + (zoom - start.zoom) * progress,
                focusX = focus.x.toDouble(),
                focusY = focus.y.toDouble(),
                tileSize = viewport.tileSize
            )
        }
    }

    /**
     * The map keeps moving for a while when it’s thrown
     */
    fun fling(velocity: Offset) {
        cameraJob?.cancel()
        cameraJob = scope.launch {
            var travelled = Offset.Zero
            AnimationState(Offset.VectorConverter, Offset.Zero, velocity).animateDecay(flingDecay) {
                val step = value - travelled
                travelled = value
                camera = camera.panBy(step.x.toDouble(), step.y.toDouble(), viewport.tileSize)
            }
        }
    }

    fun centerOnLocation() {
        val start = camera
        // When it’s already there, it’s to get back to the initial zoom
        val zoom = if (start.isCenteredOn(location, viewport.tileSize)) RadarCamera.DEFAULT_ZOOM else start.zoom
        val flight = RadarFlight(start, location, zoom, viewport.longestSide, viewport.tileSize)
        val duration = FLIGHT_DURATION + (FLIGHT_DURATION_PER_LEVEL * flight.dip).roundToInt()
        moveTo(tween(duration, easing = FastOutSlowInEasing)) { flight.cameraAt(it.toDouble()) }
    }

    val wind = data.comparison.consensus.firstOrNull()
    val windSpeed = wind?.get(CompareMetric.WIND)?.median
    val windDirection = wind?.windDirection
    val windStream = remember(windDirection, windSpeed) {
        if (windDirection != null && windSpeed != null) {
            WindStream(windDirection, windSpeed).takeUnless { it.isCalm }
        } else {
            null
        }
    }
    val isDark = isDarkTheme
    val mapBackdrop = rememberOptionalLayerBackdrop()
    val glass = rememberGlass(mapBackdrop, elevated = true)
    val flatGlass = rememberGlass(backdrop = null, elevated = false)
    val isTabletop = panes.kind == PaneLayout.Kind.TABLETOP
    val bottomPadding = contentPadding.calculateBottomPadding()
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isShort = (if (isTabletop) panes.firstSize.dp else maxHeight - bottomPadding) < MinPaneHeight
        val hasSideControls = !isTabletop && isShort && maxWidth >= MinPaneWidthForSideControls
        val controls = @Composable { modifier: Modifier ->
            PlaybackPanel(
                timeline = timeline,
                index = frameIndex ?: 0,
                loadedFrames = { loadedFrames },
                isLive = isLive,
                isPlaying = isPlaying,
                speed = speed,
                formatter = formatter,
                glass = if (hasSideControls || isTabletop) flatGlass else glass,
                hasLegend = !isShort || hasSideControls || isTabletop,
                onPlayingChange = {
                    isPlaying = it
                    isAnimationNeeded = true
                },
                onSpeedChange = { viewModel.playbackSpeed = it },
                onSelect = { index ->
                    isPlaying = false
                    isAnimationNeeded = true
                    selectedTime = timeline?.frames?.get(index)?.time.takeIf { index != timeline?.latestIndex }
                },
                modifier = modifier
            )
        }
        val map = @Composable { modifier: Modifier ->
            // From edge to edge, and below tabs
            Box(modifier = modifier.clipToBounds()) {
                Box(modifier = Modifier.fillMaxSize().optionalLayerBackdrop(mapBackdrop)) {
                    RadarMap(
                        timeline = timeline,
                        tileVersion = { viewModel.tileVersion },
                        getTile = viewModel::getTile,
                        camera = { camera },
                        onGestureStart = { cameraJob?.cancel() },
                        onCameraChange = {
                            cameraJob?.cancel()
                            camera = it
                        },
                        onFling = { fling(it) },
                        onZoomIn = { zoomBy(1.0, it) },
                        viewport = viewport,
                        onSizeChange = { size = it },
                        frame = frameIndex?.let { timeline.frames[it] },
                        crossfadeDuration = if (isPlaying) {
                            (FRAME_DURATION * CROSSFADE_SHARE / speed).roundToInt()
                        } else {
                            SCRUB_CROSSFADE_DURATION
                        },
                        location = location,
                        windDirection = windDirection,
                        isDark = isDark,
                        accentColor = MaterialTheme.colorScheme.primary,
                        description = stringResource(
                            R.string.radar_map_description,
                            data.location.getPlace(LocalContext.current)
                        ),
                        modifier = Modifier.fillMaxSize()
                    )
                    if (isWindVisible && windStream != null) {
                        RadarWindOverlay(
                            camera = { camera },
                            viewport = viewport,
                            location = location,
                            stream = windStream,
                            isDark = isDark,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }

                // Shared top row so badges and map buttons never overlap on narrow screens or large fonts
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp)
                    ) {
                        if (timeline != null && frameIndex != null) {
                            FrameBadge(timeline, frameIndex, isLive, formatter, glass)
                        }
                        if (windSpeed != null) {
                            WindBadge(
                                speed = formatter.measure(CompareMetric.WIND, windSpeed),
                                direction = windDirection,
                                glass = glass
                            )
                        }
                    }
                    MapButtons(
                        isCompact = isShort,
                        isWindVisible = isWindVisible.takeIf { windStream != null },
                        glass = glass,
                        onZoomIn = { zoomBy(1.0) },
                        onZoomOut = { zoomBy(-1.0) },
                        onCenter = { centerOnLocation() },
                        onWindVisibleChange = { viewModel.isWindVisible = it }
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(
                            bottom = if (isTabletop || hasSideControls) 12.dp else (bottomPadding - 8.dp).coerceAtLeast(0.dp)
                        )
                ) {
                    if (timeline != null && (viewModel.hasTileError || (viewModel.hasTimelineError && !isLive))) {
                        RadarError(
                            message = stringResource(
                                if (viewModel.hasTileError) R.string.radar_error_tiles else R.string.radar_error
                            ),
                            onRetry = viewModel::retry,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                    Attribution(glass)
                    if (!hasSideControls && !isTabletop) {
                        controls(
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .widthIn(max = MaxControlsWidth)
                                .fillMaxWidth()
                        )
                    }
                }

                if (timeline == null) {
                    if (viewModel.hasTimelineError) {
                        RadarError(
                            message = stringResource(R.string.radar_error),
                            onRetry = viewModel::retry,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                }
            }
        }
        if (isTabletop) {
            // The map stands up, and fingers stay below the hinge
            TwoPanes(
                layout = panes,
                first = { map(Modifier.fillMaxSize()) },
                second = {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = bottomPadding)
                    ) {
                        controls(Modifier.widthIn(max = MaxControlsWidth).fillMaxWidth())
                    }
                }
            )
        } else if (hasSideControls) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                map(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.padding(end = 12.dp).width(SideControlsWidth))
            }
        } else {
            map(Modifier.fillMaxSize())
        }
    }
}

/**
 * Such as “15:40 · Now”
 */
@Composable
private fun FrameBadge(
    timeline: RadarTimeline,
    index: Int,
    isLive: Boolean,
    formatter: CompareFormatter,
    glass: GlassStyle,
) {
    val isLatest = index == timeline.latestIndex
    MapBadge(glass) {
        Text(
            text = formatter.time(timeline.frames[index].time),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
        if (isLatest && isLive) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
        Text(
            text = getFrameName(timeline, index, isLive),
            style = MaterialTheme.typography.labelMedium,
            color = if (isLatest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
@ReadOnlyComposable
private fun getFrameName(timeline: RadarTimeline, index: Int, isLive: Boolean): String {
    val offset = timeline.offsetInMinutes(index)
    return when {
        timeline.frames[index].isForecast -> stringResource(R.string.radar_forecast, offset)
        index != timeline.latestIndex -> stringResource(R.string.radar_past, -offset)
        isLive -> stringResource(R.string.radar_now)
        else -> stringResource(R.string.radar_latest)
    }
}

/**
 * @param direction where the wind comes from, in degrees
 */
@Composable
private fun WindBadge(speed: String, direction: Double?, glass: GlassStyle) {
    val context = LocalContext.current
    val description = listOfNotNull(
        stringResource(R.string.radar_wind_description, speed),
        direction?.let { Wind(degree = it).getDirection(context, short = false) }
            ?.let { stringResource(R.string.wind_origin, it) }
    ).joinToString(stringResource(org.breezyweather.unit.R.string.locale_separator))
    MapBadge(glass, modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
        if (direction != null) {
            Icon(
                painter = painterResource(R.drawable.ic_arrow_upward_alt),
                contentDescription = null,
                modifier = Modifier
                    .size(18.dp)
                    .rotate((direction + 180).toFloat())
            )
        } else {
            Icon(painterResource(R.drawable.ic_wind), contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Text(
            text = speed,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MapBadge(glass: GlassStyle, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .glass(glass, CircleShape)
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        content()
    }
}

/**
 * @param isCompact when there is not enough height for all of them
 * @param isWindVisible null if there is no wind to display
 */
@Composable
private fun MapButtons(
    isCompact: Boolean,
    isWindVisible: Boolean?,
    glass: GlassStyle,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onCenter: () -> Unit,
    onWindVisibleChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val zoomIn = @Composable {
        MapButton(rememberVectorPainter(Icons.Default.Add), stringResource(R.string.radar_zoom_in), glass, onZoomIn)
    }
    val zoomOut = @Composable {
        MapButton(
            rememberVectorPainter(Icons.Default.Remove),
            stringResource(R.string.radar_zoom_out),
            glass,
            onZoomOut
        )
    }
    val center = @Composable {
        MapButton(
            rememberVectorPainter(Icons.Default.MyLocation),
            stringResource(R.string.radar_center),
            glass,
            onCenter
        )
    }
    val wind = @Composable {
        if (isWindVisible != null) {
            MapButton(
                icon = painterResource(R.drawable.ic_wind),
                description = stringResource(R.string.wind),
                glass = glass,
                onClick = { onWindVisibleChange(!isWindVisible) },
                isSelected = isWindVisible
            )
        }
    }
    val spacing = Arrangement.spacedBy(8.dp)
    Column(verticalArrangement = spacing, horizontalAlignment = Alignment.End, modifier = modifier) {
        if (isCompact) {
            Row(horizontalArrangement = spacing) {
                zoomIn()
                zoomOut()
            }
            Row(horizontalArrangement = spacing) {
                wind()
                center()
            }
        } else {
            zoomIn()
            zoomOut()
            center()
            wind()
        }
    }
}

/**
 * @param isSelected null if it’s not something that is enabled or disabled
 */
@Composable
private fun MapButton(
    icon: Painter,
    description: String,
    glass: GlassStyle,
    onClick: () -> Unit,
    isSelected: Boolean? = null,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .glass(glass, CircleShape)
            .then(
                if (isSelected != null) {
                    Modifier.toggleable(value = isSelected, role = Role.Switch, onValueChange = { onClick() })
                } else {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                }
            )
    ) {
        Icon(
            painter = icon,
            contentDescription = description,
            tint = when (isSelected) {
                true -> MaterialTheme.colorScheme.primary
                false -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                null -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

/**
 * Mandatory for both of them
 */
@Composable
private fun Attribution(glass: GlassStyle, modifier: Modifier = Modifier) {
    Text(
        text = buildAnnotatedString {
            withLink(LinkAnnotation.Url("https://www.openstreetmap.org/copyright")) {
                append(stringResource(R.string.radar_attribution_map))
            }
            append(" · ")
            withLink(LinkAnnotation.Url("https://www.rainviewer.com/")) { append("RainViewer") }
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .glass(glass, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun RadarError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text(text = message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.compare_retry)) }
    }
}

/**
 * Everything to choose the image of the radar, and to understand its colors
 *
 * @param loadedFrames whether each frame can be displayed at once. Read when drawing.
 */
@Composable
private fun PlaybackPanel(
    timeline: RadarTimeline?,
    index: Int,
    loadedFrames: () -> List<Boolean>,
    isLive: Boolean,
    isPlaying: Boolean,
    speed: Int,
    formatter: CompareFormatter,
    glass: GlassStyle,
    hasLegend: Boolean,
    onPlayingChange: (Boolean) -> Unit,
    onSpeedChange: (Int) -> Unit,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasFrames = timeline != null && timeline.frames.size > 1
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .glass(glass, PanelShape)
            // Otherwise the map that is below would move when missing a button
            .pointerInput(Unit) {}
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        // Buttons are in front of the line, not of what is below it
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            FilledIconButton(
                onClick = { onPlayingChange(!isPlaying) },
                enabled = hasFrames,
                modifier = Modifier.size(ScrubberHeight)
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) R.string.radar_pause else R.string.radar_play)
                )
            }
            FrameScrubber(
                timeline = timeline,
                index = index,
                loadedFrames = loadedFrames,
                isLive = isLive,
                formatter = formatter,
                onSelect = onSelect,
                modifier = Modifier.weight(1f)
            )
            SpeedButton(speed = speed, isEnabled = hasFrames, onSpeedChange = onSpeedChange)
        }
        if (hasLegend) {
            Legend(modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/**
 * Line with a dot for each frame, which is brighter once the frame is loaded
 */
@Composable
private fun FrameScrubber(
    timeline: RadarTimeline?,
    index: Int,
    loadedFrames: () -> List<Boolean>,
    isLive: Boolean,
    formatter: CompareFormatter,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lastIndex = timeline?.frames?.lastIndex ?: 0
    val isEnabled = lastIndex > 0
    val description = stringResource(R.string.radar_timeline)
    val state = timeline?.let {
        listOf(formatter.time(it.frames[index].time), getFrameName(it, index, isLive))
            .joinToString(stringResource(org.breezyweather.unit.R.string.locale_separator))
    }
    val activeColor = MaterialTheme.colorScheme.primary
    val onActiveColor = MaterialTheme.colorScheme.onPrimary
    val contentColor = MaterialTheme.colorScheme.onSurface

    val isDark = isDarkTheme
    val steps = (lastIndex - 1).coerceAtLeast(0)
    val range = 0f..lastIndex.coerceAtLeast(1).toFloat()
    // The only way to draw the thumb and the track ourselves
    val sliderState = remember(steps, range) { SliderState(index.toFloat(), steps, range) }
    LaunchedEffect(index, sliderState) {
        if (sliderState.value.roundToInt() != index) {
            sliderState.value = index.toFloat()
        }
    }

    Column(modifier = modifier) {
        Slider(
            state = sliderState,
            onValueChange = { value ->
                // Also called when it didn’t move enough to reach another image
                value.roundToInt().let { if (it != index) onSelect(it) }
            },
            enabled = isEnabled,
            thumb = {
                // Looks like the location pin on the map, keeping crisp contrast on both light and dark themes
                val thumbCenter = when {
                    !isEnabled -> contentColor.copy(alpha = 0.3f)
                    isDark -> Color(0xFF0D1014)
                    else -> activeColor
                }
                Box(
                    modifier = Modifier
                        .size(ThumbSize)
                        .shadow(2.dp, CircleShape)
                        .background(Color.White, CircleShape)
                        .padding(5.dp)
                        .background(thumbCenter, CircleShape)
                )
            },
            track = {
                // As wide as the way of the middle of the thumb
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ThumbSize)
                ) {
                    val isRtl = layoutDirection == LayoutDirection.Rtl

                    fun positionOf(share: Float) = Offset(size.width * (if (isRtl) 1 - share else share), center.y)

                    val strokeWidth = 4.dp.toPx()
                    drawLine(
                        color = contentColor.copy(alpha = 0.16f),
                        start = positionOf(0f),
                        end = positionOf(1f),
                        strokeWidth = strokeWidth,
                        cap = StrokeCap.Round
                    )
                    if (!isEnabled || timeline == null) return@Canvas
                    drawLine(
                        color = activeColor,
                        start = positionOf(0f),
                        end = positionOf(index.toFloat() / lastIndex),
                        strokeWidth = strokeWidth,
                        cap = StrokeCap.Round
                    )
                    val loaded = loadedFrames()
                    for (frame in 0..lastIndex) {
                        drawCircle(
                            color = when {
                                frame <= index -> onActiveColor.copy(alpha = 0.7f)
                                loaded.getOrElse(frame) { false } -> contentColor.copy(alpha = 0.8f)
                                else -> contentColor.copy(alpha = 0.28f)
                            },
                            // What is after it is a forecast
                            radius = (if (frame == timeline.latestIndex) 2.5.dp else 1.5.dp).toPx(),
                            center = positionOf(frame.toFloat() / lastIndex)
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(ScrubberHeight)
                .semantics {
                    contentDescription = description
                    if (state != null) stateDescription = state
                }
        )
        if (timeline != null) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
            ) {
                Text(
                    text = formatter.time(timeline.frames.first().time),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatter.time(timeline.frames.last().time),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

/**
 * Goes from a speed to the next one
 */
@Composable
private fun SpeedButton(speed: Int, isEnabled: Boolean, onSpeedChange: (Int) -> Unit) {
    val contentColor = MaterialTheme.colorScheme.onSurface
    // “2×” alone says nothing when it’s read aloud
    val description = stringResource(R.string.radar_speed)
    val state = if (speed == RadarPreferences.DEFAULT_SPEED) {
        stringResource(R.string.radar_speed_normal)
    } else {
        stringResource(R.string.radar_speed_multiple, speed)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(ScrubberHeight)
            .clip(CircleShape)
            .background(contentColor.copy(alpha = 0.08f))
            .clickable(
                enabled = isEnabled,
                onClickLabel = stringResource(R.string.radar_speed_change),
                role = Role.Button
            ) {
                onSpeedChange(RadarPreferences.nextSpeed(speed))
            }
            .semantics {
                contentDescription = description
                stateDescription = state
            }
    ) {
        Text(
            text = stringResource(R.string.radar_speed_label, speed),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = contentColor.copy(alpha = if (isEnabled) 1f else 0.38f),
            // Said by the button
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}

/**
 * What colors of the radar mean, in dBZ: the more the radar gets back, the more it rains
 */
@Composable
private fun Legend(modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    // Has to fit in the bar whatever the size of the text is
    val labelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = with(LocalDensity.current) { 10.dp.toSp() },
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = stringResource(R.string.radar_light_rain),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .widthIn(min = 60.dp)
                .height(16.dp)
                .clip(CircleShape)
        ) {
            val isRtl = layoutDirection == LayoutDirection.Rtl
            val bandWidth = size.width / RainBands.size
            val maxPadding = 7.dp.toPx()

            // Light rain is next to the word that says it, wherever it is
            fun mirror(left: Float, width: Float) = if (isRtl) size.width - left - width else left

            RainBands.forEachIndexed { band, (start, end) ->
                val left = mirror(band * bandWidth, bandWidth)
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = if (isRtl) listOf(end, start) else listOf(start, end),
                        startX = left,
                        endX = left + bandWidth
                    ),
                    topLeft = Offset(left, 0f),
                    // No gap between two of them because of rounding
                    size = Size(bandWidth + 1, size.height)
                )
            }
            for (band in RainBands.indices step BANDS_PER_LABEL) {
                val isLast = band + BANDS_PER_LABEL >= RainBands.size
                val text = if (isLast) DBZ_UNIT else (FIRST_BAND_DBZ + band * DBZ_PER_BAND).toString()
                val layout = textMeasurer.measure(text, labelStyle)
                val width = layout.size.width.toFloat()
                // Must not reach the next band, on which it may be unreadable. On a small screen, colors are enough.
                val available = if (isLast) BANDS_PER_LABEL * bandWidth else bandWidth
                if (width > available) continue
                val padding = minOf(maxPadding, (available - width) / 2)
                drawText(
                    textLayoutResult = layout,
                    color = if (RainBands[band].first.luminance() > 0.3f) Color.Black else Color.White,
                    topLeft = Offset(
                        x = mirror(if (isLast) size.width - padding - width else band * bandWidth + padding, width),
                        y = (size.height - layout.size.height) / 2
                    )
                )
            }
        }
        Text(
            text = stringResource(R.string.radar_heavy_rain),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
