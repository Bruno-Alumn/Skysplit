package io.github.brunoalumn.skysplit.ui.radar

import io.github.brunoalumn.skysplit.core.model.RadarFrame
import io.github.brunoalumn.skysplit.core.model.RadarState
import io.github.brunoalumn.skysplit.data.network.CaptivePortalException
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.data.network.NoRadarImagesException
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

    /** How old the list may be when the radar is opened. */
    private const val FRESH_MILLIS = 5L * 60_000L

    /** Also when it was loaded later than now, which means that the clock was set back. */
    fun isListOld(fetchedAtMillis: Long, nowMillis: Long): Boolean = nowMillis - fetchedAtMillis !in 0L..FRESH_MILLIS

    /** The same images on another server are not the same: those of the old one may be gone. */
    fun hasSameImages(radar: RadarState, host: String, frames: List<RadarFrame>): Boolean =
        host == radar.host && frames == radar.frames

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

    /** Clears an obsolete soft error once loaded frames are fresh again (e.g. after correcting a fast clock offline). */
    fun syncFreshness(radar: RadarState, nowMillis: Long): RadarState =
        if (radar.errorMessage != null && hasGoodImages(radar, nowMillis)) {
            radar.copy(errorMessage = null)
        } else {
            radar
        }

    fun failed(radar: RadarState, error: Exception, isQuiet: Boolean, nowMillis: Long): RadarState {
        val isEmpty = radar.frames.isEmpty()
        if (isQuiet && hasGoodImages(radar, nowMillis)) return radar
        val isServerBusy = error is HttpStatusException && (error.code == 429 || error.code == 503)
        return radar.copy(
            isLoading = false,
            isPlaying = radar.isPlaying && radar.frames.size >= 2,
            errorMessage = when {
                error is CaptivePortalException && isEmpty -> "Network sign-in required for radar"
                error is CaptivePortalException -> "Network sign-in required · showing last loaded radar"
                isServerBusy && isEmpty -> "The radar server is busy. Try again later"
                isServerBusy -> "Radar server busy · showing last loaded radar"
                error is NoRadarImagesException && isEmpty -> "No radar frames available right now"
                error is NoRadarImagesException -> "No new radar images · showing last loaded radar"
                isEmpty -> "Offline or unable to load radar frames"
                else -> "Offline · showing last loaded radar"
            },
        )
    }

    private fun hasGoodImages(radar: RadarState, nowMillis: Long): Boolean =
        radar.frames.isNotEmpty() && !RadarMath.areImagesOld(radar.frames, nowMillis)
}
