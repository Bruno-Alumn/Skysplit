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

import androidx.compose.animation.core.animate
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.IntSize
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
import org.breezyweather.domain.radar.RadarTimeline
import org.breezyweather.domain.radar.WorldPoint
import org.breezyweather.domain.weather.model.getDirection
import org.breezyweather.sources.radar.RadarRepository
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.MaxContentWidth
import org.breezyweather.ui.compare.isDarkTheme
import org.breezyweather.ui.compare.rememberCompareFormatter
import kotlin.math.roundToInt

private const val REFRESH_INTERVAL = 5 * 60_000L
private const val LIVE_CHECK_INTERVAL = 30_000L
private const val FRAME_DURATION = 350L
private const val LAST_FRAME_DURATION = 1_200L
private const val MAX_FRAME_LOADING_TIME = 8_000L

/**
 * Below that, such as in landscape, there is not enough space for the map and everything below it
 */
private val MinPaneHeight = 340.dp
private val MinPaneWidthForSideControls = 560.dp
private val SideControlsWidth = 260.dp

/**
 * Colors used by RainViewer, from light to heavy rain
 */
private val RainColors = listOf(
    Color(0xFFCEC087),
    Color(0xFF88DDEE),
    Color(0xFF00A3E0),
    Color(0xFF0077AA),
    Color(0xFF005588),
    Color(0xFFFFEE00),
    Color(0xFFFFAA00),
    Color(0xFFFF4400),
    Color(0xFFC10000)
)

/**
 * Where it rains, and where it’s going
 */
@Composable
internal fun RadarPane(
    data: CompareData,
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

    // Null for the latest one, which changes when time goes by
    var selectedTime by rememberSaveable { mutableStateOf<Long?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    // Many tiles are needed for the animation, so wait until the user asks for it
    var isAnimationNeeded by rememberSaveable { mutableStateOf(false) }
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

    fun getRadarUrls(timeline: RadarTimeline, index: Int) = viewport.getRadarTiles(camera).map {
        timeline.getTileUrl(timeline.frames[index], it.id)
    }

    val currentFrameIndex by rememberUpdatedState(frameIndex)
    LaunchedEffect(viewport, timeline, viewModel.hasTimelineError, location) {
        snapshotFlow {
            val indices = when {
                timeline == null -> emptyList()
                // From the one being displayed, as it’s the order in which they will be needed
                isAnimationNeeded -> timeline.frames.indices.map {
                    (it + (currentFrameIndex ?: 0)) % timeline.frames.size
                }
                else -> listOfNotNull(currentFrameIndex)
            }
            viewport.getMapTiles(camera).map { RadarRepository.getMapTileUrl(it.id) } +
                indices.flatMap { getRadarUrls(timeline!!, it) }
        }.collect { viewModel.requestTiles(it) }
    }

    LaunchedEffect(isPlaying, timeline, viewport, location) {
        if (!isPlaying || timeline == null) return@LaunchedEffect
        var index = currentFrameIndex ?: return@LaunchedEffect
        while (true) {
            delay(if (index == timeline.frames.lastIndex) LAST_FRAME_DURATION else FRAME_DURATION)
            val next = (index + 1) % timeline.frames.size
            // Better to be slow than to see rain blinking
            withTimeoutOrNull(MAX_FRAME_LOADING_TIME) {
                while (!viewModel.areSettled(getRadarUrls(timeline, next))) delay(50)
            }
            selectedTime = timeline.frames[next].time
            // The current one is only known once it’s displayed
            index = next
        }
    }

    fun moveTo(target: (progress: Float) -> RadarCamera) {
        cameraJob?.cancel()
        cameraJob = scope.launch { animate(0f, 1f) { progress, _ -> camera = target(progress) } }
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

    val wind = data.comparison.consensus.firstOrNull()
    val isDark = isDarkTheme
    BoxWithConstraints(
        modifier = Modifier
            .widthIn(max = MaxContentWidth)
            .fillMaxSize()
            .padding(horizontal = 12.dp)
            .padding(contentPadding)
    ) {
        val isShort = maxHeight < MinPaneHeight
        val map = @Composable { modifier: Modifier ->
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(24.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
            ) {
                RadarMap(
                    viewModel = viewModel,
                    camera = { camera },
                    onCameraChange = {
                        cameraJob?.cancel()
                        camera = it
                    },
                    onZoomIn = { zoomBy(1.0, it) },
                    viewport = viewport,
                    onSizeChange = { size = it },
                    frame = frameIndex?.let { timeline.frames[it] },
                    location = location,
                    windDirection = wind?.windDirection,
                    isDark = isDark,
                    accentColor = MaterialTheme.colorScheme.primary,
                    description = stringResource(
                        R.string.radar_map_description,
                        data.location.getPlace(LocalContext.current)
                    ),
                    modifier = Modifier.fillMaxSize()
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    if (timeline != null && frameIndex != null) FrameBadge(timeline, frameIndex, isLive, formatter)
                    wind?.get(CompareMetric.WIND)?.let {
                        WindBadge(
                            speed = formatter.measure(CompareMetric.WIND, it.median),
                            direction = wind.windDirection
                        )
                    }
                }
                val buttons = @Composable {
                    MapButton(Icons.Default.Add, stringResource(R.string.radar_zoom_in)) { zoomBy(1.0) }
                    MapButton(Icons.Default.Remove, stringResource(R.string.radar_zoom_out)) { zoomBy(-1.0) }
                    MapButton(Icons.Default.MyLocation, stringResource(R.string.radar_center)) {
                        val start = camera
                        // The shortest way may be through the 180th meridian
                        val (x, y) = start.offsetOf(location, viewport.tileSize)
                        moveTo { start.panBy(-x * it, -y * it, viewport.tileSize) }
                    }
                }
                val buttonsModifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                if (isShort) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = buttonsModifier) { buttons() }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = buttonsModifier) { buttons() }
                }
                Attribution(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                )

                when {
                    timeline == null && viewModel.hasTimelineError -> RadarError(
                        message = stringResource(R.string.radar_error),
                        onRetry = viewModel::retry,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    timeline == null -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    viewModel.hasTileError || (viewModel.hasTimelineError && !isLive) -> RadarError(
                        message = stringResource(
                            if (viewModel.hasTileError) R.string.radar_error_tiles else R.string.radar_error
                        ),
                        onRetry = viewModel::retry,
                        modifier = Modifier
                            .align(if (isShort) Alignment.Center else Alignment.BottomCenter)
                            .padding(bottom = if (isShort) 0.dp else 40.dp)
                    )
                }
            }
        }
        val controls = @Composable {
            FrameSelector(
                timeline = timeline,
                index = frameIndex ?: 0,
                isLive = isLive,
                isPlaying = isPlaying,
                formatter = formatter,
                onPlayingChange = {
                    isPlaying = it
                    isAnimationNeeded = true
                },
                onSelect = { index ->
                    isPlaying = false
                    isAnimationNeeded = true
                    selectedTime = timeline?.frames?.get(index)?.time.takeIf { index != timeline?.latestIndex }
                }
            )
            Legend()
        }
        if (isShort && maxWidth >= MinPaneWidthForSideControls) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                map(Modifier.weight(1f).fillMaxHeight())
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.width(SideControlsWidth)
                ) {
                    controls()
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                map(Modifier.weight(1f).fillMaxWidth())
                controls()
            }
        }
    }
}

/**
 * Such as “15:40 · Now”
 */
@Composable
private fun FrameBadge(timeline: RadarTimeline, index: Int, isLive: Boolean, formatter: CompareFormatter) {
    MapBadge {
        Text(
            text = formatter.time(timeline.frames[index].time),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
        )
        Text(
            text = getFrameName(timeline, index, isLive),
            style = MaterialTheme.typography.labelMedium,
            color = if (index == timeline.latestIndex) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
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
private fun WindBadge(speed: String, direction: Double?) {
    val context = LocalContext.current
    val description = listOfNotNull(
        stringResource(R.string.radar_wind_description, speed),
        direction?.let { Wind(degree = it).getDirection(context, short = false) }
            ?.let { stringResource(R.string.wind_origin, it) }
    ).joinToString(stringResource(org.breezyweather.unit.R.string.locale_separator))
    MapBadge(modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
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
        Text(text = speed, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun MapBadge(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        content()
    }
}

@Composable
private fun MapButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * Mandatory for both of them
 */
@Composable
private fun Attribution(modifier: Modifier = Modifier) {
    Text(
        text = buildAnnotatedString {
            withLink(LinkAnnotation.Url("https://www.openstreetmap.org/copyright")) {
                append("© OpenStreetMap contributors")
            }
            append(" · ")
            withLink(LinkAnnotation.Url("https://www.rainviewer.com/")) { append("RainViewer") }
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun RadarError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text(text = message, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.compare_retry)) }
    }
}

@Composable
private fun FrameSelector(
    timeline: RadarTimeline?,
    index: Int,
    isLive: Boolean,
    isPlaying: Boolean,
    formatter: CompareFormatter,
    onPlayingChange: (Boolean) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val lastIndex = timeline?.frames?.lastIndex ?: 0
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        FilledIconButton(
            onClick = { onPlayingChange(!isPlaying) },
            enabled = lastIndex > 0,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.radar_pause else R.string.radar_play)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            val description = stringResource(R.string.radar_timeline)
            val state = timeline?.let { "${formatter.time(it.frames[index].time)}, ${getFrameName(it, index, isLive)}" }
            Slider(
                value = index.toFloat(),
                onValueChange = { value ->
                    // Also called when it didn’t move enough to reach another image
                    value.roundToInt().let { if (it != index) onSelect(it) }
                },
                valueRange = 0f..lastIndex.coerceAtLeast(1).toFloat(),
                steps = (lastIndex - 1).coerceAtLeast(0),
                enabled = lastIndex > 0,
                modifier = Modifier.semantics {
                    contentDescription = description
                    if (state != null) stateDescription = state
                }
            )
            if (timeline != null) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    listOf(timeline.frames.first(), timeline.frames.last()).forEach {
                        Text(
                            text = formatter.time(it.time),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Legend() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
    ) {
        Text(
            text = stringResource(R.string.radar_light_rain),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(6.dp)
                .clip(CircleShape)
                .background(Brush.horizontalGradient(RainColors))
        )
        Text(
            text = stringResource(R.string.radar_heavy_rain),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
