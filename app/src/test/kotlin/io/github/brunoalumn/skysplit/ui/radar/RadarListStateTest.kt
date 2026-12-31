package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class RadarListStateTest {
    private val busy = HttpStatusException(429, "HTTP 429")
    private val imageTime = 1_700_000_000L
    private val withImages = RadarState(
        frames = listOf(RadarFrame(imageTime - 600L, "/a"), RadarFrame(imageTime, "/b")),
        isPlaying = true,
    )

    private fun after(minutes: Long): Long = (imageTime + minutes * 60L) * 1000L

    @Test
    fun `a quiet retry leaves the message on screen, also while the server is busy`() {
        val failed = RadarListState.failed(RadarState(isLoading = true), busy, isQuiet = false, nowMillis = 0L)
        assertTrue(RadarListState.hasFailed(failed))
        assertEquals("The radar server is busy. Try again later", failed.errorMessage)

        val asking = RadarListState.started(failed, isQuiet = true)
        assertEquals(failed, asking)
        assertEquals(failed, RadarListState.failed(asking, busy, isQuiet = true, nowMillis = 0L))
        // It says what is wrong now.
        val offline = RadarListState.failed(asking, IOException(), isQuiet = true, nowMillis = 0L)
        assertEquals("Offline or unable to load radar frames", offline.errorMessage)

        val asked = RadarListState.started(failed, isQuiet = false)
        assertTrue(asked.isLoading)
        assertEquals(null, asked.errorMessage)
        assertFalse(RadarListState.hasFailed(asked))
    }

    @Test
    fun `a quiet refresh that fails says so only once the images are too old`() {
        assertEquals(withImages, RadarListState.failed(withImages, IOException(), isQuiet = true, nowMillis = after(15)))
        val old = RadarListState.failed(withImages, IOException(), isQuiet = true, nowMillis = after(31))
        assertEquals("Offline · showing last loaded radar", old.errorMessage)
        assertTrue(old.isPlaying)
        val asked = RadarListState.failed(withImages, busy, isQuiet = false, nowMillis = after(15))
        assertEquals("Radar server busy · showing last loaded radar", asked.errorMessage)
        assertFalse(RadarListState.hasFailed(asked))
    }

    @Test
    fun `new images are asked for when they should be there, and not all the time`() {
        fun isDue(minutes: Long, lastAttempt: Long) = RadarMath.shouldAutoRefreshManifest(
            frames = withImages.frames,
            nowMillis = after(minutes),
            lastRefreshAttemptMillis = lastAttempt,
            maxAgeMillis = RadarListState.NEW_IMAGE_AGE_MILLIS,
        )
        assertFalse(isDue(11, lastAttempt = 0L))
        assertTrue(isDue(12, lastAttempt = 0L))
        assertFalse(isDue(16, lastAttempt = after(12)))
        assertTrue(isDue(17, lastAttempt = after(12)))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the list is asked for every 30 seconds until that is cancelled`() = runTest {
        var asked = 0
        val asking = launch { RadarListState.keepAsking { asked++ } }
        advanceTimeBy(29_999L)
        assertEquals(0, asked)
        advanceTimeBy(60_002L)
        assertEquals(3, asked)
        asking.cancel()
        advanceTimeBy(60_000L)
        assertEquals(3, asked)
    }
}
