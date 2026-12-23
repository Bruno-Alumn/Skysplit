package io.github.brunoalumn.skysplit.ui.accuracy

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
fun AccuracyTab(
    state: SkysplitUiState,
    actions: SkysplitActions,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = state.accuracySummary?.headline?.ifBlank { "Accuracy" } ?: "Accuracy",
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
