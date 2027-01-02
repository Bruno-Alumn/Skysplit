package io.github.brunoalumn.skysplit.data

import io.github.brunoalumn.skysplit.core.contract.SkysplitUiState
import io.github.brunoalumn.skysplit.core.model.DailyOutlookDay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ForegroundFreshnessTest {
    private val hour = 3_600_000L
    private val builtAt = 1_774_695_600_000L // 2026-03-28 11:00 UTC, 12:00 in Madrid

    private fun state(refreshing: Boolean = false): SkysplitUiState {
        val comparison = DebugDemoSeeding.buildStressComparison(builtAt).let { stress ->
            stress.copy(
                city = DebugDemoSeeding.MADRID,
                hourly = stress.hourly.mapIndexed { i, h -> h.copy(epochMillis = builtAt + i * hour) },
                days = listOf(DailyOutlookDay(0, builtAt, endMillis = builtAt + 12 * hour, firstHourIndex = 0, lastHourIndex = 11)),
                lastUpdatedMillis = builtAt,
            )
        }
        return SkysplitUiState(
            isHydrated = true,
            isRefreshing = refreshing,
            activeCity = comparison.city,
            comparisonData = comparison,
        )
    }

    private fun evaluate(minutes: Int, state: SkysplitUiState = state()) =
        ForegroundFreshness.evaluate(state, builtAt + minutes * 60_000L)

    @Test
    fun `forecasts are fetched when the connection comes back if they are old or the clock was set back`() {
        fun isDue(minutes: Int) = ConnectivityRecoveryGate.evaluateTargets(
            state = state(),
            hasPendingFailure = false,
            nowMillis = builtAt + minutes * 60_000L,
        ).refreshForecasts
        assertFalse(isDue(10))
        assertTrue(isDue(60))
        assertTrue(isDue(-60))
    }

    @Test
    fun `nothing to do within the hour while the data is fresh`() {
        assertEquals(ForegroundFreshness(false, false, false), evaluate(minutes = 10))
        assertEquals(ForegroundFreshness(false, false, false), ForegroundFreshness.evaluate(SkysplitUiState(), builtAt))
    }

    @Test
    fun `an hour that is over is replaced, and the day only when it changes in the city`() {
        assertEquals(ForegroundFreshness(true, false, true), evaluate(minutes = 9 * 60))
        // 22:00 UTC is still the 28th, 23:00 UTC is midnight in Madrid.
        assertEquals(ForegroundFreshness(true, false, true), evaluate(minutes = 11 * 60 + 59))
        assertEquals(ForegroundFreshness(true, true, true), evaluate(minutes = 12 * 60))
    }

    @Test
    fun `does not fetch twice at once`() {
        assertEquals(ForegroundFreshness(true, false, false), evaluate(minutes = 90, state = state(refreshing = true)))
    }

    @Test
    fun `waits for the start of the next hour`() {
        assertEquals(hour, ForegroundFreshness.millisToNextHour(builtAt))
        assertEquals(60_000L, ForegroundFreshness.millisToNextHour(builtAt + 59 * 60_000L))
    }

    @Test
    fun `current location warm-resume check respects 15-minute throttle, permission, locating guard, and clock rollback`() {
        assertFalse(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = false,
                hasPermission = true,
                isLocating = false,
                lastCheckedMillis = 0L,
                nowMillis = builtAt,
            ),
        )
        assertFalse(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = true,
                hasPermission = false,
                isLocating = false,
                lastCheckedMillis = 0L,
                nowMillis = builtAt,
            ),
        )
        assertFalse(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = true,
                hasPermission = true,
                isLocating = true,
                lastCheckedMillis = 0L,
                nowMillis = builtAt,
            ),
        )
        assertFalse(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = true,
                hasPermission = true,
                isLocating = false,
                lastCheckedMillis = builtAt - 10 * 60_000L,
                nowMillis = builtAt,
            ),
        )
        assertTrue(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = true,
                hasPermission = true,
                isLocating = false,
                lastCheckedMillis = builtAt - 15 * 60_000L,
                nowMillis = builtAt,
            ),
        )
        assertTrue(
            ForegroundFreshness.shouldRefreshCurrentLocationOnResume(
                isUsingCurrentLocation = true,
                hasPermission = true,
                isLocating = false,
                lastCheckedMillis = builtAt + 5 * 60_000L,
                nowMillis = builtAt,
            ),
        )
    }
}
