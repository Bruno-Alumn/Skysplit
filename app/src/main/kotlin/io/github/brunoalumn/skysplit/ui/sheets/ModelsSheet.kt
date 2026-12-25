package io.github.brunoalumn.skysplit.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.AemetCoverage
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.ui.theme.LocalSkysplitColors

@Composable
fun ModelsSheet(
    state: SkysplitUiState,
    actions: SkysplitActions,
    onDismiss: () -> Unit,
) {
    val colors = LocalSkysplitColors.current
    val enabledModels = state.settings.enabledModels
    var showMinimumNotice by remember { mutableStateOf(false) }

    LaunchedEffect(enabledModels.size) {
        if (enabledModels.size > 1) {
            showMinimumNotice = false
        }
    }

    SkysplitBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(
                title = "Weather models",
                subtitle = "${enabledModels.size} of ${WeatherModel.entries.size} enabled",
                onDismiss = onDismiss,
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                WeatherModel.entries.forEachIndexed { index, model ->
                    if (index > 0) {
                        HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                    }
                    val isEnabled = model in enabledModels
                    val isLastEnabled = isEnabled && enabledModels.size <= 1

                    fun handleToggle() {
                        if (isLastEnabled) {
                            showMinimumNotice = true
                        } else {
                            showMinimumNotice = false
                            actions.toggleModel(model)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 60.dp)
                            .toggleable(
                                value = isEnabled,
                                role = Role.Switch,
                                onValueChange = { handleToggle() },
                            )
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
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = model.displayName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.ink,
                            )
                            Text(
                                text = "${model.provider} · ${model.resolutionLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.softInk,
                            )
                            if (model == WeatherModel.AEMET) {
                                val aemetHint = when {
                                    !state.syncState.hasAemetKey -> "Needs AEMET key — syncs over Tailscale"
                                    state.activeCity != null && !AemetCoverage.isInSpain(state.activeCity) ->
                                        "Active automatically for cities in Spain"
                                    !state.syncState.aemetKeySyncedFromPeer.isNullOrBlank() ->
                                        "Active · synced over Tailscale"
                                    else -> "Active · AEMET key saved"
                                }
                                Text(
                                    text = aemetHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.syncState.hasAemetKey) colors.positive else colors.caution,
                                )
                            }
                        }
                        MinimalSwitch(
                            checked = isEnabled,
                            onCheckedChange = null,
                            enabled = !isLastEnabled,
                        )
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
}
