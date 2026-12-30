package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.data.store.AppStore
import java.util.Calendar
import java.util.TimeZone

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
                dayChanged = hourChanged &&
                    localDay(shownHour, comparison.city.timeZoneId) != localDay(nowMillis, comparison.city.timeZoneId),
                needsFetch = state.isHydrated && state.activeCity != null && !state.isRefreshing &&
                    fetchedAt > 0L && (age < 0L || age > AppStore.FRESH_CACHE_AGE_MILLIS),
            )
        }

        fun millisToNextHour(nowMillis: Long): Long =
            ForecastAligner.floorToHour(nowMillis) + ForecastAligner.HOUR_MILLIS - nowMillis

        private fun localDay(millis: Long, timeZoneId: String): Int =
            Calendar.getInstance(TimeZone.getTimeZone(timeZoneId)).run {
                timeInMillis = millis
                get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR)
            }
    }
}
