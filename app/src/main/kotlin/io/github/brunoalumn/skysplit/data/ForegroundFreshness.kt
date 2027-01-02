package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.data.store.AppStore

/** What is out of date in a [SkysplitUiState] when the app comes back to the screen, or when an hour starts. */
internal data class ForegroundFreshness(
    /** The first hour of the comparison, shown as "now", is not the current one. */
    val hourChanged: Boolean,
    /** It is another day in the city, so that the index of the selected day means another day too. */
    val dayChanged: Boolean,
    val needsFetch: Boolean,
) {
    companion object {
        fun evaluate(state: SkysplitUiState, nowMillis: Long): ForegroundFreshness {
            val comparison = state.comparisonData
            val shownHour = comparison?.hourly?.firstOrNull()?.epochMillis
            val currentHour = ForecastAligner.floorToHour(nowMillis)
            val hourChanged = shownHour != null && shownHour != currentHour
            val fetchedAt = comparison?.lastUpdatedMillis ?: 0L
            val age = nowMillis - fetchedAt
            return ForegroundFreshness(
                hourChanged = hourChanged,
                dayChanged = hourChanged && comparison.days.firstOrNull()?.let { nowMillis >= it.endMillis } == true,
                needsFetch = state.isHydrated && state.activeCity != null && !state.isRefreshing &&
                    fetchedAt > 0L && (age < 0L || age > AppStore.FRESH_CACHE_AGE_MILLIS),
            )
        }

        const val LOCATION_RESUME_THROTTLE_MILLIS: Long = 15L * 60L * 1_000L

        fun shouldRefreshCurrentLocationOnResume(
            isUsingCurrentLocation: Boolean,
            hasPermission: Boolean,
            isLocating: Boolean,
            lastCheckedMillis: Long,
            nowMillis: Long,
        ): Boolean {
            if (!isUsingCurrentLocation || !hasPermission || isLocating) return false
            if (lastCheckedMillis <= 0L) return true
            val elapsed = nowMillis - lastCheckedMillis
            return elapsed < 0L || elapsed >= LOCATION_RESUME_THROTTLE_MILLIS
        }

        fun millisToNextHour(nowMillis: Long): Long =
            ForecastAligner.floorToHour(nowMillis) + ForecastAligner.HOUR_MILLIS - nowMillis
    }
}
