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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Wind as it’s drawn above the map, which has the north at the top
 *
 * @param direction where the wind comes from, in degrees
 * @param speed in m/s
 */
class WindStream(direction: Double, speed: Double) {
    private val angle = Math.toRadians(direction + 180)

    /**
     * Where the wind goes, as on the screen: to the right for the east. Its length is 1, with [y].
     */
    val x: Double = sin(angle)

    /**
     * To the bottom for the south
     */
    val y: Double = -cos(angle)

    /**
     * Whether there is too little wind to tell where it goes
     */
    val isCalm: Boolean = !(speed >= CALM_SPEED)

    /**
     * How fast it’s drawn, from 0 to 1 for a storm. A gale is not ten times as fast as a breeze on the screen,
     * otherwise one of them could not be read.
     */
    val pace: Double = if (isCalm) 0.0 else sqrt(speed.coerceAtMost(MAX_SPEED) / MAX_SPEED)

    companion object {
        const val CALM_SPEED = 0.3
        const val MAX_SPEED = 30.0
    }
}

/**
 * Particles carried by the wind. Each of them appears somewhere, follows the wind while fading in then out, and
 * appears again somewhere else.
 *
 * Nothing is kept from an image to the next one: where a particle is only depends on the time. So drawing always costs
 * the same, and nothing drifts when images are skipped.
 */
class WindParticles(
    val count: Int,
    private val seed: Int = 0,
) {
    /**
     * Filled by [locate], so that nothing is allocated for each image
     */
    class Particle {
        /**
         * Between 0 and 1, as [y]: what leaves the area on a side comes back on the other one
         */
        var x = 0.0
        var y = 0.0

        /**
         * From 0 when it appears or disappears, to 1
         */
        var opacity = 0.0
    }

    /**
     * @param time in seconds
     * @param velocityX share of the width of the area that is crossed in a second. It’s an average, as some particles
     * are faster than others.
     * @param velocityY the same for its height
     */
    fun locate(index: Int, time: Double, velocityX: Double, velocityY: Double, into: Particle) {
        // They don’t all appear at the same time
        val lives = time / LIFETIME + random(index, 0, PHASE)
        val life = floor(lives)
        val age = lives - life
        val elapsed = age * LIFETIME * (MIN_PACE + (MAX_PACE - MIN_PACE) * random(index, 0, PACE))
        into.x = (random(index, life.toLong(), X) + velocityX * elapsed).mod(1.0)
        into.y = (random(index, life.toLong(), Y) + velocityY * elapsed).mod(1.0)
        into.opacity = sin(PI * age)
    }

    /**
     * Always the same number between 0 and 1 for the same parameters
     */
    private fun random(index: Int, life: Long, salt: Long): Double {
        var bits = (seed.toLong() shl 32) xor index.toLong()
        bits = bits * GOLDEN_GAMMA + life
        bits = bits * GOLDEN_GAMMA + salt
        // SplitMix64, which gives numbers that look unrelated for inputs that follow each other
        bits = (bits xor (bits ushr 30)) * MIX_1
        bits = (bits xor (bits ushr 27)) * MIX_2
        bits = bits xor (bits ushr 31)
        return (bits ushr 11) * DOUBLE_UNIT
    }

    companion object {
        /**
         * In seconds
         */
        const val LIFETIME = 2.6
        const val MIN_PACE = 0.65
        const val MAX_PACE = 1.35

        private const val PHASE = 1L
        private const val PACE = 2L
        private const val X = 3L
        private const val Y = 4L
        private val GOLDEN_GAMMA = 0x9E3779B97F4A7C15UL.toLong()
        private val MIX_1 = 0xBF58476D1CE4E5B9UL.toLong()
        private val MIX_2 = 0x94D049BB133111EBUL.toLong()
        private const val DOUBLE_UNIT = 1.0 / (1L shl 53)
    }
}
