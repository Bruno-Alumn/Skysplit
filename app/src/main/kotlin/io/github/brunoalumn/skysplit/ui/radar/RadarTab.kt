package io.github.brunoalumn.skysplit.ui.radar

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.Backdrop
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.ui.glass.GlassPill
import io.github.brunoalumn.skysplit.ui.glass.GlassSurface
import io.github.brunoalumn.skysplit.ui.glass.captureGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.rememberOptionalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val DefaultFallbackGeo = GeoPoint(latitude = 48.8566, longitude = 2.3522)

private val RainScaleSwatches = listOf(
    "Light" to Color(0xFF7CC4FF),
    "Mod" to Color(0xFF2E86DE),
    "Heavy" to Color(0xFF1F4FA3),
    "Storm" to Color(0xFFE05A47),
)

@Composable
fun RadarTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    isTabletop: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val activeCity = state.activeCity
    val cityGeo = remember(activeCity?.latitude, activeCity?.longitude) {
        activeCity?.let { GeoPoint(it.latitude, it.longitude) }
    }
    var cameraCenter by remember { mutableStateOf(cityGeo ?: DefaultFallbackGeo) }
    var cameraZoom by remember { mutableFloatStateOf(RadarMath.DEFAULT_ZOOM) }
    val zoomAnim = remember { Animatable(RadarMath.DEFAULT_ZOOM) }

    // Recenter when user selects a different city.
    LaunchedEffect(activeCity?.id, activeCity?.latitude, activeCity?.longitude) {
        if (cityGeo != null) {
            cameraCenter = cityGeo
        }
    }

    // Trigger initial radar fetch when entering tab without frames.
    LaunchedEffect(state.radarState.frames.isEmpty(), state.radarState.isLoading, state.radarState.errorMessage) {
        if (state.radarState.frames.isEmpty() && !state.radarState.isLoading && state.radarState.errorMessage == null) {
            actions.refreshRadar()
        }
    }

    // Battery-efficient playback loop: pauses automatically when lifecycle drops below RESUMED.
    val latestRadarState by rememberUpdatedState(state.radarState)
    LaunchedEffect(
        lifecycleOwner,
        state.radarState.isPlaying,
        state.radarState.playbackSpeed,
        state.radarState.frames.size,
    ) {
        if (!state.radarState.isPlaying || state.radarState.frames.size < 2) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val current = latestRadarState
                val count = current.frames.size
                if (!current.isPlaying || count < 2) break
                val isLast = current.activeFrameIndex >= count - 1
                val stepDelayMs = when {
                    isLast -> 1100L
                    current.playbackSpeed >= 2 -> 380L
                    else -> 720L
                }
                delay(stepDelayMs)
                val nextIndex = (latestRadarState.activeFrameIndex + 1) % count
                actions.seekRadarFrame(nextIndex)
            }
        }
    }

    val use24Hour = remember(state.settings.clockFormat, context) {
        when (state.settings.clockFormat) {
            ClockFormat.H24 -> true
            ClockFormat.H12 -> false
            ClockFormat.SYSTEM -> DateFormat.is24HourFormat(context)
        }
    }

    val timestampLabel = remember(
        state.radarState.frames,
        state.radarState.activeFrameIndex,
        activeCity?.timeZoneId,
        use24Hour,
    ) {
        RadarMath.formatRadarTimestamp(
            frames = state.radarState.frames,
            activeIndex = state.radarState.activeFrameIndex,
            nowMillis = System.currentTimeMillis(),
            timeZoneId = activeCity?.timeZoneId ?: "UTC",
            use24Hour = use24Hour,
        )
    }

    val windSpeedMs = state.radarState.windSpeedMs ?: state.comparisonData?.current?.windSpeedMs?.median
    val windDirectionDeg = state.radarState.windDirectionDeg ?: state.comparisonData?.current?.windDirectionDeg

    val tileDrawSizePx = with(density) { RadarMath.BASE_TILE_DP.dp.toPx() }

    fun animateZoomBy(delta: Float, focalX: Float = 0f, focalY: Float = 0f) {
        val startCenter = cameraCenter
        val startZoom = cameraZoom
        val targetZoom = RadarMath.clampZoom(startZoom + delta)
        if (targetZoom == startZoom) return
        coroutineScope.launch {
            zoomAnim.snapTo(startZoom)
            zoomAnim.animateTo(
                targetValue = targetZoom,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            ) {
                val (newCenter, newZoom) = RadarMath.zoomAroundFocalPoint(
                    center = startCenter,
                    currentZoom = startZoom.toDouble(),
                    targetZoom = value.toDouble(),
                    focalOffsetFromCenterPxX = focalX,
                    focalOffsetFromCenterPxY = focalY,
                    tileDrawSizePx = tileDrawSizePx,
                )
                cameraCenter = newCenter
                cameraZoom = newZoom.toFloat()
            }
        }
    }

    fun recenterOnCity() {
        cityGeo?.let { target ->
            cameraCenter = target
            if (cameraZoom < 6f) {
                cameraZoom = RadarMath.DEFAULT_ZOOM
            }
        }
    }

    val mapBackdrop = rememberOptionalGlassBackdrop()

    if (isTabletop) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(colors.paper),
        ) {
            // Top half above fold hinge: live map + floating timestamp & map controls
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .captureGlassBackdrop(mapBackdrop),
                ) {
                    RadarMapCanvas(
                        center = cameraCenter,
                        zoom = cameraZoom,
                        markerPoint = cityGeo,
                        markerLabel = activeCity?.name.orEmpty(),
                        radarState = state.radarState,
                        getCachedTile = actions::getCachedRadarTile,
                        onRequestTiles = actions::requestRadarTiles,
                        onTransform = { nextCenter, nextZoom ->
                            cameraCenter = nextCenter
                            cameraZoom = nextZoom
                        },
                        onDoubleTapZoom = { fx, fy -> animateZoomBy(1.5f, fx, fy) },
                        modifier = Modifier.fillMaxSize(),
                    )
                    RadarWindLayer(
                        enabled = state.radarState.showWindOverlay,
                        windSpeedMs = windSpeedMs,
                        windDirectionDeg = windDirectionDeg,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                RadarTopOverlayRow(
                    timestampLabel = timestampLabel,
                    isLoading = state.radarState.isLoading,
                    cityName = activeCity?.name,
                    windSpeedMs = null, // Displayed cleanly in bottom tabletop deck
                    windDirectionDeg = null,
                    windUnit = state.settings.windUnit,
                    showWindOverlay = state.radarState.showWindOverlay,
                    canZoomIn = cameraZoom < RadarMath.MAX_ZOOM - 0.05f,
                    canZoomOut = cameraZoom > RadarMath.MIN_ZOOM + 0.05f,
                    canRecenter = cityGeo != null,
                    backdrop = mapBackdrop,
                    onZoomIn = { animateZoomBy(1f) },
                    onZoomOut = { animateZoomBy(-1f) },
                    onRecenter = ::recenterOnCity,
                    onToggleWind = actions::toggleRadarWindOverlay,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // Bottom half below hinge: playback controls, wind summary, precipitation legend
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeCity?.name ?: "Precipitation Radar",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (timestampLabel != null) {
                            Text(
                                text = timestampLabel.primaryText,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                        }
                    }
                    if (windSpeedMs != null && windDirectionDeg != null) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.wash)
                                .border(1.dp, colors.hairline, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            WindSummaryContent(
                                windSpeedMs = windSpeedMs,
                                windDirectionDeg = windDirectionDeg,
                                windUnit = state.settings.windUnit,
                            )
                        }
                    }
                }

                if (state.radarState.errorMessage != null) {
                    RadarErrorInline(
                        message = state.radarState.errorMessage,
                        onRetry = actions::refreshRadar,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.wash)
                        .border(1.dp, colors.hairline, RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    RadarScrubberControls(
                        radarState = state.radarState,
                        onTogglePlay = { actions.setRadarPlaying(!state.radarState.isPlaying) },
                        onSeekFrame = actions::seekRadarFrame,
                        onCycleSpeed = actions::cycleRadarSpeed,
                    )
                }

                RadarLegendAndAttributionRow()
            }
        }
    } else {
        // Full-bleed phone/tablet layout with floating Liquid Glass controls
        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .captureGlassBackdrop(mapBackdrop),
            ) {
                RadarMapCanvas(
                    center = cameraCenter,
                    zoom = cameraZoom,
                    markerPoint = cityGeo,
                    markerLabel = activeCity?.name.orEmpty(),
                    radarState = state.radarState,
                    getCachedTile = actions::getCachedRadarTile,
                    onRequestTiles = actions::requestRadarTiles,
                    onTransform = { nextCenter, nextZoom ->
                        cameraCenter = nextCenter
                        cameraZoom = nextZoom
                    },
                    onDoubleTapZoom = { fx, fy -> animateZoomBy(1.5f, fx, fy) },
                    modifier = Modifier.fillMaxSize(),
                )
                RadarWindLayer(
                    enabled = state.radarState.showWindOverlay,
                    windSpeedMs = windSpeedMs,
                    windDirectionDeg = windDirectionDeg,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Shared top Row ensures timestamp badge and zoom/wind controls NEVER overlap
            RadarTopOverlayRow(
                timestampLabel = timestampLabel,
                isLoading = state.radarState.isLoading,
                cityName = activeCity?.name,
                windSpeedMs = if (state.radarState.showWindOverlay) windSpeedMs else null,
                windDirectionDeg = if (state.radarState.showWindOverlay) windDirectionDeg else null,
                windUnit = state.settings.windUnit,
                showWindOverlay = state.radarState.showWindOverlay,
                canZoomIn = cameraZoom < RadarMath.MAX_ZOOM - 0.05f,
                canZoomOut = cameraZoom > RadarMath.MIN_ZOOM + 0.05f,
                canRecenter = cityGeo != null,
                backdrop = mapBackdrop,
                onZoomIn = { animateZoomBy(1f) },
                onZoomOut = { animateZoomBy(-1f) },
                onRecenter = ::recenterOnCity,
                onToggleWind = actions::toggleRadarWindOverlay,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )

            // Bottom floating Liquid Glass playback scrubber above GlassNavBar
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 84.dp)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.radarState.errorMessage != null) {
                    GlassSurface(
                        backdrop = mapBackdrop,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadarErrorInline(
                            message = state.radarState.errorMessage,
                            onRetry = actions::refreshRadar,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                GlassSurface(
                    backdrop = mapBackdrop,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RadarScrubberControls(
                            radarState = state.radarState,
                            onTogglePlay = { actions.setRadarPlaying(!state.radarState.isPlaying) },
                            onSeekFrame = actions::seekRadarFrame,
                            onCycleSpeed = actions::cycleRadarSpeed,
                        )
                        RadarLegendAndAttributionRow(
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RadarTopOverlayRow(
    timestampLabel: RadarTimestampLabel?,
    isLoading: Boolean,
    cityName: String?,
    windSpeedMs: Double?,
    windDirectionDeg: Double?,
    windUnit: io.github.brunoalumn.skysplit.core.model.WindUnit,
    showWindOverlay: Boolean,
    canZoomIn: Boolean,
    canZoomOut: Boolean,
    canRecenter: Boolean,
    backdrop: Backdrop?,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onRecenter: () -> Unit,
    onToggleWind: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GlassPill(backdrop = backdrop) {
                when {
                    isLoading && timestampLabel == null -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = colors.ink,
                        )
                        Text(
                            text = "Loading radar…",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    timestampLabel != null -> {
                        val dotColor = when {
                            timestampLabel.isNow -> colors.positive
                            timestampLabel.isForecast -> colors.caution
                            else -> colors.softInk
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = timestampLabel.primaryText,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    else -> {
                        Text(
                            text = cityName ?: "Radar",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (windSpeedMs != null && windDirectionDeg != null) {
                GlassPill(backdrop = backdrop) {
                    WindSummaryContent(
                        windSpeedMs = windSpeedMs,
                        windDirectionDeg = windDirectionDeg,
                        windUnit = windUnit,
                    )
                }
            }
        }

        // TopEnd compact Liquid Glass map controls (each >= 48dp touch target)
        GlassSurface(
            backdrop = backdrop,
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RadarControlButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "Zoom in",
                    enabled = canZoomIn,
                    onClick = onZoomIn,
                )
                HorizontalDivider(
                    modifier = Modifier.width(32.dp),
                    thickness = 1.dp,
                    color = colors.hairline,
                )
                RadarControlButton(
                    icon = Icons.Rounded.Remove,
                    contentDescription = "Zoom out",
                    enabled = canZoomOut,
                    onClick = onZoomOut,
                )
                HorizontalDivider(
                    modifier = Modifier.width(32.dp),
                    thickness = 1.dp,
                    color = colors.hairline,
                )
                RadarControlButton(
                    icon = Icons.Rounded.MyLocation,
                    contentDescription = "Recenter on city",
                    enabled = canRecenter,
                    onClick = onRecenter,
                )
                HorizontalDivider(
                    modifier = Modifier.width(32.dp),
                    thickness = 1.dp,
                    color = colors.hairline,
                )
                RadarControlButton(
                    icon = Icons.Rounded.Air,
                    contentDescription = if (showWindOverlay) "Hide wind overlay" else "Show wind overlay",
                    enabled = true,
                    active = showWindOverlay,
                    onClick = onToggleWind,
                )
            }
        }
    }
}

@Composable
private fun RadarControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    val colors = LocalSkysplitColors.current
    val tint = when {
        !enabled -> colors.softInk.copy(alpha = 0.35f)
        active -> colors.ink
        else -> colors.softInk
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (active) colors.ink.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun RadarScrubberControls(
    radarState: RadarState,
    onTogglePlay: () -> Unit,
    onSeekFrame: (Int) -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val frameCount = radarState.frames.size
    val canScrub = frameCount > 1
    val safeIndex = radarState.activeFrameIndex.coerceIn(0, (frameCount - 1).coerceAtLeast(0))

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Play / Pause (>= 48dp touch target)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(if (canScrub) colors.ink.copy(alpha = 0.08f) else Color.Transparent)
                .clickable(enabled = canScrub, role = Role.Button, onClick = onTogglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (radarState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (radarState.isPlaying) "Pause radar animation" else "Play radar animation",
                tint = if (canScrub) colors.ink else colors.softInk.copy(alpha = 0.4f),
                modifier = Modifier.size(22.dp),
            )
        }

        // Frame scrubber slider
        val maxSliderValue = (frameCount - 1).coerceAtLeast(1).toFloat()
        val sliderState = remember(frameCount) {
            SliderState(
                value = safeIndex.toFloat(),
                trackRange = 0f..maxSliderValue,
            )
        }
        LaunchedEffect(safeIndex, frameCount) {
            val target = safeIndex.toFloat()
            if (abs(sliderState.value - target) >= 0.5f) {
                sliderState.value = target
            }
        }
        Slider(
            state = sliderState,
            onValueChange = { value ->
                sliderState.value = value
                if (canScrub) {
                    val idx = value.roundToInt().coerceIn(0, frameCount - 1)
                    if (idx != radarState.activeFrameIndex) {
                        onSeekFrame(idx)
                    }
                }
            },
            enabled = canScrub,
            thumb = {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (canScrub) colors.ink else colors.softInk.copy(alpha = 0.4f))
                        .border(1.5.dp, colors.paper.copy(alpha = 0.9f), CircleShape),
                )
            },
            track = { slider ->
                val activeFraction = slider.coercedValueAsFraction.coerceIn(0f, 1f)
                val activeColor = if (canScrub) colors.ink else colors.hairline
                val inactiveColor = if (canScrub) colors.strongLine.copy(alpha = 0.45f) else colors.hairline
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(inactiveColor),
                ) {
                    if (activeFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(activeFraction)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(activeColor),
                        )
                    }
                }
            },
            modifier = Modifier.weight(1f),
        )

        // Playback speed pill (1× / 2×, >= 48dp touch target)
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .clickable(enabled = canScrub, role = Role.Button, onClick = onCycleSpeed),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .border(1.dp, colors.hairline, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "${radarState.playbackSpeed}×",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = if (canScrub) colors.ink else colors.softInk.copy(alpha = 0.4f),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarLegendAndAttributionRow(
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RainScaleSwatches.forEach { (label, swatch) ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(swatch),
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "RainViewer · OSM",
            style = MaterialTheme.typography.labelSmall,
            color = colors.softInk,
        )
    }
}

@Composable
private fun RadarErrorInline(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = colors.danger,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )
        Row(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .border(1.dp, colors.strongLine, CircleShape)
                .clickable(role = Role.Button, onClick = onRetry)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = colors.ink,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Retry",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
            )
        }
    }
}
