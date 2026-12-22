/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.ui.settings.compose

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import org.breezyweather.R
import org.breezyweather.background.sync.TailscaleSyncManager
import org.breezyweather.background.sync.TailscaleSyncNearbyDevice
import org.breezyweather.background.sync.TailscaleSyncPing
import org.breezyweather.background.sync.TailscaleSyncReport
import org.breezyweather.background.sync.TailscaleSyncState
import org.breezyweather.common.extensions.plus
import org.breezyweather.common.utils.helpers.SnackbarHelper
import org.breezyweather.domain.sync.SyncChanges
import org.breezyweather.sources.sync.SyncBundleMapper
import org.breezyweather.sources.sync.SyncPeer
import org.breezyweather.sources.sync.SyncPeerError
import org.breezyweather.ui.common.widgets.Material3ExpressiveCardListItem
import org.breezyweather.ui.common.widgets.Material3Scaffold
import org.breezyweather.ui.common.widgets.generateCollapsedScrollBehavior
import org.breezyweather.ui.common.widgets.insets.FitStatusBarTopAppBar
import org.breezyweather.ui.settings.preference.SmallSeparatorItem
import org.breezyweather.ui.settings.preference.bottomInsetItem
import org.breezyweather.ui.settings.preference.clickablePreferenceItem
import org.breezyweather.ui.settings.preference.composables.PreferenceScreen
import org.breezyweather.ui.settings.preference.composables.PreferenceViewWithCard
import org.breezyweather.ui.settings.preference.composables.SwitchPreferenceView
import org.breezyweather.ui.settings.preference.largeSeparatorItem
import org.breezyweather.ui.settings.preference.sectionFooterItem
import org.breezyweather.ui.settings.preference.sectionHeaderItem
import org.breezyweather.ui.settings.preference.smallSeparatorItem
import org.breezyweather.ui.settings.preference.switchPreferenceItem
import org.breezyweather.ui.theme.compose.themeRipple

/**
 * Number of characters of a passphrase that are shown while it is hidden, however long it is
 */
private const val MASK_LENGTH = 12

@Composable
fun TailscaleSyncSettingsScreen(
    syncManager: TailscaleSyncManager,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = generateCollapsedScrollBehavior()
    val state by syncManager.state.collectAsState()

    var isPassphraseDialogOpen by rememberSaveable { mutableStateOf(false) }
    var isGenerateDialogOpen by rememberSaveable { mutableStateOf(false) }
    var isPeerDialogOpen by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(syncManager) {
        syncManager.refreshLocalAddress()
        syncManager.refreshLocalNetworkAccess()
        onPauseOrDispose {}
    }
    DisposableEffect(syncManager, state.canUseLocalNetwork) {
        syncManager.startDiscovery()
        onDispose { syncManager.stopDiscovery() }
    }

    val activity = LocalActivity.current
    // Whether the user tapped on what needs it, rather than turned on sync
    var isLocalNetworkRequired by rememberSaveable { mutableStateOf(false) }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        syncManager.refreshLocalNetworkAccess()
        // The system no longer asks once the user refused twice
        if (!it &&
            isLocalNetworkRequired &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK) == false
        ) {
            openAppSettings(context)
        }
    }
    fun requestLocalNetwork(isRequired: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN || state.canUseLocalNetwork) return
        isLocalNetworkRequired = isRequired
        localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    Material3Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            FitStatusBarTopAppBar(
                title = stringResource(R.string.settings_tailscale_sync),
                onBackPressed = onNavigateBack,
                actions = { AboutActivityIconButton(context) },
                scrollBehavior = scrollBehavior
            )
        }
    ) { paddings ->
        PreferenceScreen(
            paddingValues = paddings.plus(PaddingValues(horizontal = dimensionResource(R.dimen.normal_margin)))
        ) {
            switchPreferenceItem(R.string.tailscale_sync_enable) { id ->
                SwitchPreferenceView(
                    title = stringResource(id),
                    summary = { _, _ ->
                        state.localAddress
                            ?.let { context.getString(R.string.tailscale_sync_this_device, it) }
                            ?: context.getString(R.string.tailscale_sync_not_connected)
                    },
                    checked = state.isEnabled,
                    withState = false,
                    isFirst = true,
                    onValueChanged = {
                        syncManager.setEnabled(it)
                        if (it) requestLocalNetwork(isRequired = false)
                    }
                )
            }
            smallSeparatorItem()
            item(key = "tailscale_sync_passphrase") {
                PassphraseCard(
                    passphrase = state.passphrase,
                    onEdit = { isPassphraseDialogOpen = true },
                    onGenerate = {
                        // Other devices would no longer understand this one
                        if (state.passphrase.isEmpty() && state.peers.isEmpty()) {
                            syncManager.generatePassphrase()
                        } else {
                            isGenerateDialogOpen = true
                        }
                    },
                    onCopy = { copyPassphrase(context, state.passphrase) }
                )
            }
            smallSeparatorItem()
            switchPreferenceItem(R.string.tailscale_sync_api_keys) { id ->
                SwitchPreferenceView(
                    titleId = id,
                    summaryOnId = R.string.tailscale_sync_api_keys_note,
                    summaryOffId = R.string.tailscale_sync_api_keys_note,
                    checked = state.includeApiKeys,
                    withState = false,
                    isLast = true,
                    onValueChanged = { syncManager.setIncludeApiKeys(it) }
                )
            }

            largeSeparatorItem()

            sectionHeaderItem(R.string.tailscale_sync_peers)
            val nearbyDevices = state.nearbyDevices.filter { device ->
                state.peers.none { it.isSameDevice(device) }
            }
            state.peers.forEachIndexed { index, peer ->
                item(key = "tailscale_sync_peer_" + peer.host) {
                    PeerCard(
                        peer = peer,
                        ping = state.pings[peer.host],
                        isFirst = index == 0,
                        canTest = state.isEnabled,
                        onTest = { scope.launch { syncManager.pingPeer(peer.host) } },
                        onRemove = { syncManager.removePeer(peer.host) }
                    )
                    SmallSeparatorItem()
                }
            }
            nearbyDevices.forEachIndexed { index, device ->
                item(key = "tailscale_sync_nearby_" + device.name) {
                    NearbyDeviceCard(
                        device = device,
                        isFirst = index == 0 && state.peers.isEmpty(),
                        onAdd = { syncManager.addPeer(device.host) }
                    )
                    SmallSeparatorItem()
                }
            }
            val needsLocalNetwork = state.isEnabled && !state.canUseLocalNetwork
            if (needsLocalNetwork) {
                clickablePreferenceItem(R.string.tailscale_sync_nearby_allow) { id ->
                    PreferenceViewWithCard(
                        titleId = id,
                        summaryId = R.string.tailscale_sync_nearby_allow_summary,
                        isFirst = state.peers.isEmpty()
                    ) {
                        requestLocalNetwork(isRequired = true)
                    }
                }
                smallSeparatorItem()
            }
            clickablePreferenceItem(R.string.tailscale_sync_peer_add) { id ->
                PreferenceViewWithCard(
                    titleId = id,
                    summaryId = R.string.tailscale_sync_peer_add_summary,
                    isFirst = state.peers.isEmpty() && nearbyDevices.isEmpty() && !needsLocalNetwork,
                    isLast = true
                ) {
                    isPeerDialogOpen = true
                }
            }
            sectionFooterItem(R.string.tailscale_sync_peers)

            largeSeparatorItem()

            item(key = "tailscale_sync_now") {
                SyncNowSection(
                    state = state,
                    onSync = { scope.launch { syncManager.syncAll() } }
                )
            }

            bottomInsetItem()
        }
    }

    if (isPassphraseDialogOpen) {
        TextInputDialog(
            title = stringResource(R.string.tailscale_sync_passphrase),
            // Not what it is now, which would show it without being asked to
            initialValue = "",
            placeholder = null,
            isValid = { true },
            hint = if (state.passphrase.isNotEmpty()) {
                stringResource(R.string.tailscale_sync_passphrase_blank)
            } else {
                null
            },
            keyboardType = KeyboardType.Password,
            onDismiss = { isPassphraseDialogOpen = false },
            onConfirm = {
                syncManager.setPassphrase(it)
                isPassphraseDialogOpen = false
            }
        )
    }
    if (isGenerateDialogOpen) {
        AlertDialog(
            onDismissRequest = { isGenerateDialogOpen = false },
            title = { Text(stringResource(R.string.tailscale_sync_passphrase_replace_title)) },
            text = { Text(stringResource(R.string.tailscale_sync_passphrase_replace_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        syncManager.generatePassphrase()
                        isGenerateDialogOpen = false
                    }
                ) {
                    Text(stringResource(R.string.tailscale_sync_passphrase_generate))
                }
            },
            dismissButton = {
                TextButton(onClick = { isGenerateDialogOpen = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
    if (isPeerDialogOpen) {
        TextInputDialog(
            title = stringResource(R.string.tailscale_sync_peer_add),
            initialValue = "",
            placeholder = stringResource(R.string.tailscale_sync_peer_add_hint),
            isValid = { host -> host.isNotBlank() && host.trim().none { it.isWhitespace() } },
            hint = null,
            keyboardType = KeyboardType.Uri,
            onDismiss = { isPeerDialogOpen = false },
            onConfirm = {
                if (!syncManager.addPeer(it)) {
                    SnackbarHelper.showSnackbar(context.getString(R.string.tailscale_sync_peer_exists))
                }
                isPeerDialogOpen = false
            }
        )
    }
}

@Composable
private fun PassphraseCard(
    passphrase: String,
    onEdit: () -> Unit,
    onGenerate: () -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isVisible by remember { mutableStateOf(false) }

    Material3ExpressiveCardListItem(
        modifier = modifier,
        isFirst = false,
        isLast = false
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = themeRipple(),
                    onClick = onEdit
                )
                .padding(
                    start = dimensionResource(R.dimen.normal_margin),
                    top = dimensionResource(R.dimen.normal_margin),
                    end = dimensionResource(R.dimen.small_margin)
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.tailscale_sync_passphrase),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(dimensionResource(R.dimen.small_margin)))
                if (passphrase.isEmpty()) {
                    Text(
                        text = stringResource(R.string.tailscale_sync_passphrase_not_set),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    Text(
                        text = if (isVisible) passphrase else "•".repeat(MASK_LENGTH),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(dimensionResource(R.dimen.small_margin)))
                    Text(
                        text = stringResource(R.string.tailscale_sync_passphrase_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            if (passphrase.isNotEmpty()) {
                IconButton(onClick = { isVisible = !isVisible }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_eye),
                        contentDescription = stringResource(
                            if (isVisible) {
                                R.string.tailscale_sync_passphrase_hide
                            } else {
                                R.string.tailscale_sync_passphrase_show
                            }
                        ),
                        tint = if (isVisible) MaterialTheme.colorScheme.primary else LocalContentColor.current
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = dimensionResource(R.dimen.normal_margin),
                    vertical = dimensionResource(R.dimen.small_margin)
                ),
            horizontalArrangement = Arrangement.spacedBy(dimensionResource(R.dimen.small_margin))
        ) {
            OutlinedButton(onClick = onGenerate) {
                Text(stringResource(R.string.tailscale_sync_passphrase_generate))
            }
            if (passphrase.isNotEmpty()) {
                OutlinedButton(onClick = onCopy) {
                    Text(stringResource(R.string.tailscale_sync_passphrase_copy))
                }
            }
        }
    }
}

@Composable
private fun PeerCard(
    peer: SyncPeer,
    ping: TailscaleSyncPing?,
    isFirst: Boolean,
    canTest: Boolean,
    onTest: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Material3ExpressiveCardListItem(
        modifier = modifier,
        isFirst = isFirst,
        isLast = false
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = dimensionResource(R.dimen.normal_margin),
                    top = dimensionResource(R.dimen.small_margin),
                    bottom = dimensionResource(R.dimen.small_margin)
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.host,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = getPeerStatus(peer),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
                // What the user just asked for is more recent than the last sync
                val error = ping?.error ?: peer.error.takeIf { ping == null }
                when {
                    ping?.isRunning == true -> Text(
                        text = stringResource(R.string.tailscale_sync_peer_testing),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    error != null -> Text(
                        text = stringResource(getErrorMessage(error)),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    ping?.latencyMillis != null -> Text(
                        text = stringResource(R.string.tailscale_sync_peer_latency, ping.latencyMillis),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            TextButton(
                onClick = onTest,
                enabled = canTest && ping?.isRunning != true
            ) {
                Text(stringResource(R.string.tailscale_sync_peer_test))
            }
            IconButton(onClick = onRemove) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.tailscale_sync_peer_remove, peer.host)
                )
            }
        }
    }
}

/**
 * A device that was found on the local network, which only has to be added
 */
@Composable
private fun NearbyDeviceCard(
    device: TailscaleSyncNearbyDevice,
    isFirst: Boolean,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Material3ExpressiveCardListItem(
        modifier = modifier,
        isFirst = isFirst,
        isLast = false
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = dimensionResource(R.dimen.normal_margin),
                    vertical = dimensionResource(R.dimen.small_margin)
                ),
            horizontalArrangement = Arrangement.spacedBy(dimensionResource(R.dimen.small_margin)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = stringResource(
                        R.string.tailscale_sync_report_separator,
                        stringResource(R.string.tailscale_sync_nearby),
                        device.host
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            val description = stringResource(R.string.tailscale_sync_nearby_add_description, device.name)
            AssistChip(
                onClick = onAdd,
                label = { Text(stringResource(R.string.tailscale_sync_nearby_add)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier.semantics { contentDescription = description }
            )
        }
    }
}

/**
 * A device that was added with its name on the tailnet is also found on the local network, with another address
 */
private fun SyncPeer.isSameDevice(device: TailscaleSyncNearbyDevice): Boolean {
    return host.equals(device.host, ignoreCase = true) || deviceName.equals(device.name, ignoreCase = true)
}

/**
 * Such as “MacBook Pro · Synced 5 minutes ago”
 */
@Composable
private fun getPeerStatus(peer: SyncPeer): String {
    val synced = peer.lastSyncAt
        ?.let {
            // The system would say “0 minutes ago”
            if (System.currentTimeMillis() - it < DateUtils.MINUTE_IN_MILLIS) {
                return@let stringResource(R.string.tailscale_sync_peer_synced_now)
            }
            stringResource(
                R.string.tailscale_sync_peer_synced,
                DateUtils.getRelativeTimeSpanString(
                    it,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                ).toString().replaceFirstChar { char -> char.lowercase() }
            )
        }
        ?: stringResource(R.string.tailscale_sync_peer_never_synced)
    return peer.deviceName
        ?.takeIf { it.isNotBlank() && !it.equals(peer.host, ignoreCase = true) }
        ?.let { stringResource(R.string.tailscale_sync_report_separator, it, synced) }
        ?: synced
}

private fun getErrorMessage(error: SyncPeerError): Int = when (error) {
    SyncPeerError.UNKNOWN_HOST -> R.string.tailscale_sync_error_unknown_host
    SyncPeerError.UNREACHABLE -> R.string.tailscale_sync_error_unreachable
    SyncPeerError.TIMEOUT -> R.string.tailscale_sync_error_timeout
    SyncPeerError.REJECTED -> R.string.tailscale_sync_error_rejected
    SyncPeerError.CLOCK -> R.string.tailscale_sync_error_clock
    SyncPeerError.BAD_ANSWER -> R.string.tailscale_sync_error_bad_answer
}

@Composable
private fun SyncNowSection(
    state: TailscaleSyncState,
    onSync: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hint = when {
        !state.isEnabled -> null
        state.peers.isEmpty() -> stringResource(R.string.tailscale_sync_needs_peer)
        else -> null
    }
    val canSync = state.isEnabled && state.peers.isNotEmpty()

    Column(modifier = modifier.fillMaxWidth()) {
        Button(
            onClick = onSync,
            enabled = canSync && !state.isSyncing,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.isSyncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = LocalContentColor.current,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(dimensionResource(R.dimen.small_margin)))
                Text(stringResource(R.string.tailscale_sync_in_progress))
            } else {
                Text(stringResource(R.string.tailscale_sync_now))
            }
        }
        val report = state.report
        val message = hint ?: report?.let { formatSyncReport(context, it) }
        if (message != null) {
            Text(
                text = message,
                color = if (hint == null && report?.peers != 0 && report?.synced == 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(
                    horizontal = dimensionResource(R.dimen.normal_margin),
                    vertical = dimensionResource(R.dimen.small_margin)
                )
            )
        }
        Text(
            text = stringResource(R.string.tailscale_sync_explanation),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .padding(horizontal = dimensionResource(R.dimen.normal_margin))
                .alpha(0.9f)
        )
    }
}

/**
 * Such as “Synced 2 peers · updated AEMET key & 3 cities”
 */
internal fun formatSyncReport(context: Context, report: TailscaleSyncReport): String {
    val resources = context.resources
    val subject = when {
        report.from != null -> context.getString(R.string.tailscale_sync_report_incoming, report.from)
        report.synced == 0 -> {
            // Nothing else to say: why it failed is more useful than what didn’t change
            return report.error
                ?.let { context.getString(getErrorMessage(it)) }
                ?: context.getString(R.string.tailscale_sync_report_no_peer)
        }
        report.synced < report.peers -> context.getString(
            R.string.tailscale_sync_report_some_peers,
            report.synced,
            report.peers
        )
        else -> resources.getQuantityString(R.plurals.tailscale_sync_report_peers, report.synced, report.synced)
    }
    val changes = formatSyncChanges(context, report.changes)
        ?.let { context.getString(R.string.tailscale_sync_report_updated, it) }
        ?: context.getString(R.string.tailscale_sync_report_up_to_date)
    return context.getString(R.string.tailscale_sync_report_separator, subject, changes)
}

/**
 * @return such as “AEMET key, units & 3 cities”, or null if nothing changed
 */
private fun formatSyncChanges(context: Context, changes: SyncChanges): String? {
    val items = buildList {
        changes.apiKeys.forEach { sourceId ->
            add(context.getString(R.string.tailscale_sync_item_api_key, getSourceName(sourceId)))
        }
        changes.cities?.let {
            add(context.resources.getQuantityString(R.plurals.tailscale_sync_item_cities, it, it))
        }
        if (changes.compareModels) add(context.getString(R.string.tailscale_sync_item_models))
        if (changes.units) add(context.getString(R.string.tailscale_sync_item_units))
        if (changes.preferences) add(context.getString(R.string.tailscale_sync_item_preferences))
    }
    return when (items.size) {
        0 -> null
        1 -> items[0]
        else -> context.getString(
            R.string.tailscale_sync_list_end,
            items.dropLast(1).joinToString(", "),
            items.last()
        )
    }
}

/**
 * Sources are named after organizations, which are known by their initials most of the time
 */
private fun getSourceName(sourceId: String): String {
    return if (sourceId == SyncBundleMapper.AEMET_ID || sourceId.length <= 5) {
        sourceId.uppercase()
    } else {
        sourceId.replaceFirstChar { it.uppercase() }
    }
}

private fun openAppSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        )
    } catch (_: ActivityNotFoundException) {
        // Devices can still be added by name
    }
}

/**
 * Not shown by keyboards and other apps that keep what was copied, as far as the system allows
 */
private fun copyPassphrase(context: Context, passphrase: String) {
    if (passphrase.isEmpty()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(context.getString(R.string.tailscale_sync_passphrase), passphrase)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    try {
        clipboard.setPrimaryClip(clip)
    } catch (_: RuntimeException) {
        return
    }
    // The system tells it itself from Android 13
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        SnackbarHelper.showSnackbar(context.getString(R.string.tailscale_sync_passphrase_copied))
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    initialValue: String,
    placeholder: String?,
    isValid: (String) -> Boolean,
    hint: String?,
    keyboardType: KeyboardType,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = keyboardType
                ),
                placeholder = placeholder?.let { { Text(it) } },
                supportingText = hint?.let { { Text(it) } }
            )
        },
        confirmButton = {
            TextButton(
                enabled = isValid(value),
                onClick = { onConfirm(value) }
            ) {
                Text(stringResource(R.string.action_done))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
