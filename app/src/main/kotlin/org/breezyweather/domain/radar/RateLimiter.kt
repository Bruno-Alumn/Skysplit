/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.domain.radar

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lets at most [maxRequests] through during any period of [window] milliseconds. Others wait for their turn.
 *
 * @param clock must never go backwards
 */
class RateLimiter(
    private val maxRequests: Int,
    private val window: Long,
    private val clock: () -> Long,
) {
    private val times = ArrayDeque<Long>()
    private val mutex = Mutex()

    suspend fun acquire() = mutex.withLock {
        if (times.size >= maxRequests) {
            val waitTime = times.first() + window - clock()
            if (waitTime > 0) delay(waitTime)
            times.removeFirst()
        }
        times.addLast(clock())
    }
}
