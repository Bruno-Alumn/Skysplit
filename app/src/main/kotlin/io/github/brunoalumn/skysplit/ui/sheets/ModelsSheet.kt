package io.github.brunoalumn.skysplit.ui.sheets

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.models.KeyGlyph
import io.github.brunoalumn.skysplit.ui.models.bindNonBreakingWeatherUnits
import io.github.brunoalumn.skysplit.ui.models.splitMiddotSeparatedLines
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

/**
 * Formats model provider and resolution caption cleanly across font scales.
 * Preserves the single-line `Provider · Resolution` rhythm at < 1.5x and splits into two clean
 * lines at >= 1.5x so a middot never dangles at the end of a wrapped provider line.
 */
internal fun formatModelMetadataLines(
    provider: String,
    resolutionLabel: String,
    fontScale: Float,
): List<String> {
    val cleanProvider = provider.trim()
    val cleanRes = resolutionLabel.trim()
    if (cleanProvider.isEmpty()) return listOfNotNull(cleanRes.takeIf { it.isNotEmpty() })
    if (cleanRes.isEmpty()) return listOf(cleanProvider)
    return if (fontScale >= 1.5f) {
        listOf(cleanProvider, cleanRes)
    } else {
        listOf("$cleanProvider · $cleanRes")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsSheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val fontScale = LocalDensity.current.fontScale
    val isLargeFont = shouldStackSheetAccessory(fontScale)
    val enabledModels = state.settings.enabledModels
    var showMinimumNotice by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(enabledModels.size) {
        if (enabledModels.size > 1) {
            showMinimumNotice = false
        }
    }

    SkysplitScrollableSheet(
        title = "Weather models",
        subtitle = "${enabledModels.size} of ${WeatherModel.entries.size} enabled",
        onDismiss = onDismiss,
        bodySpacing = 12.dp,
        bottomPadding = 24.dp,
    ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                WeatherModel.entries.forEachIndexed { index, model ->
                    key(model) {
                        if (index > 0) {
                            HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                        }
                        val isEnabled = model in enabledModels
                        val isLastEnabled = isEnabled && enabledModels.size <= 1
                        val aemetStatus = if (model == WeatherModel.AEMET) {
                            remember(
                                state.activeCity,
                                isEnabled,
                                state.syncState.hasAemetKey,
                                state.syncState.aemetKeySyncedFromPeer,
                                state.syncState.isEnabled,
                            ) {
                                resolveAemetModelStatus(
                                    activeCity = state.activeCity,
                                    isModelEnabled = isEnabled,
                                    hasAemetKey = state.syncState.hasAemetKey,
                                    aemetKeySyncedFromPeer = state.syncState.aemetKeySyncedFromPeer,
                                    isSyncEnabled = state.syncState.isEnabled,
                                )
                            }
                        } else {
                            null
                        }

                        fun handleToggle() {
                            if (isLastEnabled) {
                                showMinimumNotice = true
                            } else {
                                showMinimumNotice = false
                                actions.toggleModel(model)
                            }
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .sizeIn(minHeight = 60.dp)
                                    .toggleable(
                                        value = isEnabled,
                                        role = Role.Switch,
                                        onValueChange = { handleToggle() },
                                    )
                                    .semantics {
                                        if (isLastEnabled) {
                                            stateDescription = "On, required"
                                        }
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(colors.modelColor(model)),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = model.displayName,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                            color = colors.ink,
                                        )
                                        if (model == WeatherModel.AEMET) {
                                            Text(
                                                text = "Spain",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Medium,
                                                ),
                                                color = colors.softInk,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    val metadataLines = remember(model.provider, model.resolutionLabel, fontScale) {
                                        formatModelMetadataLines(
                                            provider = model.provider,
                                            resolutionLabel = model.resolutionLabel,
                                            fontScale = fontScale,
                                        ).map(::bindNonBreakingWeatherUnits)
                                    }
                                    metadataLines.forEachIndexed { lineIdx, line ->
                                        Text(
                                            text = line,
                                            style = if (isLargeFont && lineIdx > 0) {
                                                MaterialTheme.typography.labelSmall
                                            } else {
                                                MaterialTheme.typography.bodySmall
                                            },
                                            color = colors.softInk,
                                        )
                                    }
                                    if (aemetStatus != null) {
                                        val statusColor = when (aemetStatus.tone) {
                                            AemetRowTone.ACTIVE -> colors.positive
                                            AemetRowTone.ATTENTION -> colors.caution
                                            AemetRowTone.NEUTRAL -> colors.softInk
                                        }
                                        val aemetLines = remember(aemetStatus.summary, fontScale) {
                                            splitMiddotSeparatedLines(aemetStatus.summary, fontScale)
                                        }
                                        aemetLines.forEach { line ->
                                            Text(
                                                text = line,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = if (aemetStatus.tone != AemetRowTone.NEUTRAL) {
                                                        FontWeight.Medium
                                                    } else {
                                                        FontWeight.Normal
                                                    },
                                                ),
                                                color = statusColor,
                                            )
                                        }
                                    }
                                }
                                MinimalSwitch(
                                    checked = isEnabled,
                                    onCheckedChange = null,
                                    enabled = !isLastEnabled,
                                )
                            }

                            if (aemetStatus != null && aemetStatus.showConfigureKeyAction) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 22.dp, top = 2.dp, bottom = 6.dp)
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            actions.openAemetSettings()
                                        }
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = "Set AEMET API key in Settings"
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (isLargeFont) 8.dp else 6.dp),
                                ) {
                                    KeyGlyph(
                                        color = colors.softInk,
                                        size = if (isLargeFont) 17.dp else 13.dp,
                                    )
                                    Text(
                                        text = "Set key in Settings…",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (showMinimumNotice || enabledModels.size <= 1) {
                Text(
                    text = "At least one model must remain enabled for forecasts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.softInk,
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            MinimalOutlineButton(
                label = "Reset to defaults",
                onClick = {
                    showMinimumNotice = false
                    actions.resetModelsToDefault()
                },
                enabled = enabledModels != WeatherModel.defaultEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
    }
}
