package io.github.brunoalumn.skysplit.ui.radar

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import io.github.brunoalumn.skysplit.R
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.CityGlanceEngine
import io.github.brunoalumn.skysplit.core.engine.ConsensusEngine
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AgreementLevel
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.core.model.RainNowcast
import io.github.brunoalumn.skysplit.core.model.RainNowcastSource
import io.github.brunoalumn.skysplit.core.model.StormTrackInfo
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.glass.GlassSurface
import io.github.brunoalumn.skysplit.ui.glass.captureGlassBackdrop
import io.github.brunoalumn.skysplit.ui.glass.isGlassBlurSupported
import io.github.brunoalumn.skysplit.ui.glass.rememberOptionalGlassBackdrop
import io.github.brunoalumn.skysplit.ui.models.CityPinsGlyph
import io.github.brunoalumn.skysplit.ui.models.MinusGlyph
import io.github.brunoalumn.skysplit.ui.models.PauseGlyph
import io.github.brunoalumn.skysplit.ui.models.PlayGlyph
import io.github.brunoalumn.skysplit.ui.models.PlusGlyph
import io.github.brunoalumn.skysplit.ui.models.RainDropGlyph
import io.github.brunoalumn.skysplit.ui.models.RangeRingsGlyph
import io.github.brunoalumn.skysplit.ui.models.RefreshGlyph
import io.github.brunoalumn.skysplit.ui.models.StormDirectionGlyph
import io.github.brunoalumn.skysplit.ui.models.TargetLocationGlyph
import io.github.brunoalumn.skysplit.ui.shell.resolveBottomChromeClearanceDp
import io.github.brunoalumn.skysplit.ui.models.WindFlowGlyph
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.models.formatWrappedMetadataLines
import io.github.brunoalumn.skysplit.ui.models.splitMiddotSeparatedLines
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.rainColor
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

/** After this long, playback repeats the images that have loaded. */
private const val MAX_FRAME_LOADING_MILLIS = 4_000L

private val DefaultFallbackGeo = GeoPoint(latitude = 48.8566, longitude = 2.3522)

@Composable
fun RadarTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    isTabletop: Boolean,
    modifier: Modifier = Modifier,
    usesSideRail: Boolean = false,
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
    var cameraLat by rememberSaveable { mutableDoubleStateOf((cityGeo ?: DefaultFallbackGeo).latitude) }
    var cameraLon by rememberSaveable { mutableDoubleStateOf((cityGeo ?: DefaultFallbackGeo).longitude) }
    var cameraZoom by rememberSaveable { mutableFloatStateOf(RadarMath.DEFAULT_ZOOM) }
    var lastCenteredCityId by rememberSaveable { mutableStateOf(activeCity?.id) }
    val cameraCenter = GeoPoint(latitude = cameraLat, longitude = cameraLon)
    fun setCameraCenter(point: GeoPoint) {
        cameraLat = point.latitude
        cameraLon = point.longitude
    }
    val zoomAnim = remember { Animatable(cameraZoom) }
    var zoomAnimJob by remember { mutableStateOf<Job?>(null) }

    // Recenter ONLY when user switches to a different city (preserving pan/zoom across config changes).
    LaunchedEffect(activeCity?.id, activeCity?.latitude, activeCity?.longitude) {
        val nextId = activeCity?.id
        if (cityGeo != null && nextId != lastCenteredCityId) {
            zoomAnimJob?.cancel()
            setCameraCenter(cityGeo)
            lastCenteredCityId = nextId
        }
    }

    // Trigger initial radar fetch when entering tab without frames.
    LaunchedEffect(state.radarState.frames.isEmpty(), state.radarState.isLoading, state.radarState.errorMessage) {
        if (state.radarState.frames.isEmpty() && !state.radarState.isLoading && state.radarState.errorMessage == null) {
            actions.refreshRadar()
        }
    }

    val latestActions by rememberUpdatedState(actions)
    // Without a list of images there is nothing to show, so it is asked for again while the tab is on screen. A server
    // that asked to be left alone still is: the request fails without being sent.
    val hasNoList = RadarListState.hasFailed(state.radarState)
    LaunchedEffect(lifecycleOwner, hasNoList) {
        if (!hasNoList) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            RadarListState.keepAsking { latestActions.refreshRadarQuietly() }
        }
    }

    // Auto-pause playback if frames drop below 2, on ON_PAUSE/ON_STOP (background/screen-off), or when RadarTab disposes.
    // Restores playback safely on ON_RESUME only if it was paused by a lifecycle transition while staying on RadarTab.
    val latestRadarState by rememberUpdatedState(state.radarState)
    var resumePlayingOnForeground by rememberSaveable { mutableStateOf(false) }
    var isScrubbingTimeline by remember { mutableStateOf(false) }
    var lastAutoRefreshMillis by remember { mutableLongStateOf(0L) }
    var clockTickMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.radarState.isPlaying, state.radarState.frames.size) {
        if (state.radarState.isPlaying && state.radarState.frames.size < 2) {
            resumePlayingOnForeground = false
            latestActions.setRadarPlaying(false)
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP -> {
                    zoomAnimJob?.cancel()
                    if (latestRadarState.isPlaying) {
                        resumePlayingOnForeground = true
                        latestActions.setRadarPlaying(false)
                    }
                    latestActions.requestRadarTiles(emptyList(), emptyList())
                }
                Lifecycle.Event.ON_RESUME -> {
                    val now = System.currentTimeMillis()
                    clockTickMillis = now
                    latestActions.syncRadarFreshness()
                    val currentRadar = latestRadarState
                    if (!currentRadar.isLoading &&
                        RadarMath.shouldAutoRefreshManifest(
                            frames = currentRadar.frames,
                            nowMillis = now,
                            lastRefreshAttemptMillis = lastAutoRefreshMillis,
                            cooldownMillis = RadarMath.EXPIRED_FRAME_REFRESH_DEBOUNCE_MILLIS,
                        )
                    ) {
                        lastAutoRefreshMillis = now
                        if (currentRadar.frames.isEmpty()) {
                            latestActions.refreshRadar()
                        } else {
                            latestActions.refreshRadarQuietly()
                        }
                    }
                    if (resumePlayingOnForeground) {
                        resumePlayingOnForeground = false
                        if (latestRadarState.frames.size >= 2) {
                            latestActions.setRadarPlaying(true)
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            zoomAnimJob?.cancel()
            resumePlayingOnForeground = false
            latestActions.setRadarPlaying(false)
            latestActions.requestRadarTiles(emptyList(), emptyList())
        }
    }

    val nextFrameTiles = remember { AtomicReference<Pair<String?, List<String>>>(null to emptyList()) }
    var awaitedFramePath by remember { mutableStateOf<String?>(null) }

    // Battery-efficient playback loop: runs strictly in RESUMED and stops cleanly on single frame.
    LaunchedEffect(
        lifecycleOwner,
        state.radarState.isPlaying,
        state.radarState.playbackSpeed,
        state.radarState.frames.size,
    ) {
        // Also when it stops, and below when the app comes back, so that playing elsewhere does not ask for it.
        awaitedFramePath = null
        if (!state.radarState.isPlaying || state.radarState.frames.size < 2) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            awaitedFramePath = null
            // The images since this one have loaded, for this place of the map.
            var loopStart = latestRadarState.activeFrameIndex
            var loopCamera = Triple(cameraLat, cameraLon, cameraZoom)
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
                val isNextLoaded = withTimeoutOrNull(MAX_FRAME_LOADING_MILLIS) {
                    while (true) {
                        val radar = latestRadarState
                        val (path, urls) = nextFrameTiles.get()
                        // The map may not have been drawn for this image yet.
                        val isKnown = path == radar.frames.getOrNull((radar.activeFrameIndex + 1) % radar.frames.size.coerceAtLeast(1))?.path
                        if (isKnown && urls.all(latestActions::isRadarTileSettled)) break
                        delay(100L)
                    }
                    true
                } ?: false
                val latest = latestRadarState
                val latestCount = latest.frames.size
                if (!latest.isPlaying || latestCount < 2) break
                val camera = Triple(cameraLat, cameraLon, cameraZoom)
                // Before the image changes, so that its downloads go on.
                awaitedFramePath = RadarMath.awaitedFramePath(
                    awaited = awaitedFramePath,
                    nextPath = latest.frames[(latest.activeFrameIndex + 1) % latestCount].path,
                    isNextLoaded = isNextLoaded,
                    hasMoved = camera != loopCamera,
                )
                if (camera != loopCamera) {
                    loopCamera = camera
                    loopStart = latest.activeFrameIndex
                }
                val nextIndex =
                    RadarMath.nextPlaybackIndex(latest.activeFrameIndex, latestCount, isNextLoaded, loopStart)
                latestActions.seekRadarFrame(nextIndex)
            }
        }
    }

    // Lightweight 60-second RESUMED-only minute tick keeps relative radar timestamps fresh and
    // asks for new images when they should be there (debounced so delayed upstream feeds never loop).
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = System.currentTimeMillis()
                clockTickMillis = now
                latestActions.syncRadarFreshness()
                val currentRadar = latestRadarState
                if (!currentRadar.isLoading &&
                    RadarMath.shouldAutoRefreshManifest(
                        frames = currentRadar.frames,
                        nowMillis = now,
                        lastRefreshAttemptMillis = lastAutoRefreshMillis,
                        maxAgeMillis = RadarListState.NEW_IMAGE_AGE_MILLIS,
                    )
                ) {
                    lastAutoRefreshMillis = now
                    latestActions.refreshRadarQuietly()
                }
                delay(60_000L)
            }
        }
    }

    val areImagesOld = remember(state.radarState.frames, clockTickMillis) {
        RadarMath.areImagesOld(state.radarState.frames, clockTickMillis)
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
        clockTickMillis,
    ) {
        RadarMath.formatRadarTimestamp(
            frames = state.radarState.frames,
            activeIndex = state.radarState.activeFrameIndex,
            nowMillis = clockTickMillis,
            timeZoneId = activeCity?.timeZoneId ?: "UTC",
            use24Hour = use24Hour,
        )
    }

    val windSpeedMs = state.radarState.windSpeedMs ?: state.comparisonData?.current?.windSpeedMs?.median
    val windDirectionDeg = state.radarState.windDirectionDeg ?: state.comparisonData?.current?.windDirectionDeg

    val rainNowcast = remember(
        state.comparisonData?.hourly,
        state.radarState.radarNowcastStartMillis,
        state.radarState.radarNowcastPeakMmH,
        clockTickMillis,
    ) {
        val hourly = state.comparisonData?.hourly.orEmpty()
        ConsensusEngine.rainApproachingNowcast(
            hourly = hourly,
            nowMillis = clockTickMillis,
            radarStartMillis = state.radarState.radarNowcastStartMillis,
            radarPeakRateMmH = state.radarState.radarNowcastPeakMmH,
        )
    }

    val tileDrawSizePx = with(density) { RadarMath.BASE_TILE_DP.dp.toPx() }
    val useImperialDistance = state.settings.windUnit == WindUnit.MPH || state.settings.precipUnit == PrecipUnit.INCHES

    val activePinReadout = remember(
        activeCity?.name,
        activeCity?.id,
        state.comparisonData?.current?.temperatureC?.median,
        state.cityGlances,
        state.settings.tempUnit,
    ) {
        val tempC = state.comparisonData?.current?.temperatureC?.median?.takeIf { it.isFinite() }
            ?: activeCity?.id?.let { state.cityGlances[it]?.temperatureC }?.takeIf { it.isFinite() }
        val tempText = tempC?.let {
            Formatters.formatTemperature(it, state.settings.tempUnit, decimals = 0, includeUnitSymbol = false)
        }
        RadarMath.formatActivePinReadout(activeCity?.name, tempText)
    }

    val otherCityPins = remember(
        state.currentLocationCity,
        state.savedCities,
        activeCity?.id,
        state.cityGlances,
        state.settings.tempUnit,
    ) {
        val switchable = CityGlanceEngine.switchableCities(
            currentLocationCity = state.currentLocationCity,
            savedCities = state.savedCities,
            activeCity = activeCity,
        )
        switchable
            .filter { it.id != activeCity?.id }
            .map { city ->
                val glance = state.cityGlances[city.id]
                val tempText = glance?.temperatureC?.let {
                    Formatters.formatTemperature(it, state.settings.tempUnit, decimals = 0, includeUnitSymbol = false)
                }
                RadarCityPinCandidate(
                    id = city.id,
                    point = GeoPoint(city.latitude, city.longitude),
                    payload = RadarCityPinPayload(
                        city = city,
                        tempText = tempText,
                        agreement = glance?.agreement,
                    ),
                )
            }
    }

    fun animateZoomBy(delta: Float, focalX: Float = 0f, focalY: Float = 0f) {
        val startCenter = cameraCenter
        val startZoom = cameraZoom
        val targetZoom = RadarMath.clampZoom(startZoom + delta)
        if (targetZoom == startZoom) return
        zoomAnimJob?.cancel()
        zoomAnimJob = coroutineScope.launch {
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
                setCameraCenter(newCenter)
                cameraZoom = newZoom.toFloat()
            }
        }
    }

    fun recenterOnCity() {
        zoomAnimJob?.cancel()
        cityGeo?.let { target ->
            setCameraCenter(target)
            lastCenteredCityId = activeCity?.id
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
                var hasTabletopBaseTiles by remember { mutableStateOf(false) }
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
                        markerReadout = activePinReadout,
                        radarState = state.radarState,
                        useImperialDistance = useImperialDistance,
                        getCachedTile = actions::getCachedRadarTile,
                        isTileSettled = actions::isRadarTileSettled,
                        onRequestTiles = actions::requestRadarTiles,
                        onTransform = { nextCenter, nextZoom ->
                            zoomAnimJob?.cancel()
                            setCameraCenter(nextCenter)
                            cameraZoom = nextZoom
                        },
                        onDoubleTapZoom = { fx, fy -> animateZoomBy(1.5f, fx, fy) },
                        isScrubbing = isScrubbingTimeline,
                        onBaseTilesReady = { hasTabletopBaseTiles = it },
                        onNextFrameTiles = { path, urls -> nextFrameTiles.set(path to urls) },
                        awaitedFramePath = awaitedFramePath,
                        modifier = Modifier.fillMaxSize(),
                    )
                    RadarWindLayer(
                        enabled = state.radarState.showWindOverlay && hasTabletopBaseTiles,
                        windSpeedMs = windSpeedMs,
                        windDirectionDeg = windDirectionDeg,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (state.radarState.showCityPins && otherCityPins.isNotEmpty()) {
                        RadarCityPinsOverlay(
                            candidates = otherCityPins,
                            activeMarkerPoint = cityGeo,
                            center = cameraCenter,
                            zoom = cameraZoom,
                            tileDrawSizePx = tileDrawSizePx,
                            topInsetDp = 76f,
                            bottomInsetDp = 32f,
                            usesSideRail = usesSideRail,
                            onSelectCity = { city ->
                                if (city.isCurrentLocation) {
                                    actions.useCurrentLocation()
                                } else {
                                    actions.selectCity(city)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                RadarTopOverlayRow(
                    timestampLabel = timestampLabel,
                    rainNowcast = rainNowcast,
                    stormTrack = if (state.radarState.showRangeRings) state.radarState.stormTrack else null,
                    isLoading = state.radarState.isLoading,
                    cityName = activeCity?.name,
                    windSpeedMs = null, // Displayed cleanly in bottom tabletop deck
                    windDirectionDeg = null,
                    windUnit = state.settings.windUnit,
                    is12Hour = !use24Hour,
                    showWindOverlay = state.radarState.showWindOverlay,
                    showRangeRings = state.radarState.showRangeRings,
                    showCityPins = state.radarState.showCityPins,
                    hasOtherCities = otherCityPins.isNotEmpty(),
                    canZoomIn = cameraZoom < RadarMath.MAX_ZOOM - 0.05f,
                    canZoomOut = cameraZoom > RadarMath.MIN_ZOOM + 0.05f,
                    canRecenter = cityGeo != null,
                    backdrop = mapBackdrop,
                    onZoomIn = { animateZoomBy(1f) },
                    onZoomOut = { animateZoomBy(-1f) },
                    onRecenter = ::recenterOnCity,
                    onToggleWind = actions::toggleRadarWindOverlay,
                    onToggleRangeRings = actions::toggleRadarRangeRings,
                    onToggleCityPins = actions::toggleRadarCityPins,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // Bottom half below hinge: playback controls, wind summary, precipitation legend
            val tabletopBottomPadding = resolveBottomChromeClearanceDp(
                usesSideRail = usesSideRail,
                fontScale = LocalDensity.current.fontScale,
            ).dp
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = tabletopBottomPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = activeCity?.name ?: "Precipitation Radar",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (timestampLabel != null) {
                            Text(
                                text = bindNonBreakingWeatherUnits(timestampLabel.primaryText),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                modifier = Modifier.semantics {
                                    contentDescription = "${timestampLabel.relativeText}, ${timestampLabel.clockText}"
                                },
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
                } else if (areImagesOld && !state.radarState.isLoading) {
                    RadarStaleInline(
                        onRefresh = {
                            lastAutoRefreshMillis = System.currentTimeMillis()
                            actions.refreshRadar()
                        },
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
                        timeZoneId = activeCity?.timeZoneId ?: "UTC",
                        use24Hour = use24Hour,
                        onTogglePlay = {
                            resumePlayingOnForeground = false
                            actions.setRadarPlaying(!state.radarState.isPlaying)
                        },
                        onSeekFrame = { idx ->
                            if (state.radarState.isPlaying) {
                                resumePlayingOnForeground = false
                                actions.setRadarPlaying(false)
                            }
                            actions.seekRadarFrame(idx)
                        },
                        onScrubbingChange = { isScrubbingTimeline = it },
                        onCycleSpeed = actions::cycleRadarSpeed,
                    )
                }

                RadarLegendAndAttributionRow(
                    radarState = state.radarState,
                    precipUnit = state.settings.precipUnit,
                )
            }
        }
    } else {
        // Full-bleed phone/tablet layout with floating Liquid Glass controls
        var hasLoadedBaseTiles by remember { mutableStateOf(false) }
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
                    markerReadout = activePinReadout,
                    radarState = state.radarState,
                    useImperialDistance = useImperialDistance,
                    getCachedTile = actions::getCachedRadarTile,
                    isTileSettled = actions::isRadarTileSettled,
                    onRequestTiles = actions::requestRadarTiles,
                    onTransform = { nextCenter, nextZoom ->
                        zoomAnimJob?.cancel()
                        setCameraCenter(nextCenter)
                        cameraZoom = nextZoom
                    },
                    onDoubleTapZoom = { fx, fy -> animateZoomBy(1.5f, fx, fy) },
                    isScrubbing = isScrubbingTimeline,
                    onBaseTilesReady = { hasLoadedBaseTiles = it },
                    onNextFrameTiles = { path, urls -> nextFrameTiles.set(path to urls) },
                    awaitedFramePath = awaitedFramePath,
                    modifier = Modifier.fillMaxSize(),
                )
                RadarWindLayer(
                    enabled = state.radarState.showWindOverlay && hasLoadedBaseTiles,
                    windSpeedMs = windSpeedMs,
                    windDirectionDeg = windDirectionDeg,
                    modifier = Modifier.fillMaxSize(),
                )
                if (state.radarState.showCityPins && otherCityPins.isNotEmpty()) {
                    val pinsBottomInsetDp = RadarMath.bottomScrubberClearanceDp(
                        systemFontScale = density.fontScale,
                        usesSideRail = usesSideRail,
                    ) + 162f
                    RadarCityPinsOverlay(
                        candidates = otherCityPins,
                        activeMarkerPoint = cityGeo,
                        center = cameraCenter,
                        zoom = cameraZoom,
                        tileDrawSizePx = tileDrawSizePx,
                        topInsetDp = 112f,
                        bottomInsetDp = pinsBottomInsetDp,
                        usesSideRail = usesSideRail,
                        onSelectCity = { city ->
                            if (city.isCurrentLocation) {
                                actions.useCurrentLocation()
                            } else {
                                actions.selectCity(city)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Shared top Row ensures timestamp badge and zoom/wind controls NEVER overlap
            val startOverlayPad = if (usesSideRail) 84.dp else 16.dp
            val bottomScrubberPad = RadarMath.bottomScrubberClearanceDp(
                systemFontScale = density.fontScale,
                usesSideRail = usesSideRail,
            ).dp
            RadarTopOverlayRow(
                timestampLabel = timestampLabel,
                rainNowcast = rainNowcast,
                stormTrack = if (state.radarState.showRangeRings) state.radarState.stormTrack else null,
                isLoading = state.radarState.isLoading,
                cityName = activeCity?.name,
                windSpeedMs = if (state.radarState.showWindOverlay) windSpeedMs else null,
                windDirectionDeg = if (state.radarState.showWindOverlay) windDirectionDeg else null,
                windUnit = state.settings.windUnit,
                is12Hour = !use24Hour,
                showWindOverlay = state.radarState.showWindOverlay,
                showRangeRings = state.radarState.showRangeRings,
                showCityPins = state.radarState.showCityPins,
                hasOtherCities = otherCityPins.isNotEmpty(),
                canZoomIn = cameraZoom < RadarMath.MAX_ZOOM - 0.05f,
                canZoomOut = cameraZoom > RadarMath.MIN_ZOOM + 0.05f,
                canRecenter = cityGeo != null,
                backdrop = mapBackdrop,
                onZoomIn = { animateZoomBy(1f) },
                onZoomOut = { animateZoomBy(-1f) },
                onRecenter = ::recenterOnCity,
                onToggleWind = actions::toggleRadarWindOverlay,
                onToggleRangeRings = actions::toggleRadarRangeRings,
                onToggleCityPins = actions::toggleRadarCityPins,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = startOverlayPad, end = 16.dp, top = 12.dp, bottom = 12.dp),
            )

            // Bottom slimmed Liquid Glass playback scrubber above GlassNavBar (or inset cleanly beside GlassRail)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = startOverlayPad, end = 16.dp, bottom = bottomScrubberPad)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                // Discreet map-corner attribution & span caption with subtle map-matched frosted veil
                RadarAttributionCornerCaption(
                    radarState = state.radarState,
                    backdrop = mapBackdrop,
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(end = 2.dp),
                )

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
                } else if (areImagesOld && !state.radarState.isLoading) {
                    GlassSurface(
                        backdrop = mapBackdrop,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadarStaleInline(
                            onRefresh = {
                                lastAutoRefreshMillis = System.currentTimeMillis()
                                actions.refreshRadar()
                            },
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }

                GlassSurface(
                    backdrop = mapBackdrop,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        RadarScrubberControls(
                            radarState = state.radarState,
                            timeZoneId = activeCity?.timeZoneId ?: "UTC",
                            use24Hour = use24Hour,
                            onTogglePlay = {
                                resumePlayingOnForeground = false
                                actions.setRadarPlaying(!state.radarState.isPlaying)
                            },
                            onSeekFrame = { idx ->
                                if (state.radarState.isPlaying) {
                                    resumePlayingOnForeground = false
                                    actions.setRadarPlaying(false)
                                }
                                actions.seekRadarFrame(idx)
                            },
                            onScrubbingChange = { isScrubbingTimeline = it },
                            onCycleSpeed = actions::cycleRadarSpeed,
                        )
                        RadarLegendAndAttributionRow(
                            radarState = state.radarState,
                            precipUnit = state.settings.precipUnit,
                            showAttributionFooter = false,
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
    rainNowcast: RainNowcast?,
    stormTrack: StormTrackInfo?,
    isLoading: Boolean,
    cityName: String?,
    windSpeedMs: Double?,
    windDirectionDeg: Double?,
    windUnit: WindUnit,
    is12Hour: Boolean,
    showWindOverlay: Boolean,
    showRangeRings: Boolean,
    showCityPins: Boolean,
    hasOtherCities: Boolean,
    canZoomIn: Boolean,
    canZoomOut: Boolean,
    canRecenter: Boolean,
    backdrop: Backdrop?,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onRecenter: () -> Unit,
    onToggleWind: () -> Unit,
    onToggleRangeRings: () -> Unit,
    onToggleCityPins: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val hasWindReadout = windSpeedMs != null &&
        windDirectionDeg != null &&
        windSpeedMs.isFinite() &&
        windDirectionDeg.isFinite()
    val hudMaxScale = 1.50f
    val hudEffectiveScale = RadarMath.effectiveHudScale(density.fontScale, hudMaxScale)
    val hudPrimaryFontSp = RadarMath.scaledHudFontSp(13f, density.fontScale, hudMaxScale).sp
    val hudBadgeFontSp = RadarMath.scaledHudFontSp(10f, density.fontScale, hudMaxScale).sp
    val hudSecondaryFontSp = RadarMath.scaledHudFontSp(11.5f, density.fontScale, hudMaxScale).sp
    val hudCapsuleCd = remember(timestampLabel, isLoading, cityName, windSpeedMs, windDirectionDeg, windUnit) {
        RadarMath.buildRadarHudA11ySummary(
            timestampLabel = timestampLabel,
            isLoading = isLoading,
            cityName = cityName,
            windSpeedMs = windSpeedMs,
            windDirectionDeg = windDirectionDeg,
            windUnit = windUnit,
        )
    }

    BoxWithConstraints(modifier = modifier) {
        // Reserve right control column (48dp) + spacing (12dp) when evaluating top HUD single vs 2-row layout.
        val availableHudWidthDp = (maxWidth.value - 60f).coerceAtLeast(120f)
        val stackTopHud = RadarMath.shouldStackTopHud(
            availableWidthDp = availableHudWidthDp,
            systemFontScale = density.fontScale,
            hasWindReadout = hasWindReadout,
            isForecast = timestampLabel?.isForecast == true,
            maxEffectiveScale = hudMaxScale,
            is12Hour = is12Hour,
        )
        val hasSecondaryRows = rainNowcast != null || stormTrack != null
        val hudShape = if (stackTopHud || hasSecondaryRows) RoundedCornerShape(16.dp) else CircleShape

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            val timestampBlock: @Composable (Modifier) -> Unit = { blockModifier ->
                Row(
                    modifier = blockModifier,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when {
                        isLoading && timestampLabel == null -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size((12f * hudEffectiveScale.coerceAtMost(1.3f)).dp),
                                strokeWidth = 1.5.dp,
                                color = colors.ink,
                            )
                            Text(
                                text = "Loading radar…",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = hudPrimaryFontSp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.ink,
                                maxLines = 1,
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
                                    .size(7.5.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            if (timestampLabel.isForecast) {
                                Text(
                                    text = stringResource(R.string.radar_forecast_badge).uppercase(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = hudBadgeFontSp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.4.sp,
                                    ),
                                    color = colors.caution,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Text(
                                text = bindNonBreakingWeatherUnits(timestampLabel.primaryText),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = hudPrimaryFontSp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        else -> {
                            Text(
                                text = cityName ?: "Radar",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = hudPrimaryFontSp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Single unified top-left frosted HUD consolidating frame time, wind readout,
            // approaching-rain nowcast, and storm track with hairline dividers (zero stacked pills).
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 12.dp),
            ) {
                GlassSurface(
                    backdrop = backdrop,
                    shape = hudShape,
                    modifier = Modifier.widthIn(max = availableHudWidthDp.dp),
                ) {
                    Column(
                        modifier = Modifier.width(IntrinsicSize.Max),
                        horizontalAlignment = Alignment.Start,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    contentDescription = hudCapsuleCd
                                },
                        ) {
                            if (stackTopHud && hasWindReadout) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                    horizontalAlignment = Alignment.Start,
                                ) {
                                    timestampBlock(Modifier)
                                    WindSummaryContent(
                                        windSpeedMs = windSpeedMs,
                                        windDirectionDeg = windDirectionDeg,
                                        windUnit = windUnit,
                                        maxFontScale = hudMaxScale,
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    timestampBlock(Modifier.weight(1f, fill = false))

                                    if (hasWindReadout) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height((14f * hudEffectiveScale.coerceAtMost(1.3f)).dp)
                                                .background(colors.strongLine.copy(alpha = if (colors.isDark) 0.58f else 0.48f)),
                                        )
                                        WindSummaryContent(
                                            windSpeedMs = windSpeedMs,
                                            windDirectionDeg = windDirectionDeg,
                                            windUnit = windUnit,
                                            maxFontScale = hudMaxScale,
                                        )
                                    }
                                }
                            }
                        }

                        if (rainNowcast != null) {
                            val countdown = ConsensusEngine.formatNowcastCountdown(
                                minutesUntilStart = rainNowcast.minutesUntilStart,
                                approximate = rainNowcast.source == RainNowcastSource.MODELS,
                            )
                            val nowcastText = "${stringResource(R.string.rain_approaching)} $countdown"
                            HorizontalDivider(
                                modifier = Modifier.fillMaxWidth(),
                                thickness = 0.75.dp,
                                color = colors.hairline,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = nowcastText
                                    },
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RainDropGlyph(color = colors.rainColor, filled = true, size = 10.5.dp)
                                Text(
                                    text = bindNonBreakingWeatherUnits(nowcastText),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = hudSecondaryFontSp,
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = colors.ink,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (stormTrack != null) {
                            val cardinal = RadarMath.windDirectionCardinal(stormTrack.bearingToDegrees)
                            val speedText = RadarMath.formatWindSpeed(stormTrack.speedMs, windUnit)
                            val spokenTrack = RadarMath.buildStormTrackA11ySummary(
                                bearingToDegrees = stormTrack.bearingToDegrees,
                                speedMs = stormTrack.speedMs,
                                windUnit = windUnit,
                            )
                            val stormLines = remember(cardinal, speedText, density.fontScale) {
                                formatWrappedMetadataLines(
                                    parts = listOf("Cells → $cardinal", speedText),
                                    fontScale = density.fontScale,
                                )
                            }
                            val stormLineHeightSp = (hudSecondaryFontSp.value * 1.26f).sp
                            val stormGlyphTopPad = if (stormLines.size > 1) {
                                ((with(density) { stormLineHeightSp.toDp() } - 11.dp) / 2f).coerceAtLeast(0.dp)
                            } else {
                                0.dp
                            }
                            HorizontalDivider(
                                modifier = Modifier.fillMaxWidth(),
                                thickness = 0.75.dp,
                                color = colors.hairline,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = spokenTrack
                                    },
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = if (stormLines.size > 1) Alignment.Top else Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier.padding(top = stormGlyphTopPad),
                                ) {
                                    StormDirectionGlyph(
                                        bearingToDegrees = stormTrack.bearingToDegrees,
                                        color = colors.caution,
                                        size = 11.dp,
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    stormLines.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = hudSecondaryFontSp,
                                                lineHeight = stormLineHeightSp,
                                                fontWeight = FontWeight.Medium,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            color = colors.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // TopEnd Maps-style 2-pill Liquid Glass controls: Layers pill + 10dp gap + Navigation pill (each >= 48dp touch target)
            val controlGroups = remember(hasOtherCities) { RadarMath.controlPillGroups(hasOtherCities) }
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(controlGroups.pillGapDp.dp),
            ) {
                // Pill 1: Map Layers (wind, range rings, optional saved city pins)
                GlassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        controlGroups.layersPill.forEachIndexed { idx, item ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.width(30.dp),
                                    thickness = 1.dp,
                                    color = colors.hairline,
                                )
                            }
                            when (item) {
                                RadarControlItem.WIND -> RadarControlButton(
                                    contentDescription = if (showWindOverlay) "Hide wind overlay" else "Show wind overlay",
                                    enabled = true,
                                    active = showWindOverlay,
                                    isToggle = true,
                                    onClick = onToggleWind,
                                ) { tint -> WindFlowGlyph(color = tint, size = 20.dp) }
                                RadarControlItem.RANGE_RINGS -> RadarControlButton(
                                    contentDescription = if (showRangeRings) "Hide range rings and storm track" else "Show range rings and storm track",
                                    enabled = true,
                                    active = showRangeRings,
                                    isToggle = true,
                                    onClick = onToggleRangeRings,
                                ) { tint -> RangeRingsGlyph(color = tint, size = 20.dp) }
                                RadarControlItem.CITY_PINS -> RadarControlButton(
                                    contentDescription = if (showCityPins) "Hide saved city pins" else "Show saved city pins",
                                    enabled = true,
                                    active = showCityPins,
                                    isToggle = true,
                                    onClick = onToggleCityPins,
                                ) { tint -> CityPinsGlyph(color = tint, size = 20.dp) }
                                else -> Unit
                            }
                        }
                    }
                }

                // Pill 2: Map Navigation (+, −, recenter)
                GlassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        controlGroups.navigationPill.forEachIndexed { idx, item ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.width(30.dp),
                                    thickness = 1.dp,
                                    color = colors.hairline,
                                )
                            }
                            when (item) {
                                RadarControlItem.ZOOM_IN -> RadarControlButton(
                                    contentDescription = "Zoom in",
                                    enabled = canZoomIn,
                                    onClick = onZoomIn,
                                ) { tint -> PlusGlyph(color = tint, size = 20.dp) }
                                RadarControlItem.ZOOM_OUT -> RadarControlButton(
                                    contentDescription = "Zoom out",
                                    enabled = canZoomOut,
                                    onClick = onZoomOut,
                                ) { tint -> MinusGlyph(color = tint, size = 20.dp) }
                                RadarControlItem.RECENTER -> RadarControlButton(
                                    contentDescription = "Recenter on city",
                                    enabled = canRecenter,
                                    onClick = onRecenter,
                                ) { tint -> TargetLocationGlyph(color = tint, size = 20.dp) }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class RadarCityPinPayload(
    val city: City,
    val tempText: String?,
    val agreement: AgreementLevel?,
)

@Composable
private fun RadarCityPinsOverlay(
    candidates: List<RadarCityPinCandidate<RadarCityPinPayload>>,
    activeMarkerPoint: GeoPoint?,
    center: GeoPoint,
    zoom: Float,
    tileDrawSizePx: Float,
    topInsetDp: Float,
    bottomInsetDp: Float,
    usesSideRail: Boolean,
    onSelectCity: (City) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val pinScale = RadarMath.effectiveHudScale(density.fontScale, maxEffectiveScale = 1.40f)
        val pinFontSp = RadarMath.scaledHudFontSp(11f, density.fontScale, maxEffectiveScale = 1.40f).sp
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val minSpacingXPx = with(density) { (88f * pinScale).dp.toPx() }
        val minSpacingYPx = with(density) { (36f * pinScale).dp.toPx() }
        val startInsetPx = with(density) { ((if (usesSideRail) 96f else 48f) * pinScale).dp.toPx() }
        // Reserve trailing-edge Maps control pills (48dp + 16dp edge margin) + pin half-width + breathing gap.
        val endInsetPx = with(density) { (72f + 50f * pinScale).dp.toPx() }
        val leftInsetPx = if (isRtl) endInsetPx else startInsetPx
        val rightInsetPx = if (isRtl) startInsetPx else endInsetPx
        val topInsetPx = with(density) { (topInsetDp * pinScale).dp.toPx() }
        val bottomInsetPx = with(density) { bottomInsetDp.dp.toPx() }

        val placed = remember(
            candidates,
            activeMarkerPoint,
            center,
            zoom,
            widthPx,
            heightPx,
            tileDrawSizePx,
            leftInsetPx,
            rightInsetPx,
            topInsetPx,
            bottomInsetPx,
        ) {
            RadarMath.placeCityPins(
                candidates = candidates,
                activeMarkerPoint = activeMarkerPoint,
                center = center,
                zoom = zoom.toDouble(),
                viewportWidthPx = widthPx,
                viewportHeightPx = heightPx,
                tileDrawSizePx = tileDrawSizePx,
                minSpacingX = minSpacingXPx,
                minSpacingY = minSpacingYPx,
                edgeInsetPx = leftInsetPx,
                topInsetPx = topInsetPx,
                bottomInsetPx = bottomInsetPx,
                endInsetPx = rightInsetPx,
            )
        }

        val pillBg = if (colors.isDark) Color(0xEB111419) else Color(0xF5FFFFFF)
        val pillBorder = if (colors.isDark) Color.White.copy(alpha = 0.28f) else Color(0xFF0D1014).copy(alpha = 0.22f)
        val pinShadowColor = Color.Black.copy(alpha = if (colors.isDark) 0.55f else 0.18f)

        placed.forEach { pin ->
            if (!pin.screenX.isFinite() || !pin.screenY.isFinite()) return@forEach
            key(pin.id) {
                val payload = pin.payload
                val label = payload.city.name
                val cd = if (payload.tempText != null) {
                    "Switch radar to $label, ${payload.tempText}"
                } else {
                    "Switch radar to $label"
                }
                val approxHalfWidthPx = with(density) { (46f * pinScale).dp.toPx() }
                val approxHeightPx = with(density) { 48.dp.toPx() }
                val offsetX = (pin.screenX - approxHalfWidthPx).roundToInt()
                    .coerceIn(4, (widthPx - approxHalfWidthPx * 2f).roundToInt().coerceAtLeast(4))
                val offsetY = (pin.screenY - approxHeightPx / 2f).roundToInt()
                    .coerceIn(4, (heightPx - approxHeightPx).roundToInt().coerceAtLeast(4))

                Box(
                    modifier = Modifier
                        .absoluteOffset { IntOffset(offsetX, offsetY) }
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clickable(role = Role.Button, onClick = { onSelectCity(payload.city) })
                        .semantics(mergeDescendants = true) { contentDescription = cd },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = Modifier
                            .shadow(
                                elevation = if (colors.isDark) 4.dp else 3.dp,
                                shape = CircleShape,
                                ambientColor = pinShadowColor,
                                spotColor = pinShadowColor,
                            )
                            .clip(CircleShape)
                            .background(pillBg)
                            .border(1.dp, pillBorder, CircleShape)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    payload.agreement?.let { colors.agreementColor(it) } ?: colors.softInk,
                                ),
                        )
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = pinFontSp,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = (84f * pinScale).dp),
                        )
                        if (payload.tempText != null) {
                            Text(
                                text = payload.tempText,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = pinFontSp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = colors.ink,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadarControlButton(
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    active: Boolean = false,
    isToggle: Boolean = false,
    glyph: @Composable (tint: Color) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val tint = when {
        !enabled -> colors.softInk.copy(alpha = 0.35f)
        !isToggle || active -> colors.ink
        else -> colors.softInk
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics {
                this.contentDescription = contentDescription
                if (isToggle) {
                    selected = active
                    stateDescription = if (active) "On" else "Off"
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp)
                .clip(CircleShape)
                .background(if (active) colors.ink.copy(alpha = if (colors.isDark) 0.14f else 0.10f) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            glyph(tint)
        }
    }
}

@Composable
private fun RadarScrubberControls(
    radarState: RadarState,
    timeZoneId: String,
    use24Hour: Boolean,
    onTogglePlay: () -> Unit,
    onSeekFrame: (Int) -> Unit,
    onScrubbingChange: (Boolean) -> Unit,
    onCycleSpeed: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val forecastDashEffect = remember(density) {
        with(density) { PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()), 0f) }
    }
    val forecastDotStroke = remember(density) {
        with(density) { Stroke(width = 1.dp.toPx()) }
    }
    val frameCount = radarState.frames.size
    val canScrub = frameCount > 1
    val safeIndex = radarState.activeFrameIndex.coerceIn(0, (frameCount - 1).coerceAtLeast(0))
    val latestPastIndex = radarState.latestPastIndex.coerceIn(0, (frameCount - 1).coerceAtLeast(0))
    val hasForecast = radarState.hasForecast
    val isInForecast = radarState.activeFrame?.isForecast == true

    val latestPastEpoch = radarState.frames.getOrNull(latestPastIndex)?.epochSeconds
    val startOffsetLabel = remember(radarState.frames, latestPastEpoch) {
        val first = radarState.frames.firstOrNull() ?: return@remember "–"
        if (latestPastEpoch == null) return@remember "–"
        val offsetMins = ((first.epochSeconds - latestPastEpoch) / 60L).toInt()
        RadarMath.formatCompactRelativeOffset(offsetMins)
    }
    val endOffsetLabel = remember(radarState.frames, latestPastEpoch) {
        val last = radarState.frames.lastOrNull() ?: return@remember "–"
        if (latestPastEpoch == null) return@remember "–"
        val offsetMins = ((last.epochSeconds - latestPastEpoch) / 60L).toInt()
        RadarMath.formatCompactRelativeOffset(offsetMins)
    }
    val startClockLabel = remember(radarState.frames, timeZoneId, use24Hour) {
        val first = radarState.frames.firstOrNull() ?: return@remember "–"
        RadarMath.formatScrubberEndpointClock(first.epochSeconds, timeZoneId, use24Hour)
    }
    val endClockLabel = remember(radarState.frames, timeZoneId, use24Hour) {
        val last = radarState.frames.lastOrNull() ?: return@remember "–"
        RadarMath.formatScrubberEndpointClock(last.epochSeconds, timeZoneId, use24Hour)
    }
    val endpointTiers = remember(startOffsetLabel, endOffsetLabel, startClockLabel, endClockLabel) {
        listOf(
            "$startOffsetLabel · $startClockLabel" to "$endOffsetLabel · $endClockLabel",
            startClockLabel to endClockLabel,
            startOffsetLabel to endOffsetLabel,
        )
    }
    val pastEndFraction = remember(latestPastIndex, frameCount, hasForecast) {
        if (frameCount > 1) {
            RadarMath.scrubberTrackFraction(
                index = latestPastIndex,
                frameCount = frameCount,
                latestPastIndex = latestPastIndex,
                hasForecast = hasForecast,
            )
        } else {
            1f
        }
    }
    val activeTrackFraction = remember(safeIndex, frameCount, latestPastIndex, hasForecast) {
        if (canScrub) {
            RadarMath.scrubberTrackFraction(
                index = safeIndex,
                frameCount = frameCount,
                latestPastIndex = latestPastIndex,
                hasForecast = hasForecast,
            )
        } else {
            0f
        }
    }

    val controlFillAlpha = if (colors.isDark) 0.12f else 0.08f
    val activeSpeedFillAlpha = if (colors.isDark) 0.19f else 0.14f
    val buttonCircleDp = RadarMath.scrubberButtonCircleDp(density.fontScale).dp
    val playGlyphSizeDp = (18f * RadarMath.effectiveHudScale(density.fontScale, maxEffectiveScale = 1.20f)).dp
    val speedFontSp = RadarMath.scaledHudFontSp(11.5f, density.fontScale, maxEffectiveScale = 1.45f).sp
    val tickFontSp = RadarMath.scaledHudFontSp(10f, density.fontScale, maxEffectiveScale = 1.25f).sp
    val tickLineHeightSp = RadarMath.scaledHudFontSp(12f, density.fontScale, maxEffectiveScale = 1.25f).sp
    val tickTextMeasurer = rememberTextMeasurer()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Play / Pause: harmonious 34dp (up to 42dp at 2x) borderless tonal circle inside 48dp hit target
        val playCd = if (radarState.isPlaying) "Pause radar animation" else "Play radar animation"
        val playTint = if (canScrub) colors.ink else colors.softInk.copy(alpha = 0.4f)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clickable(enabled = canScrub, role = Role.Button, onClick = onTogglePlay)
                .semantics {
                    contentDescription = playCd
                    stateDescription = if (radarState.isPlaying) "Playing" else "Paused"
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(buttonCircleDp)
                    .clip(CircleShape)
                    .background(if (canScrub) colors.ink.copy(alpha = controlFillAlpha) else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                if (radarState.isPlaying) {
                    PauseGlyph(color = playTint, size = playGlyphSizeDp)
                } else {
                    PlayGlyph(color = playTint, size = playGlyphSizeDp)
                }
            }
        }

        // Center track + tightly aligned tabular 12h/24h timestamps directly beneath track endpoints & Now divider
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            val sliderState = remember(frameCount, latestPastIndex, hasForecast) {
                SliderState(
                    value = activeTrackFraction,
                    trackRange = 0f..1f,
                )
            }
            var isDraggingSlider by remember { mutableStateOf(false) }
            LaunchedEffect(activeTrackFraction, isDraggingSlider) {
                if (!isDraggingSlider && sliderState.value != activeTrackFraction) {
                    sliderState.value = activeTrackFraction
                }
            }
            val thumbFill = when {
                !canScrub -> colors.softInk.copy(alpha = 0.4f)
                isInForecast -> colors.caution
                else -> colors.ink
            }
            Slider(
                state = sliderState,
                onValueChange = { value ->
                    if (!isDraggingSlider) {
                        isDraggingSlider = true
                        onScrubbingChange(true)
                    }
                    sliderState.value = value
                    if (canScrub) {
                        val idx = RadarMath.scrubberFrameIndexForFraction(
                            fraction = value,
                            frameCount = frameCount,
                            latestPastIndex = latestPastIndex,
                            hasForecast = hasForecast,
                        )
                        if (idx != radarState.activeFrameIndex) {
                            onSeekFrame(idx)
                        }
                    }
                },
                onValueChangeFinished = {
                    isDraggingSlider = false
                    onScrubbingChange(false)
                    if (canScrub) {
                        val snapped = RadarMath.scrubberFrameIndexForFraction(
                            fraction = sliderState.value,
                            frameCount = frameCount,
                            latestPastIndex = latestPastIndex,
                            hasForecast = hasForecast,
                        )
                        sliderState.value = RadarMath.scrubberTrackFraction(
                            index = snapped,
                            frameCount = frameCount,
                            latestPastIndex = latestPastIndex,
                            hasForecast = hasForecast,
                        )
                        if (snapped != radarState.activeFrameIndex) {
                            onSeekFrame(snapped)
                        }
                    } else {
                        sliderState.value = 0f
                    }
                },
                enabled = canScrub,
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(thumbFill)
                            .border(1.5.dp, colors.paper.copy(alpha = 0.92f), CircleShape),
                    )
                },
                track = { slider ->
                    val activeFraction = slider.coercedValueAsFraction.coerceIn(0f, 1f)
                    val pastActiveColor = if (canScrub) colors.ink else colors.hairline
                    val pastInactiveColor = if (canScrub) colors.strongLine.copy(alpha = 0.45f) else colors.hairline
                    val forecastActiveColor = colors.caution
                    val forecastInactiveColor = colors.caution.copy(alpha = if (colors.isDark) 0.34f else 0.28f)

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp),
                    ) {
                        val canvasRtl = layoutDirection == LayoutDirection.Rtl
                        val trackH = 4.dp.toPx()
                        val cy = size.height / 2f
                        val radius = CornerRadius(trackH / 2f, trackH / 2f)
                        val thumbInset = 7.dp.toPx().coerceAtMost(size.width * 0.25f)
                        val usableWidth = (size.width - thumbInset * 2f).coerceAtLeast(1f)
                        fun xFor(fraction: Float): Float =
                            thumbInset + RadarMath.scrubberXForFraction(fraction, usableWidth, canvasRtl)

                        val startX = xFor(0f)
                        val endX = xFor(1f)
                        val pastEndX = xFor(pastEndFraction)
                        val activeX = xFor(activeFraction)

                        fun drawTrackSegment(fromX: Float, toX: Float, color: Color) {
                            val left = minOf(fromX, toX)
                            val width = abs(toX - fromX)
                            if (width > 0.25f) {
                                drawRoundRect(
                                    color = color,
                                    topLeft = Offset(left, cy - trackH / 2f),
                                    size = Size(width, trackH),
                                    cornerRadius = radius,
                                )
                            }
                        }

                        // Past segment background
                        val pastBgLeft = minOf(startX, pastEndX)
                        val pastBgWidth = abs(pastEndX - startX).coerceAtLeast(trackH)
                        drawRoundRect(
                            color = pastInactiveColor,
                            topLeft = Offset(pastBgLeft, cy - trackH / 2f),
                            size = Size(pastBgWidth.coerceAtMost(usableWidth), trackH),
                            cornerRadius = radius,
                        )
                        // Past segment filled progress
                        val pastFillEndX = if (canvasRtl) maxOf(activeX, pastEndX) else minOf(activeX, pastEndX)
                        drawTrackSegment(startX, pastFillEndX, pastActiveColor)

                        // Forecast segment (visually distinguished with warm caution dashed track)
                        val forecastGap = 2.dp.toPx()
                        val hasForecastSpan = hasForecast && abs(endX - pastEndX) > forecastGap + 1f
                        if (hasForecastSpan) {
                            val forecastStartX = if (canvasRtl) pastEndX - forecastGap else pastEndX + forecastGap
                            drawLine(
                                color = forecastInactiveColor,
                                start = Offset(forecastStartX, cy),
                                end = Offset(endX, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round,
                                pathEffect = forecastDashEffect,
                            )
                            val isActiveInForecast = if (canvasRtl) activeX < pastEndX else activeX > pastEndX
                            if (isActiveInForecast) {
                                drawLine(
                                    color = forecastActiveColor,
                                    start = Offset(forecastStartX, cy),
                                    end = Offset(activeX, cy),
                                    strokeWidth = trackH,
                                    cap = StrokeCap.Round,
                                )
                            }
                            // Crisp vertical "Now" boundary divider separating past from forecast
                            drawLine(
                                color = colors.positive,
                                start = Offset(pastEndX, cy - 5.dp.toPx()),
                                end = Offset(pastEndX, cy + 5.dp.toPx()),
                                strokeWidth = 1.75.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }

                        // Subtle frame dots (solid for past, hollow rings for forecast)
                        if (canScrub && frameCount <= 24) {
                            val dotR = 1.5.dp.toPx()
                            for (i in 0 until frameCount) {
                                if (hasForecast && i == latestPastIndex) continue
                                val frac = RadarMath.scrubberTrackFraction(
                                    index = i,
                                    frameCount = frameCount,
                                    latestPastIndex = latestPastIndex,
                                    hasForecast = hasForecast,
                                )
                                val fx = xFor(frac)
                                val isForecastFrame = radarState.frames.getOrNull(i)?.isForecast == true
                                if (isForecastFrame) {
                                    drawCircle(
                                        color = if (i <= safeIndex) colors.paper else forecastActiveColor,
                                        radius = dotR,
                                        center = Offset(fx, cy),
                                        style = forecastDotStroke,
                                    )
                                } else {
                                    drawCircle(
                                        color = if (i <= safeIndex) colors.paper.copy(alpha = 0.72f) else colors.softInk.copy(alpha = 0.45f),
                                        radius = dotR,
                                        center = Offset(fx, cy),
                                    )
                                }
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .semantics {
                        contentDescription = "Radar timeline"
                        val frame = radarState.frames.getOrNull(safeIndex)
                        if (frame != null && latestPastEpoch != null) {
                            val offsetMins = ((frame.epochSeconds - latestPastEpoch) / 60L).toInt()
                            val clock = RadarMath.formatScrubberEndpointClock(frame.epochSeconds, timeZoneId, use24Hour)
                            val prefix = if (frame.isForecast) "Forecast " else ""
                            stateDescription = "$prefix${RadarMath.formatCompactRelativeOffset(offsetMins)}, $clock, frame ${safeIndex + 1} of $frameCount"
                        }
                    },
            )

            if (canScrub) {
                val startTickStyle = MaterialTheme.typography.labelSmall.copy(
                    fontSize = tickFontSp,
                    lineHeight = tickLineHeightSp,
                    fontFeatureSettings = "tnum",
                )
                val nowTickStyle = MaterialTheme.typography.labelSmall.copy(
                    fontSize = tickFontSp,
                    lineHeight = tickLineHeightSp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                )
                val endTickStyle = MaterialTheme.typography.labelSmall.copy(
                    fontSize = tickFontSp,
                    lineHeight = tickLineHeightSp,
                    fontWeight = if (hasForecast) FontWeight.Medium else FontWeight.Normal,
                    fontFeatureSettings = "tnum",
                )
                val tierWidthsPx = remember(endpointTiers, startTickStyle, endTickStyle, density) {
                    endpointTiers.map { (startText, endText) ->
                        tickTextMeasurer.measure(startText, startTickStyle).size.width.toFloat() to
                            tickTextMeasurer.measure(endText, endTickStyle).size.width.toFloat()
                    }
                }
                val nowLabelWidthPx = remember(nowTickStyle, density) {
                    tickTextMeasurer.measure("Now", nowTickStyle).size.width.toFloat()
                }
                val tickBottomPad = if (density.fontScale > 1.25f) 3.dp else 0.dp
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 7.dp, end = 7.dp, bottom = tickBottomPad),
                ) {
                    val trackWidthPx = with(density) { maxWidth.toPx() }
                    val minGapPx = with(density) { 6.dp.toPx() }
                    val maxNowShiftPx = with(density) { 6.dp.toPx() }
                    val tierIdx = RadarMath.selectScrubberLabelTier(
                        trackWidthPx = trackWidthPx,
                        nowFraction = pastEndFraction,
                        hasForecast = hasForecast,
                        tierWidthsPx = tierWidthsPx,
                        nowLabelWidthPx = nowLabelWidthPx,
                        minGapPx = minGapPx,
                        isRtl = isRtl,
                        maxNowShiftPx = maxNowShiftPx,
                    )
                    val (resolvedStartLabel, resolvedEndLabel) = endpointTiers[tierIdx]
                    val (resolvedStartW, resolvedEndW) = tierWidthsPx[tierIdx]

                    Text(
                        text = resolvedStartLabel,
                        style = startTickStyle,
                        color = colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                    if (hasForecast) {
                        val nowLeftPx = RadarMath.computeScrubberNowLabelOffsetPx(
                            trackWidthPx = trackWidthPx,
                            nowFraction = pastEndFraction,
                            startLabelWidthPx = resolvedStartW,
                            nowLabelWidthPx = nowLabelWidthPx,
                            endLabelWidthPx = resolvedEndW,
                            minGapPx = minGapPx,
                            isRtl = isRtl,
                        )
                        if (nowLeftPx != null) {
                            Text(
                                text = "Now",
                                style = nowTickStyle,
                                color = colors.positive,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .align(AbsoluteAlignment.CenterLeft)
                                    .absoluteOffset { IntOffset(nowLeftPx.roundToInt(), 0) },
                            )
                        }
                    }
                    Text(
                        text = resolvedEndLabel,
                        style = endTickStyle,
                        color = if (hasForecast) colors.caution else colors.softInk,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }

        // Playback speed control (1× / 2×): harmonious 34dp (up to 42dp at 2x) borderless tonal circle inside 48dp hit target
        Box(
            modifier = Modifier
                .size(48.dp)
                .clickable(enabled = canScrub, role = Role.Button, onClick = onCycleSpeed)
                .semantics {
                    contentDescription = "Playback speed ${radarState.playbackSpeed}x. Tap to switch."
                    stateDescription = "${radarState.playbackSpeed}x"
                },
            contentAlignment = Alignment.Center,
        ) {
            val speedBgAlpha = if (radarState.playbackSpeed > 1) activeSpeedFillAlpha else controlFillAlpha
            Box(
                modifier = Modifier
                    .size(buttonCircleDp)
                    .clip(CircleShape)
                    .background(if (canScrub) colors.ink.copy(alpha = speedBgAlpha) else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${radarState.playbackSpeed}×",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = speedFontSp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (canScrub) colors.ink else colors.softInk.copy(alpha = 0.4f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Formats the discreet map-corner radar attribution caption into clean lines with non-breaking
 * hour units (`2\u00A0h`) and zero dangling middots when wrapping at `>= 1.4x` accessibility font
 * scale on narrow 360dp phones.
 */
internal fun formatRadarAttributionLines(
    pastSummary: String?,
    fontScale: Float,
): List<String> {
    val cleanPast = pastSummary?.trim()?.takeIf(String::isNotEmpty)
    val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
    if (cleanPast == null) return listOf("RainViewer · OSM")
    val boundPast = bindNonBreakingWeatherUnits(cleanPast)
    return if (safeScale >= 1.4f) {
        val pastParts = boundPast.split(" · ").mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        val compactPast = if (pastParts.size == 2) "${pastParts[0]} (${pastParts[1]})" else boundPast
        listOf(compactPast, "RainViewer · OSM")
    } else {
        listOf("$boundPast · RainViewer · OSM")
    }
}

@Composable
private fun RadarAttributionCornerCaption(
    radarState: RadarState,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val forecastMinutes = remember(radarState.frames) {
        if (!radarState.hasForecast) return@remember 0
        val latestPast = radarState.frames.getOrNull(radarState.latestPastIndex)?.epochSeconds ?: return@remember 0
        val last = radarState.frames.lastOrNull()?.epochSeconds ?: return@remember 0
        ((last - latestPast) / 60L).toInt().coerceAtLeast(0)
    }
    val pastSummary = if (forecastMinutes > 0) {
        stringResource(R.string.radar_past_nowcast_summary, forecastMinutes)
    } else {
        null
    }
    val captionLines = remember(pastSummary, density.fontScale) {
        formatRadarAttributionLines(pastSummary = pastSummary, fontScale = density.fontScale)
    }
    val attrFontSp = RadarMath.scaledHudFontSp(10f, density.fontScale, maxEffectiveScale = 1.35f).sp
    val attrLineHeightSp = (attrFontSp.value * 1.25f).sp
    val textStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = attrFontSp,
        lineHeight = attrLineHeightSp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        textAlign = TextAlign.End,
    )
    // Calm, borderless map-matched frosted veil so dashed 60 mi range rings never slice behind bare text.
    val scrimShape = RoundedCornerShape(10.dp)
    val useBlurBackdrop = backdrop != null && isGlassBlurSupported()
    val scrimTint = if (colors.isDark) {
        Color(0xFF0B1017).copy(alpha = if (useBlurBackdrop) 0.78f else 0.86f)
    } else {
        Color(0xFFF0F4F8).copy(alpha = if (useBlurBackdrop) 0.82f else 0.88f)
    }
    val inkColor = if (colors.isDark) Color(0xFFE6EBF2).copy(alpha = 0.82f) else colors.ink.copy(alpha = 0.76f)
    val scrimModifier = if (backdrop != null && isGlassBlurSupported()) {
        Modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { scrimShape },
                effects = { blur(8.dp.toPx()) },
                highlight = null,
                shadow = null,
                onDrawSurface = { drawRect(scrimTint) },
            )
            .clip(scrimShape)
    } else {
        Modifier
            .clip(scrimShape)
            .background(scrimTint)
    }

    Column(
        modifier = modifier
            .then(scrimModifier)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        captionLines.forEach { line ->
            Text(
                text = line,
                style = textStyle,
                color = inkColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarLegendAndAttributionRow(
    radarState: RadarState,
    precipUnit: PrecipUnit,
    modifier: Modifier = Modifier,
    showAttributionFooter: Boolean = true,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    var showDbz by rememberSaveable { mutableStateOf(false) }
    val unitLabel = if (showDbz) "dBZ" else RadarMath.precipRateUnitLabel(precipUnit)
    val legendFontSp = RadarMath.scaledHudFontSp(10f, density.fontScale, maxEffectiveScale = 1.25f).sp
    val stopTextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = legendFontSp,
        fontFeatureSettings = "tnum",
    )
    val unitTextStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = legendFontSp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    )
    val formattedStops = remember(showDbz, precipUnit) {
        RadarMath.CALIBRATED_INTENSITY_STOPS.map { stop ->
            val tick = when {
                showDbz -> stop.dbzLabel
                precipUnit == PrecipUnit.INCHES -> stop.inPerHourLabel
                else -> stop.mmPerHourLabel
            }
            stop to "${stop.label}\u00A0$tick"
        }
    }
    val unitWidthPx = remember(unitLabel, unitTextStyle, density) {
        textMeasurer.measure(unitLabel, unitTextStyle).size.width.toFloat()
    }
    val totalSingleRowItemsWidthPx = remember(formattedStops, stopTextStyle, unitWidthPx, density) {
        formattedStops.sumOf { (_, text) ->
            textMeasurer.measure(text, stopTextStyle).size.width
        }.toFloat() + unitWidthPx
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Full-width RainViewer Universal Blue scale + single-row stops & unit label (tap to toggle rate <-> dBZ)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button) { showDbz = !showDbz }
                .semantics(mergeDescendants = true) {
                    stateDescription = "Showing $unitLabel"
                    contentDescription = "Precipitation intensity scale calibrated in $unitLabel. Tap to toggle between rainfall rate and dBZ."
                }
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.5.dp)
                    .clip(CircleShape),
            ) {
                val bands = RadarMath.UNIVERSAL_BLUE_BANDS
                val isRtl = layoutDirection == LayoutDirection.Rtl
                val bandW = size.width / bands.size.toFloat()
                for (i in bands.indices) {
                    val bandIdx = RadarMath.legendBandIndexForPosition(i, bands.size, isRtl)
                    drawRect(
                        color = Color(bands[bandIdx]),
                        topLeft = Offset(i * bandW, 0f),
                        size = Size(bandW + 0.5f, size.height),
                    )
                }
            }
            Spacer(modifier = Modifier.height(5.dp))
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val availablePx = with(density) { maxWidth.toPx() }
                val minStopGapPx = with(density) { 4.dp.toPx() }
                val useTwoRows = RadarMath.shouldUseTwoRowIntensityLegend(
                    availableWidthPx = availablePx,
                    totalStopsWidthPx = totalSingleRowItemsWidthPx,
                    stopCount = formattedStops.size + 1,
                    minGapPx = minStopGapPx,
                )
                if (!useTwoRows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        formattedStops.forEach { (_, text) ->
                            Text(
                                text = text,
                                style = stopTextStyle,
                                color = colors.softInk,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Text(
                            text = unitLabel,
                            style = unitTextStyle,
                            color = colors.ink.copy(alpha = if (colors.isDark) 0.78f else 0.72f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else {
                    // Balanced 2×2 color-keyed grid when ultra-narrow or wide dBZ stops overflow one row.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            formattedStops.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    pair.forEach { (stop, text) ->
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(stop.colorArgb)),
                                            )
                                            Text(
                                                text = text,
                                                style = stopTextStyle,
                                                color = colors.softInk,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Text(
                            text = unitLabel,
                            style = unitTextStyle,
                            color = colors.ink.copy(alpha = if (colors.isDark) 0.78f else 0.72f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        if (showAttributionFooter) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val forecastMinutes = remember(radarState.frames) {
                    if (!radarState.hasForecast) return@remember 0
                    val latestPast = radarState.frames.getOrNull(radarState.latestPastIndex)?.epochSeconds ?: return@remember 0
                    val last = radarState.frames.lastOrNull()?.epochSeconds ?: return@remember 0
                    ((last - latestPast) / 60L).toInt().coerceAtLeast(0)
                }
                val rangeCaption = if (forecastMinutes > 0) {
                    stringResource(R.string.radar_past_nowcast_summary, forecastMinutes)
                } else {
                    "Past 2\u00A0h radar"
                }
                val rangeLines = remember(rangeCaption, density.fontScale) {
                    splitMiddotSeparatedLines(rangeCaption, density.fontScale)
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    rangeLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = if (forecastMinutes > 0) colors.caution else colors.softInk,
                        )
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
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarErrorInline(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val buttonBg = colors.ink.copy(alpha = if (colors.isDark) 0.14f else 0.08f)
    val baseBodySp = MaterialTheme.typography.bodySmall.fontSize.let { if (it.isSp) it.value else 12f }
    val baseActionSp = MaterialTheme.typography.labelMedium.fontSize.let { if (it.isSp) it.value else 12f }
    val bodyFontSp = RadarMath.scaledHudFontSp(baseBodySp, density.fontScale, maxEffectiveScale = 1.50f).sp
    val actionFontSp = RadarMath.scaledHudFontSp(baseActionSp, density.fontScale, maxEffectiveScale = 1.45f).sp
    val messageLines = remember(message, density.fontScale) {
        splitMiddotSeparatedLines(message, density.fontScale)
    }
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .padding(end = 10.dp)
                .semantics(mergeDescendants = true) { contentDescription = message.replace(" · ", ", ") },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = if (messageLines.size > 1) Alignment.Top else Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = if (messageLines.size > 1) 5.dp else 0.dp)
                    .size(6.5.dp)
                    .clip(CircleShape)
                    .background(colors.danger),
            )
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                messageLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = bodyFontSp),
                        color = colors.danger,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button, onClick = onRetry)
                .semantics(mergeDescendants = true) { contentDescription = "Retry loading radar" },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(buttonBg)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RefreshGlyph(
                    color = colors.ink,
                    size = 14.dp,
                )
                Text(
                    text = "Retry",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = actionFontSp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.ink,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarStaleInline(
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val density = LocalDensity.current
    val buttonBg = colors.ink.copy(alpha = if (colors.isDark) 0.14f else 0.08f)
    val baseBodySp = MaterialTheme.typography.bodySmall.fontSize.let { if (it.isSp) it.value else 12f }
    val baseActionSp = MaterialTheme.typography.labelMedium.fontSize.let { if (it.isSp) it.value else 12f }
    val bodyFontSp = RadarMath.scaledHudFontSp(baseBodySp, density.fontScale, maxEffectiveScale = 1.50f).sp
    val actionFontSp = RadarMath.scaledHudFontSp(baseActionSp, density.fontScale, maxEffectiveScale = 1.45f).sp
    val staleLines = remember(density.fontScale) {
        formatWrappedMetadataLines(
            parts = listOf("Radar frames expired", "Showing last loaded"),
            fontScale = density.fontScale,
        )
    }
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .padding(end = 10.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Radar frames expired, showing last loaded"
                },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = if (staleLines.size > 1) Alignment.Top else Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = if (staleLines.size > 1) 5.dp else 0.dp)
                    .size(6.5.dp)
                    .clip(CircleShape)
                    .background(colors.caution),
            )
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                staleLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = bodyFontSp),
                        color = colors.caution,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button, onClick = onRefresh)
                .semantics(mergeDescendants = true) { contentDescription = "Refresh expired radar frames" },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(buttonBg)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RefreshGlyph(
                    color = colors.ink,
                    size = 14.dp,
                )
                Text(
                    text = "Refresh",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = actionFontSp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.ink,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
