/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.background.updater.model

/**
 * Lenient semantic version, which is able to read versions such as `1.0.0`, `v1.0.0`, `skysplit-v1.1`, `1.0.0-beta2`,
 * `1.0.0_freenet` or `1.0.0-r1234`.
 */
data class ReleaseVersion(
    val numbers: List<Int>,
    /**
     * Null for a stable version
     */
    val preRelease: PreRelease? = null,
) : Comparable<ReleaseVersion> {

    data class PreRelease(
        val stage: Int,
        val number: Int,
    ) : Comparable<PreRelease> {
        override fun compareTo(other: PreRelease): Int {
            return compareValuesBy(this, other, PreRelease::stage, PreRelease::number)
        }
    }

    override fun compareTo(other: ReleaseVersion): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            // 1.1 and 1.1.0 are the same version
            val diff = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return when {
            preRelease == null && other.preRelease == null -> 0
            // A stable version is always more recent than its pre-releases
            preRelease == null -> 1
            other.preRelease == null -> -1
            else -> preRelease.compareTo(other.preRelease)
        }
    }

    companion object {
        private val VERSION_REGEX = Regex("""(?<![\d.])\d+(?:\.\d+)*""")
        private val PRE_RELEASE_REGEX = Regex("""^[-_.+]?(alpha|beta|pre|rc)[-_.]?(\d*)""", RegexOption.IGNORE_CASE)
        private val PRE_RELEASE_STAGES = arrayOf("alpha", "beta", "pre", "rc")

        fun parseOrNull(value: String): ReleaseVersion? {
            val match = VERSION_REGEX.find(value) ?: return null
            val numbers = match.value.split('.').map { it.toIntOrNull() ?: return null }
            return ReleaseVersion(
                numbers = numbers,
                preRelease = PRE_RELEASE_REGEX.find(value.substring(match.range.last + 1))?.let {
                    PreRelease(
                        stage = PRE_RELEASE_STAGES.indexOf(it.groupValues[1].lowercase()),
                        number = it.groupValues[2].toIntOrNull() ?: 0
                    )
                }
            )
        }

        /**
         * @return false if one of the versions can’t be read, as we don’t want to suggest an update we know nothing about
         */
        fun isNewer(currentVersion: String, latestVersion: String): Boolean {
            val current = parseOrNull(currentVersion) ?: return false
            val latest = parseOrNull(latestVersion) ?: return false
            return latest > current
        }
    }
}
