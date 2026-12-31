package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.data.network.CaptivePortalException
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import kotlinx.coroutines.delay

/**
 * What the radar shows while its list of images is asked for, and when that fails. A quiet request is one that nobody
 * made: what is on screen stays until there is something new to show.
 */
internal object RadarListState {
    /** How long after a failure the list is asked for again, while there is none. */
    const val RETRY_MILLIS = 30_000L

    /** A new image comes every 10 minutes, and takes a while to be there. */
    const val NEW_IMAGE_AGE_MILLIS = 12L * 60_000L

    fun hasFailed(radar: RadarState): Boolean =
        radar.frames.isEmpty() && !radar.isLoading && radar.errorMessage != null

    /** Asks every [RETRY_MILLIS] until it is cancelled, for the first time after that long. */
    suspend fun keepAsking(ask: () -> Unit) {
        while (true) {
            delay(RETRY_MILLIS)
            ask()
        }
    }

    fun started(radar: RadarState, isQuiet: Boolean): RadarState =
        if (isQuiet) radar else radar.copy(isLoading = true, errorMessage = null)

    fun failed(radar: RadarState, error: Exception, isQuiet: Boolean, nowMillis: Long): RadarState {
        val isEmpty = radar.frames.isEmpty()
        // The images are still good.
        if (isQuiet && !isEmpty && !RadarMath.isManifestExpired(radar.frames, nowMillis)) return radar
        val isServerBusy = error is HttpStatusException && (error.code == 429 || error.code == 503)
        return radar.copy(
            isLoading = false,
            isPlaying = radar.isPlaying && radar.frames.size >= 2,
            errorMessage = when {
                error is CaptivePortalException && isEmpty -> "Network sign-in required for radar"
                error is CaptivePortalException -> "Network sign-in required · showing last loaded radar"
                isServerBusy && isEmpty -> "The radar server is busy. Try again later"
                isServerBusy -> "Radar server busy · showing last loaded radar"
                isEmpty -> "Offline or unable to load radar frames"
                else -> "Offline · showing last loaded radar"
            },
        )
    }
}
