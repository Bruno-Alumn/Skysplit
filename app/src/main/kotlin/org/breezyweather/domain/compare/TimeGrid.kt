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

package org.breezyweather.domain.compare

import java.util.Calendar
import java.util.TimeZone

const val HOUR_IN_MILLIS = 3_600_000L

/**
 * Hours on which all models are aligned. Hours are always UTC hours, whatever the time zone of the location is.
 */
data class TimeGrid(
    /**
     * Epoch in milliseconds
     */
    val start: Long,
    val size: Int,
    /**
     * Tells which day is today. In time zones that are not aligned with UTC hours, the first hour may have started
     * yesterday.
     */
    val now: Long = start,
) {
    val indices: IntRange
        get() = 0 until size

    fun timeAt(index: Int): Long = start + index * HOUR_IN_MILLIS

    /**
     * Splits the grid in local days. The first one starts at the current hour, others at midnight.
     */
    fun toDays(timeZone: TimeZone): List<DayRange> {
        if (size == 0) return emptyList()
        val calendar = Calendar.getInstance(timeZone)
        val days = mutableListOf<DayRange>()
        var dayStart = 0
        var currentDay = calendar.dayAt(now)
        for (index in 1..size) {
            val day = if (index < size) calendar.dayAt(timeAt(index)) else null
            if (day != currentDay) {
                days.add(DayRange(offset = days.size, firstIndex = dayStart, lastIndex = index - 1))
                dayStart = index
                currentDay = day ?: currentDay
            }
        }
        return days
    }

    /**
     * Groups hours by [stepHours], based on local time, so that 3-hour blocks always start at 0:00, 3:00, 6:00…
     * The first block might be shorter if it’s already started.
     */
    fun toBlocks(stepHours: Int, timeZone: TimeZone): List<IntRange> {
        require(stepHours > 0) { "stepHours must be positive, but was $stepHours" }
        val calendar = Calendar.getInstance(timeZone)

        // When the clock changes, an hour may be skipped (including midnight) or repeated
        fun blockAt(index: Int) = calendar.dayAt(timeAt(index)) to calendar[Calendar.HOUR_OF_DAY] / stepHours

        val blocks = mutableListOf<IntRange>()
        var blockStart = 0
        var currentBlock = if (size > 0) blockAt(0) else null
        for (index in 1 until size) {
            val block = blockAt(index)
            if (stepHours == 1 || block != currentBlock) {
                blocks.add(blockStart until index)
                blockStart = index
                currentBlock = block
            }
        }
        if (size > 0) blocks.add(blockStart until size)
        return blocks
    }

    private fun Calendar.dayAt(time: Long): Int {
        timeInMillis = time
        return this[Calendar.YEAR] * 1000 + this[Calendar.DAY_OF_YEAR]
    }

    data class DayRange(
        /**
         * Number of days after today
         */
        val offset: Int,
        val firstIndex: Int,
        val lastIndex: Int,
    )

    companion object {
        /**
         * Starts at the current hour, and ends at the end of the local day that is [daysAfterToday] days after today
         */
        fun create(now: Long, timeZone: TimeZone, daysAfterToday: Int): TimeGrid {
            val start = Math.floorDiv(now, HOUR_IN_MILLIS) * HOUR_IN_MILLIS
            val end = Calendar.getInstance(timeZone).apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, daysAfterToday + 1)
            }.timeInMillis
            // Rounded up for time zones that are not aligned with UTC hours
            return TimeGrid(
                start = start,
                size = ((end - start + HOUR_IN_MILLIS - 1) / HOUR_IN_MILLIS).toInt(),
                now = now
            )
        }
    }
}
