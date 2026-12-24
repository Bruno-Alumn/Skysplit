package io.github.brunoalumn.skysplit.ui.sheets

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.brunoalumn.skysplit.BuildConfig
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.ClockFormat
import io.github.brunoalumn.skysplit.core.model.PrecipUnit
import io.github.brunoalumn.skysplit.core.model.SyncPeer
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.ThemeMode
import io.github.brunoalumn.skysplit.core.model.WindUnit
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val context = LocalContext.current
    val settings = state.settings
    val syncState = state.syncState
    val updateState = state.updateState

    var notificationPermissionDenied by remember { mutableStateOf(false) }
    var showPassphrase by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }
    var peerHostDraft by remember { mutableStateOf("") }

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

    fun handleDivergenceToggle(enable: Boolean) {
        if (!enable) {
            notificationPermissionDenied = false
            actions.setDivergenceAlerts(false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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

    fun submitPeerHost() {
        val trimmed = peerHostDraft.trim()
        if (trimmed.isNotEmpty()) {
            actions.addSyncPeer(trimmed)
            peerHostDraft = ""
        }
    }

    SkysplitBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SheetHeader(
                title = "Settings",
                onDismiss = onDismiss,
            )

            // 1. APPEARANCE
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "Appearance")
                MinimalSegmentedStrip(
                    options = listOf(
                        ThemeMode.SYSTEM to "System",
                        ThemeMode.LIGHT to "Light",
                        ThemeMode.DARK to "True Black",
                    ),
                    selected = settings.themeMode,
                    onSelect = actions::setThemeMode,
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 2. UNITS
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetSectionLabel(text = "Units")

                UnitRowLabel(title = "Temperature") {
                    MinimalSegmentedStrip(
                        options = listOf(
                            TempUnit.CELSIUS to "°C",
                            TempUnit.FAHRENHEIT to "°F",
                        ),
                        selected = settings.tempUnit,
                        onSelect = actions::setTempUnit,
                    )
                }

                UnitRowLabel(title = "Wind") {
                    MinimalSegmentedStrip(
                        options = listOf(
                            WindUnit.KMH to "km/h",
                            WindUnit.MPH to "mph",
                            WindUnit.KNOTS to "kt",
                            WindUnit.MS to "m/s",
                        ),
                        selected = settings.windUnit,
                        onSelect = actions::setWindUnit,
                    )
                }

                UnitRowLabel(title = "Precipitation") {
                    MinimalSegmentedStrip(
                        options = listOf(
                            PrecipUnit.MM to "mm",
                            PrecipUnit.INCHES to "in",
                        ),
                        selected = settings.precipUnit,
                        onSelect = actions::setPrecipUnit,
                    )
                }

                UnitRowLabel(title = "Clock") {
                    MinimalSegmentedStrip(
                        options = listOf(
                            ClockFormat.SYSTEM to "System",
                            ClockFormat.H12 to "12 h",
                            ClockFormat.H24 to "24 h",
                        ),
                        selected = settings.clockFormat,
                        onSelect = actions::setClockFormat,
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 3. DIVERGENCE ALERTS
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SheetSectionLabel(text = "Divergence alerts")

                SettingsToggleRow(
                    title = "Alert when models disagree",
                    subtitle = "Notifies when forecast spread exceeds threshold",
                    checked = settings.divergenceAlertsEnabled,
                    onCheckedChange = ::handleDivergenceToggle,
                )

                if (notificationPermissionDenied) {
                    Text(
                        text = "Notification permission is required to enable divergence alerts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.caution,
                    )
                }

                UnitRowLabel(title = "Sensitivity") {
                    MinimalSegmentedStrip(
                        options = listOf(
                            false to "Normal",
                            true to "Strict",
                        ),
                        selected = settings.divergenceStrictMode,
                        onSelect = actions::setDivergenceStrict,
                        enabled = settings.divergenceAlertsEnabled,
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 4. TAILSCALE SYNC
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetSectionLabel(text = "Tailscale sync")

                SettingsToggleRow(
                    title = "Peer-to-peer sync",
                    subtitle = "Sync cities, models, units, and preferences over your tailnet",
                    checked = syncState.isEnabled,
                    onCheckedChange = actions::setSyncEnabled,
                )

                if (syncState.isEnabled) {
                    // Local Tailscale IP & listening status
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.wash)
                            .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                text = "This device",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.softInk,
                            )
                            Text(
                                text = syncState.localAddress ?: "No Tailscale address detected",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (syncState.isListening) colors.positive else colors.softInk),
                            )
                            Text(
                                text = if (syncState.isListening) "Listening" else "Idle",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.ink,
                            )
                        }
                    }

                    // Optional shared passphrase
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Shared passphrase (optional)",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.softInk,
                        )
                        MinimalTextField(
                            value = syncState.passphrase,
                            onValueChange = {
                                copiedNotice = false
                                actions.setSyncPassphrase(it)
                            },
                            placeholder = "Optional sync secret",
                            isSecret = true,
                            revealSecret = showPassphrase,
                            trailing = {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { showPassphrase = !showPassphrase },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (showPassphrase) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase",
                                        tint = colors.softInk,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MinimalOutlineButton(
                                label = "Generate",
                                onClick = {
                                    copiedNotice = false
                                    actions.generateSyncPassphrase()
                                },
                            )
                            MinimalOutlineButton(
                                label = if (copiedNotice) "Copied" else "Copy",
                                enabled = syncState.passphrase.isNotEmpty(),
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    if (clipboard != null) {
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText("Skysplit Sync Passphrase", syncState.passphrase),
                                        )
                                        copiedNotice = true
                                    }
                                },
                            )
                        }
                    }

                    // Discovered nearby peers not yet saved
                    val configuredHosts = remember(syncState.peers) {
                        syncState.peers.map { it.host.lowercase() }.toSet()
                    }
                    val unaddedNearby = remember(syncState.nearbyPeers, configuredHosts) {
                        syncState.nearbyPeers.filter { it.host.lowercase() !in configuredHosts }
                    }

                    if (unaddedNearby.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Discovered on tailnet",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                            unaddedNearby.forEach { peer ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colors.wash)
                                        .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
                                        .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = peer.deviceName.ifBlank { peer.host },
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = colors.ink,
                                            maxLines = 1,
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
                                    MinimalOutlineButton(
                                        label = "Add",
                                        onClick = { actions.addSyncPeer(peer.host) },
                                    )
                                }
                            }
                        }
                    }

                    // Configured peers list
                    if (syncState.peers.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Peers",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                            syncState.peers.forEach { peer ->
                                SyncPeerRow(
                                    peer = peer,
                                    onPing = { actions.pingSyncPeer(peer.host) },
                                    onRemove = { actions.removeSyncPeer(peer.host) },
                                )
                            }
                        }
                    }

                    // Add peer manually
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

                    // Sync now + status summary
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MinimalPrimaryButton(
                            label = if (syncState.isSyncing) "Syncing…" else "Sync now",
                            enabled = !syncState.isSyncing && syncState.peers.isNotEmpty(),
                            onClick = actions::syncNow,
                        )
                        val statusText = syncState.lastError ?: syncState.lastSummary
                        if (!statusText.isNullOrBlank()) {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (syncState.lastError != null) colors.danger else colors.softInk,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp),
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
                    onCheckedChange = actions::setAutoCheckUpdates,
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

                Text(
                    text = updateStatusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateState.errorMessage != null) colors.danger else colors.softInk,
                )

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
                        actions::installReadyUpdate,
                    )

                    updateState.isDownloading -> Triple(
                        "Downloading…",
                        false,
                        {},
                    )

                    updateState.availableVersion != null && !updateState.downloadUrl.isNullOrBlank() -> Triple(
                        "Download v${updateState.availableVersion}",
                        true,
                        actions::downloadUpdate,
                    )

                    else -> Triple(
                        if (updateState.isChecking) "Checking…" else "Check for updates",
                        !updateState.isChecking,
                        actions::checkForUpdates,
                    )
                }

                MinimalPrimaryButton(
                    label = actionLabel,
                    enabled = actionEnabled,
                    onClick = onPrimaryUpdateAction,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            // 6. ABOUT (Minimalist 3-line credit)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SheetSectionLabel(text = "About")
                Text(
                    text = "Skysplit v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                )
                Text(
                    text = "Open-Meteo · MET Norway · RainViewer · OpenStreetMap",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
                Text(
                    text = "Geist OFL · LGPL-3.0",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
            }
        }
    }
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
            .clickable(role = Role.Switch) { onCheckedChange(!checked) },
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
            onCheckedChange = onCheckedChange,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncPeerRow(
    peer: SyncPeer,
    onPing: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val statusText = when {
        !peer.lastError.isNullOrBlank() -> peer.lastError
        peer.latencyMillis != null -> "${peer.latencyMillis} ms"
        peer.lastSyncMillis != null -> "Synced"
        else -> "Not checked"
    }
    val statusColor = when {
        !peer.lastError.isNullOrBlank() -> colors.danger
        peer.latencyMillis != null || peer.lastSyncMillis != null -> colors.positive
        else -> colors.softInk
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.wash)
            .border(1.dp, colors.hairline, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = peer.deviceName.ifBlank { peer.host },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.ink,
                    maxLines = 1,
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

            Row(verticalAlignment = Alignment.CenterVertically) {
                MinimalOutlineButton(
                    label = "Ping",
                    onClick = onPing,
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onRemove),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Remove peer ${peer.host}",
                        tint = colors.softInk,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .border(1.dp, statusColor.copy(alpha = 0.4f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )
            }
        }
    }
}
