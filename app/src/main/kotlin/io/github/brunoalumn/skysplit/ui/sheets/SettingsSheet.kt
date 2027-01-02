package io.github.brunoalumn.skysplit.ui.sheets

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.BuildConfig
import kotlinx.coroutines.delay
import io.github.brunoalumn.skysplit.ui.models.ChevronDisclosureGlyph
import io.github.brunoalumn.skysplit.ui.models.CloseGlyph
import io.github.brunoalumn.skysplit.ui.models.VisibilityGlyph
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.models.formatWrappedMetadataLines
import io.github.brunoalumn.skysplit.ui.models.isAemetInvalidKeyError
import io.github.brunoalumn.skysplit.ui.models.splitMiddotSeparatedLines
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.Formatters
import io.github.brunoalumn.skysplit.core.model.AqiScale
import io.github.brunoalumn.skysplit.core.model.CacheDiagnosticsSnapshot
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.ModelFreshnessEntry
import io.github.brunoalumn.skysplit.core.model.ModelFreshnessStatus
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.PressureUnit
import io.github.brunoalumn.skysplit.core.model.SettingsScrollTarget
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlin.math.roundToInt

private val THEME_MODE_OPTIONS = listOf(
    ThemeMode.SYSTEM to "System",
    ThemeMode.LIGHT to "Light",
    ThemeMode.DARK to "True Black",
)
private val TEMP_UNIT_OPTIONS = listOf(
    TempUnit.CELSIUS to "°C",
    TempUnit.FAHRENHEIT to "°F",
)
private val WIND_UNIT_OPTIONS = listOf(
    WindUnit.KMH to "km/h",
    WindUnit.MPH to "mph",
    WindUnit.KNOTS to "kt",
    WindUnit.MS to "m/s",
)
private val PRECIP_UNIT_OPTIONS = listOf(
    PrecipUnit.MM to "mm",
    PrecipUnit.INCHES to "in",
)
private val PRESSURE_UNIT_OPTIONS = listOf(
    PressureUnit.HPA to "hPa",
    PressureUnit.INHG to "inHg",
    PressureUnit.MMHG to "mmHg",
)
private val CLOCK_FORMAT_OPTIONS = listOf(
    ClockFormat.SYSTEM to "System",
    ClockFormat.H12 to "12\u00A0h",
    ClockFormat.H24 to "24\u00A0h",
)
private val AQI_SCALE_OPTIONS = listOf(
    AqiScale.EUROPEAN to "EAQI",
    AqiScale.US to "US AQI",
)
private val RAIN_THRESHOLD_VALUES = listOf(2.0, 3.0, 6.0, 10.0)
private val TEMP_SPREAD_VALUES = listOf(3.0, 5.0, 7.0, 10.0)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale
    val useStackedFields = shouldStackSheetAccessory(fontScale)
    val settings = state.settings
    val syncState = state.syncState
    val updateState = state.updateState

    var notificationPermissionDenied by rememberSaveable { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }
    var showPassphraseSection by rememberSaveable { mutableStateOf(false) }
    // Not saveable: a secret doesn't belong in the saved state of the activity.
    var passphraseDraft by remember { mutableStateOf(syncState.passphrase) }
    var passphraseBaseline by remember { mutableStateOf(syncState.passphrase) }
    var passphraseFeedback by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }
    var copiedAddressNotice by remember { mutableStateOf(false) }
    var copiedHaUrlNotice by remember { mutableStateOf(false) }
    var aemetKeyDraft by rememberSaveable { mutableStateOf("") }
    var showAemetDraft by remember { mutableStateOf(false) }
    var aemetFeedback by remember { mutableStateOf<String?>(null) }
    var peerHostDraft by rememberSaveable { mutableStateOf("") }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    var aemetSectionTopPx by remember { mutableIntStateOf(-1) }
    var didAutoScrollToAemet by remember(state.settingsScrollTarget) { mutableStateOf(false) }

    LaunchedEffect(state.settingsScrollTarget, aemetSectionTopPx) {
        if (state.settingsScrollTarget == SettingsScrollTarget.AEMET_KEY &&
            aemetSectionTopPx >= 0 &&
            !didAutoScrollToAemet
        ) {
            didAutoScrollToAemet = true
            scrollState.animateScrollTo((aemetSectionTopPx - 16).coerceAtLeast(0))
        }
    }

    LaunchedEffect(copiedNotice) {
        if (copiedNotice) {
            delay(2500L)
            copiedNotice = false
        }
    }

    LaunchedEffect(syncState.passphrase) {
        if (passphraseDraft == passphraseBaseline) {
            passphraseDraft = syncState.passphrase
        }
        passphraseBaseline = syncState.passphrase
    }

    // Closing the sheet keeps what was typed, also without Save.
    val currentActions by rememberUpdatedState(actions)
    DisposableEffect(Unit) {
        onDispose {
            passphraseToKeep(passphraseDraft, passphraseBaseline)?.let { currentActions.setSyncPassphrase(it) }
        }
    }

    LaunchedEffect(passphraseFeedback) {
        if (passphraseFeedback != null) {
            delay(2500L)
            passphraseFeedback = null
        }
    }

    LaunchedEffect(copiedAddressNotice) {
        if (copiedAddressNotice) {
            delay(2500L)
            copiedAddressNotice = false
        }
    }

    LaunchedEffect(copiedHaUrlNotice) {
        if (copiedHaUrlNotice) {
            delay(2500L)
            copiedHaUrlNotice = false
        }
    }

    LaunchedEffect(aemetFeedback) {
        if (aemetFeedback != null) {
            delay(3000L)
            aemetFeedback = null
        }
    }

    LaunchedEffect(showDiagnostics) {
        if (showDiagnostics) {
            actions.refreshCacheDiagnostics()
        }
    }

    // Battery efficiency: run Tailscale peer discovery ONLY while SettingsSheet is open and sync is enabled.
    DisposableEffect(syncState.isEnabled) {
        if (syncState.isEnabled) {
            actions.startPeerDiscovery()
        }
        onDispose {
            actions.stopPeerDiscovery()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            notificationPermissionDenied = false
            actions.setDivergenceAlerts(true)
        } else {
            notificationPermissionDenied = true
        }
    }

    val onDivergenceToggle: (Boolean) -> Unit = remember(context, actions, notificationPermissionLauncher) {
        { enable ->
            if (!enable) {
                notificationPermissionDenied = false
                actions.setDivergenceAlerts(false)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    notificationPermissionDenied = false
                    actions.setDivergenceAlerts(true)
                } else {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                notificationPermissionDenied = false
                actions.setDivergenceAlerts(true)
            }
        }
    }

    val onSetThemeMode = remember(actions) { actions::setThemeMode }
    val onSetTempUnit = remember(actions) { actions::setTempUnit }
    val onSetWindUnit = remember(actions) { actions::setWindUnit }
    val onSetPrecipUnit = remember(actions) { actions::setPrecipUnit }
    val onSetPressureUnit = remember(actions) { actions::setPressureUnit }
    val onSetClockFormat = remember(actions) { actions::setClockFormat }
    val onSetWeightByAccuracy = remember(actions) { actions::setWeightConsensusByAccuracy }
    val onSetShowAirQuality = remember(actions) { actions::setShowAirQuality }
    val onSetAqiScale = remember(actions) { actions::setAqiScale }
    val onSetSevereAlerts = remember(actions) { actions::setSevereWeatherAlerts }
    val onSetRainStartingAlerts = remember(actions) { actions::setRainStartingAlerts }
    val onSetAlertRainThreshold = remember(actions) { actions::setAlertRainThresholdMm }
    val onSetAlertTempSpread = remember(actions) { actions::setAlertTempSpreadC }
    val onSetQuietHoursEnabled = remember(actions) { actions::setQuietHoursEnabled }
    val onSetSyncEnabled = remember(actions) { actions::setSyncEnabled }
    val onSyncNow = remember(actions) { actions::syncNow }
    val onSetSyncApiKeys = remember(actions) { actions::setSyncApiKeys }
    val onSetHomeAssistantApiEnabled = remember(actions) { actions::setHomeAssistantApiEnabled }
    val onSetAutoCheckUpdates = remember(actions) { actions::setAutoCheckUpdates }
    val onCheckForUpdates = remember(actions) { actions::checkForUpdates }
    val onDownloadUpdate = remember(actions) { actions::downloadUpdate }
    val onInstallReadyUpdate = remember(actions) { actions::installReadyUpdate }
    val onRefreshDiagnostics = remember(actions) { actions::refreshCacheDiagnostics }
    val onClearTileCache = remember(actions) { actions::clearRadarTileCache }

    fun submitPeerHost() {
        val trimmed = peerHostDraft.trim()
        if (trimmed.isNotEmpty()) {
            actions.addSyncPeer(trimmed)
            peerHostDraft = ""
        }
    }

    fun submitAemetKey() {
        val trimmed = aemetKeyDraft.trim()
        if (trimmed.isNotEmpty()) {
            actions.setAemetApiKey(trimmed)
            aemetKeyDraft = ""
            showAemetDraft = false
            aemetFeedback = if (syncState.isEnabled && syncState.syncApiKeys) {
                "Key saved · syncing to tailnet"
            } else {
                "Key saved"
            }
        }
    }

    SkysplitScrollableSheet(
        title = "Settings",
        onDismiss = onDismiss,
        bodySpacing = 20.dp,
        bottomPadding = 28.dp,
        scrollState = scrollState,
    ) {
            // 1. APPEARANCE
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "Appearance")
                MinimalSegmentedStrip(
                    options = THEME_MODE_OPTIONS,
                    selected = settings.themeMode,
                    onSelect = onSetThemeMode,
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 2. UNITS
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetSectionLabel(text = "Units")

                UnitRowLabel(title = "Temperature") {
                    MinimalSegmentedStrip(
                        options = TEMP_UNIT_OPTIONS,
                        selected = settings.tempUnit,
                        onSelect = onSetTempUnit,
                    )
                }

                UnitRowLabel(title = "Wind") {
                    MinimalSegmentedStrip(
                        options = WIND_UNIT_OPTIONS,
                        selected = settings.windUnit,
                        onSelect = onSetWindUnit,
                    )
                }

                UnitRowLabel(title = "Precipitation") {
                    MinimalSegmentedStrip(
                        options = PRECIP_UNIT_OPTIONS,
                        selected = settings.precipUnit,
                        onSelect = onSetPrecipUnit,
                    )
                }

                UnitRowLabel(title = "Pressure") {
                    MinimalSegmentedStrip(
                        options = PRESSURE_UNIT_OPTIONS,
                        selected = settings.pressureUnit,
                        onSelect = onSetPressureUnit,
                    )
                }

                UnitRowLabel(title = "Clock") {
                    MinimalSegmentedStrip(
                        options = CLOCK_FORMAT_OPTIONS,
                        selected = settings.clockFormat,
                        onSelect = onSetClockFormat,
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 3. CONSENSUS
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "Consensus")

                SettingsToggleRow(
                    title = "Weight consensus by accuracy",
                    subtitle = "Weight models by 30-day local verification",
                    checked = settings.weightConsensusByAccuracy,
                    onCheckedChange = onSetWeightByAccuracy,
                )

                SettingsToggleRow(
                    title = "Air quality & pollen",
                    subtitle = "Open-Meteo AQI, PM2.5, ozone & pollen",
                    checked = settings.showAirQuality,
                    onCheckedChange = onSetShowAirQuality,
                )

                if (settings.showAirQuality) {
                    UnitRowLabel(title = "Air quality index") {
                        MinimalSegmentedStrip(
                            options = AQI_SCALE_OPTIONS,
                            selected = settings.aqiScale,
                            onSelect = onSetAqiScale,
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 4. DIVERGENCE & RAIN ALERTS
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetSectionLabel(text = "Alerts")

                SettingsToggleRow(
                    title = "Alert when models disagree",
                    subtitle = "Rain, gusts, or temperature spread alerts",
                    checked = settings.divergenceAlertsEnabled,
                    onCheckedChange = onDivergenceToggle,
                )

                if (notificationPermissionDenied) {
                    Text(
                        text = "Notification permission is required to enable alerts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.caution,
                    )
                }

                if (settings.divergenceAlertsEnabled) {
                    SettingsToggleRow(
                        title = "Severe weather advisories",
                        subtitle = "Official warnings & extreme consensus gusts, rain, or heat",
                        checked = settings.severeWeatherAlertsEnabled,
                        onCheckedChange = onSetSevereAlerts,
                    )

                    SettingsToggleRow(
                        title = "Rain starting within 2\u00A0h",
                        subtitle = "Consensus rain onset within 2 hours",
                        checked = settings.rainStartingAlertsEnabled,
                        onCheckedChange = onSetRainStartingAlerts,
                    )

                    val rainPresets = remember(settings.precipUnit) {
                        RAIN_THRESHOLD_VALUES.map { mm ->
                            val label = if (settings.precipUnit == PrecipUnit.INCHES) {
                                "${Formatters.formatNumber(mm / 25.4, 2)}\u00A0in"
                            } else {
                                "${Formatters.formatNumber(mm, 0)}\u00A0mm"
                            }
                            mm to label
                        }
                    }
                    val nearestRainPreset = remember(settings.alertRainThresholdMm) {
                        RAIN_THRESHOLD_VALUES.minByOrNull { kotlin.math.abs(it - settings.alertRainThresholdMm) } ?: 3.0
                    }
                    UnitRowLabel(title = "Rain split threshold (3\u00A0h)") {
                        MinimalSegmentedStrip(
                            options = rainPresets,
                            selected = nearestRainPreset,
                            onSelect = onSetAlertRainThreshold,
                        )
                    }

                    val tempPresets = remember(settings.tempUnit) {
                        TEMP_SPREAD_VALUES.map { deltaC ->
                            val display = if (settings.tempUnit == TempUnit.FAHRENHEIT) {
                                deltaC * 1.8
                            } else {
                                deltaC
                            }
                            deltaC to "${Formatters.formatNumber(display, 0)}°"
                        }
                    }
                    val nearestTempPreset = remember(settings.alertTempSpreadC) {
                        TEMP_SPREAD_VALUES.minByOrNull { kotlin.math.abs(it - settings.alertTempSpreadC) } ?: 5.0
                    }
                    UnitRowLabel(title = "Temperature spread threshold") {
                        MinimalSegmentedStrip(
                            options = tempPresets,
                            selected = nearestTempPreset,
                            onSelect = onSetAlertTempSpread,
                        )
                    }

                    val use24HourClock = remember(settings.clockFormat, context) {
                        when (settings.clockFormat) {
                            ClockFormat.H24 -> true
                            ClockFormat.H12 -> false
                            ClockFormat.SYSTEM -> DateFormat.is24HourFormat(context)
                        }
                    }
                    val quietRangeLabel = remember(settings.quietHoursStartHour, settings.quietHoursEndHour, use24HourClock) {
                        "${formatHourLabel(settings.quietHoursStartHour, use24HourClock)} – ${formatHourLabel(settings.quietHoursEndHour, use24HourClock)}"
                    }
                    SettingsToggleRow(
                        title = "Quiet hours",
                        subtitle = if (settings.quietHoursEnabled) {
                            "Silence notifications between $quietRangeLabel"
                        } else {
                            "Notifications allowed at any hour"
                        },
                        checked = settings.quietHoursEnabled,
                        onCheckedChange = onSetQuietHoursEnabled,
                    )

                    if (settings.quietHoursEnabled) {
                        val onStepQuietStart: (Int) -> Unit = remember(actions, settings.quietHoursStartHour, settings.quietHoursEndHour) {
                            { delta ->
                                actions.setQuietHoursWindow(
                                    startHour = settings.quietHoursStartHour + delta,
                                    endHour = settings.quietHoursEndHour,
                                )
                            }
                        }
                        val onStepQuietEnd: (Int) -> Unit = remember(actions, settings.quietHoursStartHour, settings.quietHoursEndHour) {
                            { delta ->
                                actions.setQuietHoursWindow(
                                    startHour = settings.quietHoursStartHour,
                                    endHour = settings.quietHoursEndHour + delta,
                                )
                            }
                        }
                        if (useStackedFields) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HourStepperPill(
                                    label = "From",
                                    hour = settings.quietHoursStartHour,
                                    use24Hour = use24HourClock,
                                    onStep = onStepQuietStart,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                HourStepperPill(
                                    label = "Until",
                                    hour = settings.quietHoursEndHour,
                                    use24Hour = use24HourClock,
                                    onStep = onStepQuietEnd,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        } else {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HourStepperPill(
                                    label = "From",
                                    hour = settings.quietHoursStartHour,
                                    use24Hour = use24HourClock,
                                    onStep = onStepQuietStart,
                                )
                                HourStepperPill(
                                    label = "Until",
                                    hour = settings.quietHoursEndHour,
                                    use24Hour = use24HourClock,
                                    onStep = onStepQuietEnd,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 4. TAILSCALE SYNC
            val syncNowMillis = remember(syncState.peers, syncState.isSyncing, syncState.lastSummary) {
                System.currentTimeMillis()
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetSectionLabel(text = "Tailscale sync")

                SettingsToggleRow(
                    title = "Sync across devices",
                    subtitle = "Cities, models, units, accuracy & AEMET key over Tailscale",
                    checked = syncState.isEnabled,
                    onCheckedChange = onSetSyncEnabled,
                )

                if (syncState.isEnabled) {
                    val localAddr = syncState.localAddress?.takeIf { it.isNotBlank() }
                    val isTailscaleConnected = localAddr != null
                    val statusHeadline = if (localAddr != null) {
                        "Tailnet · $localAddr"
                    } else {
                        "Tailscale offline"
                    }
                    val statusHeadlineLines = remember(localAddr, fontScale) {
                        if (localAddr != null) {
                            formatWrappedMetadataLines(listOf("Tailnet", localAddr), fontScale)
                        } else {
                            listOf("Tailscale offline")
                        }
                    }
                    val listenerLabel = when {
                        syncState.isListening -> "Listening"
                        isTailscaleConnected -> "Ready"
                        else -> null
                    }
                    val lastSyncSummary = remember(syncState.peers, syncNowMillis) {
                        formatTailnetLastSyncSummary(syncState.peers, syncNowMillis)
                    }
                    val lastSyncLines = remember(lastSyncSummary, fontScale) {
                        if (lastSyncSummary != null) {
                            splitMiddotSeparatedLines(lastSyncSummary, fontScale)
                        } else {
                            listOf("Add a peer below or pair from another device")
                        }
                    }

                    // Live Tailscale status flattened directly onto sheetSurface (zero wash-in-wash box)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    contentDescription = buildString {
                                        append(statusHeadline.replace(" · ", ", "))
                                        if (listenerLabel != null) {
                                            append(". Status: ")
                                            append(listenerLabel)
                                        }
                                        if (lastSyncSummary != null) {
                                            append(". ")
                                            append(lastSyncSummary.replace(" · ", ", "))
                                        }
                                    }
                                },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.padding(end = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = if (statusHeadlineLines.size > 1) Alignment.Top else Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = if (statusHeadlineLines.size > 1) 7.dp else 0.dp)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (isTailscaleConnected) colors.positive else colors.softInk),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    statusHeadlineLines.forEachIndexed { idx, line ->
                                        Text(
                                            text = line,
                                            style = if (idx == 0) {
                                                MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = FontWeight.Medium,
                                                    fontFeatureSettings = "tnum",
                                                )
                                            } else {
                                                MaterialTheme.typography.bodySmall.copy(
                                                    fontWeight = FontWeight.Medium,
                                                    fontFeatureSettings = "tnum",
                                                )
                                            },
                                            color = if (idx == 0) colors.ink else colors.softInk,
                                        )
                                    }
                                }
                            }
                            if (listenerLabel != null) {
                                Text(
                                    text = listenerLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                    color = if (syncState.isListening) colors.positive else colors.softInk,
                                )
                            }
                        }

                        if (!isTailscaleConnected) {
                            Text(
                                text = "Connect Tailscale on this device to sync.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                        } else {
                            val onCopyIp = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                if (clipboard != null) {
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText("Skysplit Tailscale IP", localAddr),
                                    )
                                    copiedAddressNotice = true
                                }
                            }
                            if (useStackedFields) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    lastSyncLines.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = colors.softInk,
                                        )
                                    }
                                    InlineActionTextButton(
                                        label = if (copiedAddressNotice) "Copied IP" else "Copy IP",
                                        onClick = onCopyIp,
                                        horizontalPadding = 0.dp,
                                    )
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(1.dp),
                                    ) {
                                        lastSyncLines.forEach { line ->
                                            Text(
                                                text = line,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                                color = colors.softInk,
                                            )
                                        }
                                    }
                                    InlineActionTextButton(
                                        label = if (copiedAddressNotice) "Copied IP" else "Copy IP",
                                        onClick = onCopyIp,
                                    )
                                }
                            }
                        }
                        if (syncState.isAccuracyMeshActive) {
                            val peerCount = syncState.peers.size
                            val meshLines = remember(peerCount, fontScale) {
                                if (peerCount > 0) {
                                    formatWrappedMetadataLines(
                                        parts = listOf("Accuracy mesh", Formatters.formatCount(peerCount, "peer", "peers")),
                                        fontScale = fontScale,
                                    )
                                } else {
                                    listOf("Accuracy mesh active")
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                meshLines.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = colors.positive,
                                    )
                                }
                            }
                        }
                    }

                    // Calm Sync now CTA: demoted to disabled outline while offline
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MinimalOutlineButton(
                            label = if (isTailscaleConnected && syncState.isSyncing) "Syncing…" else "Sync now",
                            enabled = isTailscaleConnected && !syncState.isSyncing,
                            onClick = onSyncNow,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val syncErr = syncState.lastError?.takeIf { it.isNotBlank() }
                        val syncSummary = syncState.lastSummary?.takeIf { it.isNotBlank() }
                        if (syncErr != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {}
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.5.dp)
                                        .clip(CircleShape)
                                        .background(colors.danger),
                                )
                                Text(
                                    text = humanizeSyncError(syncErr),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.danger,
                                )
                            }
                        } else if (syncSummary != null) {
                            Text(
                                text = syncSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Sync AEMET key",
                        subtitle = "Share your AEMET key with tailnet peers",
                        checked = syncState.syncApiKeys,
                        onCheckedChange = onSetSyncApiKeys,
                    )

                    // Discovered nearby peers not yet saved (hairline-editorial rows)
                    val configuredHosts = remember(syncState.peers) {
                        syncState.peers.map { it.host.lowercase() }.toSet()
                    }
                    val unaddedNearby = remember(syncState.nearbyPeers, configuredHosts) {
                        syncState.nearbyPeers.filter { it.host.lowercase() !in configuredHosts }
                    }

                    if (unaddedNearby.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Discovered on tailnet",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            unaddedNearby.forEachIndexed { idx, peer ->
                                key(peer.host) {
                                    if (idx > 0) {
                                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                                    }
                                    if (useStackedFields) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = peer.deviceName.ifBlank { peer.host },
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                color = colors.ink,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (peer.deviceName.isNotBlank()) {
                                                Text(
                                                    text = peer.host,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = colors.softInk,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            InlineActionTextButton(
                                                label = "Add",
                                                onClick = { actions.addSyncPeer(peer.host) },
                                                horizontalPadding = 0.dp,
                                            )
                                        }
                                    } else {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .sizeIn(minHeight = 52.dp)
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp),
                                            ) {
                                                Text(
                                                    text = peer.deviceName.ifBlank { peer.host },
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                    color = colors.ink,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (peer.deviceName.isNotBlank()) {
                                                    Text(
                                                        text = peer.host,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.softInk,
                                                    )
                                                }
                                            }
                                            InlineActionTextButton(
                                                label = "Add",
                                                onClick = { actions.addSyncPeer(peer.host) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Remembered & configured peers list (hairline-divided editorial rows)
                    if (syncState.peers.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Tailnet devices",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            syncState.peers.forEachIndexed { idx, peer ->
                                key(peer.host) {
                                    if (idx > 0) {
                                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                                    }
                                    val onPingPeer = remember(actions, peer.host) { { actions.pingSyncPeer(peer.host) } }
                                    val onRemovePeer = remember(actions, peer.host) { { actions.removeSyncPeer(peer.host) } }
                                    SyncPeerRow(
                                        peer = peer,
                                        nowMillis = syncNowMillis,
                                        useStackedActions = useStackedFields,
                                        onPing = onPingPeer,
                                        onRemove = onRemovePeer,
                                    )
                                }
                            }
                        }
                    }

                    // Add peer manually (stacks cleanly at >= 1.5x Dynamic Type so input never crushes)
                    if (useStackedFields) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MinimalTextField(
                                value = peerHostDraft,
                                onValueChange = { peerHostDraft = it },
                                placeholder = "100.x.y.z or host.ts.net",
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                onKeyboardAction = { submitPeerHost() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MinimalOutlineButton(
                                label = "Add peer",
                                enabled = peerHostDraft.trim().isNotEmpty(),
                                onClick = ::submitPeerHost,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MinimalTextField(
                                value = peerHostDraft,
                                onValueChange = { peerHostDraft = it },
                                placeholder = "100.x.y.z or host.ts.net",
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                onKeyboardAction = { submitPeerHost() },
                                modifier = Modifier.weight(1f),
                            )
                            MinimalOutlineButton(
                                label = "Add",
                                enabled = peerHostDraft.trim().isNotEmpty(),
                                onClick = ::submitPeerHost,
                            )
                        }
                    }

                    // Optional passphrase (collapsed by default — not required on Tailscale)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .sizeIn(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { showPassphraseSection = !showPassphraseSection }
                                .semantics(mergeDescendants = true) {
                                    stateDescription = if (showPassphraseSection) "Expanded" else "Collapsed"
                                }
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "Optional passphrase",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = colors.ink,
                                )
                                Text(
                                    text = if (syncState.passphrase.isEmpty()) {
                                        "Not required on Tailscale"
                                    } else {
                                        "Custom passphrase active"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.softInk,
                                )
                            }
                            ChevronDisclosureGlyph(
                                expanded = showPassphraseSection,
                                color = colors.softInk,
                                size = 14.dp,
                            )
                        }

                        if (showPassphraseSection) {
                            val trimmedPassphraseDraft = passphraseDraft.trim()
                            val hasPendingPassphraseEdit = trimmedPassphraseDraft != syncState.passphrase
                            val commitPassphraseDraft = {
                                if (hasPendingPassphraseEdit) {
                                    copiedNotice = false
                                    actions.setSyncPassphrase(trimmedPassphraseDraft)
                                    passphraseDraft = trimmedPassphraseDraft
                                    passphraseBaseline = trimmedPassphraseDraft
                                    passphraseFeedback = if (trimmedPassphraseDraft.isEmpty()) {
                                        "Passphrase cleared"
                                    } else {
                                        "Passphrase saved"
                                    }
                                }
                            }
                            MinimalTextField(
                                value = passphraseDraft,
                                onValueChange = {
                                    copiedNotice = false
                                    passphraseFeedback = null
                                    passphraseDraft = it
                                },
                                placeholder = "Leave blank on Tailscale",
                                isSecret = true,
                                revealSecret = showPassphrase,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                onKeyboardAction = { commitPassphraseDraft() },
                                trailing = {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) { showPassphrase = !showPassphrase }
                                            .semantics {
                                                contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase"
                                                stateDescription = if (showPassphrase) "Visible" else "Hidden"
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        VisibilityGlyph(
                                            visible = showPassphrase,
                                            color = colors.softInk,
                                            size = 18.dp,
                                        )
                                    }
                                },
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (hasPendingPassphraseEdit) {
                                    MinimalOutlineButton(
                                        label = "Save",
                                        onClick = commitPassphraseDraft,
                                    )
                                }
                                MinimalOutlineButton(
                                    label = "Generate",
                                    onClick = {
                                        copiedNotice = false
                                        passphraseFeedback = null
                                        // Reset baseline so LaunchedEffect adopts the newly generated passphrase.
                                        passphraseDraft = passphraseBaseline
                                        actions.generateSyncPassphrase()
                                    },
                                )
                                MinimalOutlineButton(
                                    label = if (copiedNotice) "Copied" else "Copy",
                                    enabled = trimmedPassphraseDraft.isNotEmpty() || syncState.passphrase.isNotEmpty(),
                                    onClick = {
                                        val secretToCopy = if (hasPendingPassphraseEdit && trimmedPassphraseDraft.isNotEmpty()) {
                                            commitPassphraseDraft()
                                            trimmedPassphraseDraft
                                        } else {
                                            syncState.passphrase
                                        }
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        if (clipboard != null && secretToCopy.isNotEmpty()) {
                                            clipboard.setPrimaryClip(
                                                SyncClipboardHelper.createSensitiveClip(
                                                    label = "Skysplit Sync Passphrase",
                                                    secret = secretToCopy,
                                                ),
                                            )
                                            copiedNotice = true
                                        }
                                    },
                                )
                                if (syncState.passphrase.isNotEmpty() || passphraseDraft.isNotEmpty()) {
                                    MinimalOutlineButton(
                                        label = "Clear",
                                        onClick = {
                                            copiedNotice = false
                                            showPassphrase = false
                                            passphraseDraft = ""
                                            passphraseBaseline = ""
                                            actions.setSyncPassphrase("")
                                            passphraseFeedback = "Passphrase cleared"
                                        },
                                    )
                                }
                            }
                            if (passphraseFeedback != null) {
                                Text(
                                    text = passphraseFeedback.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.positive,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 4b. HOME ASSISTANT LOCAL / TAILSCALE API
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "Home Assistant")

                SettingsToggleRow(
                    title = "Local & Tailscale JSON API",
                    subtitle = "Read-only JSON API on port ${syncState.homeAssistantApiPort}",
                    checked = settings.homeAssistantApiEnabled,
                    onCheckedChange = onSetHomeAssistantApiEnabled,
                )

                if (settings.homeAssistantApiEnabled) {
                    val tailscaleHost = syncState.localAddress?.takeIf { it.isNotBlank() }
                    val haHost = tailscaleHost ?: "127.0.0.1"
                    val formattedHost = if (':' in haHost && !haHost.startsWith('[')) "[$haHost]" else haHost
                    val haUrl = "http://$formattedHost:${syncState.homeAssistantApiPort}"
                    val haStatusLabel = if (syncState.isHomeAssistantApiRunning) "Running" else "Starting…"

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.padding(end = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (syncState.isHomeAssistantApiRunning) colors.positive else colors.softInk),
                                )
                                Text(
                                    text = haUrl,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = colors.ink,
                                )
                            }
                            Text(
                                text = haStatusLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (syncState.isHomeAssistantApiRunning) colors.positive else colors.softInk,
                            )
                        }

                        val onCopyHaUrl = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("Skysplit Home Assistant URL", haUrl),
                                )
                                copiedHaUrlNotice = true
                            }
                        }
                        val haCaption = if (tailscaleHost != null) {
                            "Add in Home Assistant's Skysplit integration"
                        } else {
                            "Connect Tailscale for tailnet access (loopback active)"
                        }
                        if (useStackedFields) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = haCaption,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.softInk,
                                )
                                InlineActionTextButton(
                                    label = if (copiedHaUrlNotice) "Copied URL" else "Copy URL",
                                    onClick = onCopyHaUrl,
                                    horizontalPadding = 0.dp,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = haCaption,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.softInk,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                )
                                InlineActionTextButton(
                                    label = if (copiedHaUrlNotice) "Copied URL" else "Copy URL",
                                    onClick = onCopyHaUrl,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 5. AEMET API KEY (flattened directly onto sheetSurface — zero wash-in-wash box)
            val aemetError = state.comparisonData?.forecasts?.get(WeatherModel.AEMET)?.error
            val isAemetKeyRejected = syncState.hasAemetKey &&
                !aemetError.isNullOrBlank() &&
                isAemetInvalidKeyError(aemetError)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        aemetSectionTopPx = coords.positionInParent().y.roundToInt()
                    },
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SheetSectionLabel(text = "AEMET Spain")

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "AEMET OpenData key",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                        )
                        val aemetSubtitleLines = remember(
                            syncState.hasAemetKey,
                            isAemetKeyRejected,
                            syncState.isEnabled,
                            syncState.syncApiKeys,
                            fontScale,
                        ) {
                            when {
                                !syncState.hasAemetKey -> formatWrappedMetadataLines(
                                    listOf("Spain 1\u00A0h model", "Free key at opendata.aemet.es"),
                                    fontScale,
                                )
                                isAemetKeyRejected -> listOf("Key rejected by AEMET — check or replace below")
                                syncState.isEnabled && syncState.syncApiKeys -> formatWrappedMetadataLines(
                                    listOf("Spain 1\u00A0h model", "Syncs over Tailscale"),
                                    fontScale,
                                )
                                else -> listOf("Spain 1\u00A0h model")
                            }
                        }
                        aemetSubtitleLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isAemetKeyRejected) colors.caution else colors.softInk,
                            )
                        }
                    }

                    val syncedFrom = syncState.aemetKeySyncedFromPeer?.trim()?.takeIf { it.isNotEmpty() }
                    val statusLines = remember(syncState.hasAemetKey, isAemetKeyRejected, syncedFrom, fontScale) {
                        when {
                            !syncState.hasAemetKey -> listOf("Not set")
                            isAemetKeyRejected -> listOf("Rejected")
                            syncedFrom != null -> formatWrappedMetadataLines(listOf("Synced", syncedFrom), fontScale)
                            else -> listOf("Saved")
                        }
                    }
                    val statusTint = when {
                        !syncState.hasAemetKey -> colors.softInk
                        isAemetKeyRejected -> colors.caution
                        else -> colors.positive
                    }
                    Row(
                        verticalAlignment = if (statusLines.size > 1) Alignment.Top else Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (syncState.hasAemetKey) {
                            Box(
                                modifier = Modifier
                                    .padding(top = if (statusLines.size > 1) 5.dp else 0.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusTint),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            statusLines.forEach { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (syncState.hasAemetKey) FontWeight.Medium else FontWeight.Normal,
                                    ),
                                    color = statusTint,
                                    maxLines = if (useStackedFields) 2 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                if (syncState.hasAemetKey && syncState.aemetApiKeyPreview.isNotBlank()) {
                    if (useStackedFields) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = syncState.aemetApiKeyPreview,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            MinimalOutlineButton(
                                label = "Clear key",
                                onClick = {
                                    actions.setAemetApiKey("")
                                    aemetFeedback = "Key cleared"
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = syncState.aemetApiKeyPreview,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                            )
                            MinimalOutlineButton(
                                label = "Clear",
                                onClick = {
                                    actions.setAemetApiKey("")
                                    aemetFeedback = "Key cleared"
                                },
                            )
                        }
                    }
                }

                if (useStackedFields) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MinimalTextField(
                            value = aemetKeyDraft,
                            onValueChange = { aemetKeyDraft = it },
                            placeholder = if (syncState.hasAemetKey) "Replace API key" else "Paste API key",
                            isSecret = true,
                            revealSecret = showAemetDraft,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            onKeyboardAction = { submitAemetKey() },
                            modifier = Modifier.fillMaxWidth(),
                            trailing = {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { showAemetDraft = !showAemetDraft }
                                        .semantics {
                                            contentDescription = if (showAemetDraft) "Hide AEMET key" else "Show AEMET key"
                                            stateDescription = if (showAemetDraft) "Visible" else "Hidden"
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    VisibilityGlyph(
                                        visible = showAemetDraft,
                                        color = colors.softInk,
                                        size = 18.dp,
                                    )
                                }
                            },
                        )
                        MinimalOutlineButton(
                            label = "Save key",
                            enabled = aemetKeyDraft.trim().isNotEmpty(),
                            onClick = ::submitAemetKey,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MinimalTextField(
                            value = aemetKeyDraft,
                            onValueChange = { aemetKeyDraft = it },
                            placeholder = if (syncState.hasAemetKey) "Replace API key" else "Paste API key",
                            isSecret = true,
                            revealSecret = showAemetDraft,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            onKeyboardAction = { submitAemetKey() },
                            modifier = Modifier.weight(1f),
                            trailing = {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { showAemetDraft = !showAemetDraft }
                                        .semantics {
                                            contentDescription = if (showAemetDraft) "Hide AEMET key" else "Show AEMET key"
                                            stateDescription = if (showAemetDraft) "Visible" else "Hidden"
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    VisibilityGlyph(
                                        visible = showAemetDraft,
                                        color = colors.softInk,
                                        size = 18.dp,
                                    )
                                }
                            },
                        )
                        MinimalOutlineButton(
                            label = "Save",
                            enabled = aemetKeyDraft.trim().isNotEmpty(),
                            onClick = ::submitAemetKey,
                        )
                    }
                }

                if (aemetFeedback != null) {
                    val feedbackLines = remember(aemetFeedback, fontScale) {
                        splitMiddotSeparatedLines(aemetFeedback.orEmpty(), fontScale)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        feedbackLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.positive,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 5. APP UPDATE (GITHUB RELEASES)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "App update")

                SettingsToggleRow(
                    title = "Auto-check GitHub Releases",
                    subtitle = "Installed version v${BuildConfig.VERSION_NAME}",
                    checked = settings.autoCheckUpdates,
                    onCheckedChange = onSetAutoCheckUpdates,
                )

                val updateStatusText = when {
                    updateState.readyApkPath != null -> {
                        "v${updateState.availableVersion ?: "Update"} ready to install"
                    }

                    updateState.isDownloading -> {
                        val pct = (updateState.downloadProgress * 100f).roundToInt().coerceIn(0, 100)
                        "Downloading v${updateState.availableVersion.orEmpty()} · $pct%"
                    }

                    updateState.isChecking -> "Checking GitHub Releases…"
                    updateState.errorMessage != null -> updateState.errorMessage
                    updateState.availableVersion != null -> "v${updateState.availableVersion} available"
                    updateState.lastCheckedMillis != null -> "Up to date"
                    else -> "GitHub Releases · ${BuildConfig.GITHUB_ORG}/${BuildConfig.GITHUB_REPO}"
                }

                val updateStatusLines = remember(updateState, fontScale) {
                    splitMiddotSeparatedLines(updateStatusText, fontScale)
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    updateStatusLines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = if (updateState.errorMessage != null) colors.danger else colors.softInk,
                        )
                    }
                }

                if (updateState.isDownloading) {
                    LinearProgressIndicator(
                        progress = { updateState.downloadProgress.coerceIn(0f, 1f) },
                        color = colors.ink,
                        trackColor = colors.wash,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                    )
                }

                val releaseNotes = updateState.releaseNotes?.trim().orEmpty()
                if (releaseNotes.isNotBlank() && updateState.availableVersion != null) {
                    Text(
                        text = releaseNotes,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val (actionLabel, actionEnabled, onPrimaryUpdateAction) = when {
                    updateState.readyApkPath != null -> Triple(
                        "Install v${updateState.availableVersion ?: "update"}",
                        true,
                        onInstallReadyUpdate,
                    )

                    updateState.isDownloading -> Triple(
                        "Downloading…",
                        false,
                        {},
                    )

                    updateState.availableVersion != null && !updateState.downloadUrl.isNullOrBlank() -> Triple(
                        "Download v${updateState.availableVersion}",
                        true,
                        onDownloadUpdate,
                    )

                    else -> Triple(
                        if (updateState.isChecking) "Checking…" else "Check for updates",
                        !updateState.isChecking,
                        onCheckForUpdates,
                    )
                }

                val hasActionableUpdate = updateState.readyApkPath != null ||
                    (updateState.availableVersion != null && !updateState.downloadUrl.isNullOrBlank())

                if (hasActionableUpdate) {
                    MinimalPrimaryButton(
                        label = actionLabel,
                        enabled = actionEnabled,
                        onClick = onPrimaryUpdateAction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    MinimalOutlineButton(
                        label = actionLabel,
                        enabled = actionEnabled,
                        onClick = onPrimaryUpdateAction,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 6. MODEL FRESHNESS & CACHE DIAGNOSTICS (expandable, zero background traffic)
            CacheDiagnosticsSection(
                diagnostics = state.cacheDiagnostics,
                expanded = showDiagnostics,
                onToggleExpanded = { showDiagnostics = !showDiagnostics },
                onRefresh = onRefreshDiagnostics,
                onClearTiles = onClearTileCache,
            )

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 7. ABOUT (Minimalist 3-line credit — zero dangling middots when wrapping at 2x)
            val licenseLines = remember(fontScale) {
                formatWrappedMetadataLines(listOf("Geist OFL", "LGPL-3.0"), fontScale)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SheetSectionLabel(text = "About")
                Text(
                    text = "Skysplit v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.ink,
                )
                Text(
                    text = "Open-Meteo, MET Norway, AEMET, RainViewer, and OpenStreetMap",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
                licenseLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.softInk,
                    )
                }
            }
    }
}

@Composable
private fun CacheDiagnosticsSection(
    diagnostics: CacheDiagnosticsSnapshot?,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onRefresh: () -> Unit,
    onClearTiles: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val summaryLines = remember(diagnostics, fontScale) {
        if (diagnostics == null) {
            listOf("Model freshness & local storage")
        } else {
            val totalModels = diagnostics.modelEntries.size
            val fresh = diagnostics.freshModelCount
            val sizeLabel = formatBytesCompact(diagnostics.totalCacheBytes)
            formatWrappedMetadataLines(
                parts = listOf(
                    "$fresh/$totalModels ${Formatters.pluralize(totalModels, "model", "models")} fresh",
                    "$sizeLabel cached",
                ),
                fontScale = fontScale,
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .sizeIn(minHeight = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onToggleExpanded)
                .semantics(mergeDescendants = true) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SheetSectionLabel(text = "Freshness & cache")
                summaryLines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ChevronDisclosureGlyph(
                expanded = expanded,
                color = colors.softInk,
                size = 14.dp,
            )
        }

        if (expanded && diagnostics != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (diagnostics.activeCityName.isNotBlank()) {
                    val activeCityLines = remember(diagnostics.activeCityName, fontScale) {
                        formatWrappedMetadataLines(listOf("Active city", diagnostics.activeCityName), fontScale)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        activeCityLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.softInk,
                            )
                        }
                    }
                }

                diagnostics.modelEntries.forEach { entry ->
                    key(entry.model) {
                        ModelFreshnessRow(
                            entry = entry,
                            nowMillis = diagnostics.capturedAtMillis,
                        )
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = colors.hairline)

                val aqStatus = when {
                    !diagnostics.airQualityEnabled -> "Off"
                    diagnostics.airQualityFetchedAtMillis != null ->
                        formatAgeCompact(diagnostics.capturedAtMillis - diagnostics.airQualityFetchedAtMillis)
                    else -> "Not cached"
                }
                val warnStatus = diagnostics.warningsFetchedAtMillis?.let {
                    formatAgeCompact(diagnostics.capturedAtMillis - it)
                } ?: "Not cached"

                DiagnosticStatRow(label = "Air quality cache", value = aqStatus)
                DiagnosticStatRow(label = "Warnings cache", value = warnStatus)

                HorizontalDivider(thickness = 1.dp, color = colors.hairline)

                DiagnosticStatRow(
                    label = "Forecast cache",
                    value = "${Formatters.formatCount(diagnostics.forecastCacheFiles, "city", "cities")} · ${formatBytesCompact(diagnostics.forecastCacheBytes)}",
                )
                DiagnosticStatRow(
                    label = "Radar tile cache",
                    value = "${Formatters.formatCount(diagnostics.radarTileCount, "tile", "tiles")} · ${formatBytesCompact(diagnostics.radarTileBytes)}",
                )
                DiagnosticStatRow(
                    label = "Accuracy history",
                    value = "${Formatters.formatCount(diagnostics.accuracyCacheFiles, "city", "cities")} · ${formatBytesCompact(diagnostics.accuracyCacheBytes)}",
                )

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MinimalOutlineButton(
                        label = "Clear tile cache",
                        enabled = diagnostics.radarTileCount > 0 || diagnostics.radarTileBytes > 0L,
                        onClick = onClearTiles,
                    )
                    MinimalOutlineButton(
                        label = "Refresh",
                        onClick = onRefresh,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelFreshnessRow(
    entry: ModelFreshnessEntry,
    nowMillis: Long,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val isLargeFont = shouldStackSheetAccessory(fontScale)
    val modelColor = colors.modelColor(entry.model)
    val statusColor = when (entry.status) {
        ModelFreshnessStatus.FRESH -> colors.positive
        ModelFreshnessStatus.STALE -> colors.caution
        ModelFreshnessStatus.FAILED -> colors.danger
        ModelFreshnessStatus.MISSING -> colors.softInk
    }
    val statusText = remember(entry, nowMillis) {
        val cleanReason = entry.error?.trim()?.takeIf { it.isNotEmpty() }
        when (entry.status) {
            ModelFreshnessStatus.FRESH -> {
                val age = entry.fetchedAtMillis?.let { formatAgeCompact(nowMillis - it) } ?: "Fresh"
                "$age · ${entry.pointCount}\u00A0h"
            }
            ModelFreshnessStatus.STALE -> {
                val age = entry.fetchedAtMillis?.let { formatAgeCompact(nowMillis - it) } ?: "Stale"
                if (cleanReason != null) "Cached ($age) · $cleanReason" else "Stale ($age) · ${entry.pointCount}\u00A0h"
            }
            ModelFreshnessStatus.FAILED -> if (cleanReason != null) "Failed · $cleanReason" else "Failed"
            ModelFreshnessStatus.MISSING -> "Not cached"
        }
    }
    val statusLines = remember(statusText, fontScale) {
        splitMiddotSeparatedLines(statusText, fontScale)
    }

    val spokenRow = remember(entry, statusText) {
        "${entry.model.displayName}: ${statusText.replace(" · ", ", ").replace("\u00A0h", " hours").replace(" h", " hours")}"
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = spokenRow },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.padding(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(modelColor),
            )
            Text(
                text = entry.model.shortName,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
            )
        }
        Column(
            horizontalAlignment = if (isLargeFont) Alignment.Start else Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            statusLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = statusColor,
                    maxLines = if (isLargeFont) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticStatRow(
    label: String,
    value: String,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val valueLines = remember(value, fontScale) {
        splitMiddotSeparatedLines(value, fontScale)
    }
    val spokenStat = remember(label, value) {
        "$label: ${value.replace(" · ", ", ")}"
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = spokenStat },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(
            horizontalAlignment = if (valueLines.size > 1) Alignment.Start else Alignment.End,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            valueLines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.ink,
                )
            }
        }
    }
}

private fun formatAgeCompact(ageMillis: Long): String {
    val minutes = (ageMillis.coerceAtLeast(0L) / 60_000L).toInt()
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "${minutes}m ago"
        else -> {
            val hours = minutes / 60
            val rem = minutes % 60
            if (rem == 0) "${hours}h ago" else "${hours}h ${rem}m ago"
        }
    }
}

private fun formatBytesCompact(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "${Formatters.formatNumber(safe.toDouble(), 0)} B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return "${Formatters.formatNumber(kb, 0)} KB"
    val mb = kb / 1024.0
    return "${Formatters.formatNumber(mb, 1)} MB"
}

@Composable
private fun HourStepperPill(
    label: String,
    hour: Int,
    use24Hour: Boolean,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSkysplitColors.current
    val useStacked = shouldStackSheetAccessory(LocalDensity.current.fontScale)
    val formattedHour = bindNonBreakingWeatherUnits(formatHourLabel(hour, use24Hour))
    val controls: @Composable (Boolean) -> Unit = { fillWidth ->
        Row(
            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (fillWidth) Arrangement.SpaceBetween else Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Decrease $label hour",
                    ) { onStep(-1) }
                    .semantics { contentDescription = "Decrease $label hour, currently $formattedHour" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "−",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.ink,
                )
            }
            Text(
                text = formattedHour,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Increase $label hour",
                    ) { onStep(1) }
                    .semantics { contentDescription = "Increase $label hour, currently $formattedHour" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.ink,
                )
            }
        }
    }

    // Borderless tonal stepper container (zero box-inside-box outer border clutter)
    if (useStacked) {
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(colors.wash)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
            )
            controls(true)
        }
    } else {
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(colors.wash)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.softInk,
                modifier = Modifier.padding(start = 6.dp, end = 2.dp),
            )
            controls(false)
        }
    }
}

private fun formatHourLabel(hour24: Int, use24Hour: Boolean): String {
    val h = ((hour24 % 24) + 24) % 24
    if (use24Hour) {
        return String.format(java.util.Locale.getDefault(), "%02d:00", h)
    }
    val amPm = if (h < 12) "AM" else "PM"
    val h12 = when {
        h == 0 -> 12
        h > 12 -> h - 12
        else -> h
    }
    return "${Formatters.formatNumber(h12.toDouble(), 0)} $amPm"
}

@Composable
private fun UnitRowLabel(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = colors.softInk,
        )
        content()
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalSkysplitColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 52.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.ink,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.softInk,
            )
        }
        MinimalSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
internal fun InlineActionTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = label,
    contentColor: Color = LocalSkysplitColors.current.ink,
    horizontalPadding: Dp = 8.dp,
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = if (horizontalPadding == 0.dp) Alignment.CenterStart else Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (horizontalPadding == 0.dp) TextAlign.Start else TextAlign.Center,
            // Instead of the label, which would be read out as well.
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncPeerRow(
    peer: SyncPeer,
    nowMillis: Long,
    useStackedActions: Boolean,
    onPing: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val status = remember(peer, nowMillis) { formatSyncPeerStatus(peer, nowMillis) }
    val statusColor = when (status.reachability) {
        PeerReachability.ONLINE -> colors.positive
        PeerReachability.OFFLINE -> colors.danger
        PeerReachability.UNKNOWN -> colors.softInk
    }
    val peerDisplayName = peer.deviceName.ifBlank { peer.host }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (useStackedActions) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = status.contentDescription
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Text(
                        text = peerDisplayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (peer.deviceName.isNotBlank()) {
                    Text(
                        text = peer.host,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.softInk,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription = status.contentDescription
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        Text(
                            text = peerDisplayName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = colors.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (peer.deviceName.isNotBlank()) {
                        Text(
                            text = peer.host,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.softInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    InlineActionTextButton(
                        label = "Ping",
                        onClick = onPing,
                        description = "Ping $peerDisplayName",
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onRemove)
                            .semantics { contentDescription = "Remove peer $peerDisplayName" },
                        contentAlignment = Alignment.Center,
                    ) {
                        CloseGlyph(
                            color = colors.softInk,
                            size = 16.dp,
                        )
                    }
                }
            }
        }

        if (useStackedActions) {
            val badgeLines = remember(status.statusBadge) {
                splitMiddotSeparatedLines(status.statusBadge, fontScale = 2.0f)
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                badgeLines.forEachIndexed { idx, line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (idx == 0) FontWeight.Medium else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (idx == 0) statusColor else colors.softInk,
                    )
                }
                if (status.lastSyncedLabel != null) {
                    Text(
                        text = bindNonBreakingWeatherUnits(status.lastSyncedLabel),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                    )
                }
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = bindNonBreakingWeatherUnits(status.statusBadge),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = statusColor,
                )
                if (status.lastSyncedLabel != null) {
                    Text(
                        text = bindNonBreakingWeatherUnits(status.lastSyncedLabel),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.softInk,
                    )
                }
            }
        }

        if (status.errorDetail != null) {
            Text(
                text = status.errorDetail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.danger,
            )
        }

        if (useStackedActions) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                InlineActionTextButton(
                    label = "Ping",
                    onClick = onPing,
                    horizontalPadding = 0.dp,
                    description = "Ping $peerDisplayName",
                )
                InlineActionTextButton(
                    label = "Remove",
                    onClick = onRemove,
                    contentColor = colors.softInk,
                    horizontalPadding = 0.dp,
                    description = "Remove peer $peerDisplayName",
                )
            }
        }
    }
}

/** What was typed but not saved yet, or null. */
internal fun passphraseToKeep(draft: String, saved: String): String? = draft.trim().takeIf { it != saved }

/** Builds clipboard entries flagged with `EXTRA_IS_SENSITIVE` so secrets never leak in Android 13+ clipboard previews or keyboard history. */
internal object SyncClipboardHelper {
    const val EXTRA_IS_SENSITIVE_KEY: String = "android.content.extra.IS_SENSITIVE"

    fun createSensitiveClip(label: String, secret: String): ClipData =
        ClipData.newPlainText(label, secret).apply {
            description.extras = PersistableBundle().apply {
                val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ClipDescription.EXTRA_IS_SENSITIVE
                } else {
                    EXTRA_IS_SENSITIVE_KEY
                }
                putBoolean(key, true)
            }
        }
}
