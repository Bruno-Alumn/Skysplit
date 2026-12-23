package io.github.brunoalumn.skysplit.ui.radar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.brunoalumn.skysplit.core.contract.SkysplitActions
import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState

@Composable
fun RadarTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    isTabletop: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = state.activeCity?.name?.let { "Radar · $it" } ?: "Radar",
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
