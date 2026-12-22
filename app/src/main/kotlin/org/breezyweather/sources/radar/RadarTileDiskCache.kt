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

package org.breezyweather.sources.radar

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Tiles kept on the disk, so that the map is there at once when coming back, and servers are not asked for the same
 * images again. Each tile is only valid for the time given when saving it, and the least recently used ones are
 * removed when there are too many of them.
 *
 * It never fails: a tile that can’t be read or written is only a tile that is not there.
 *
 * @param directory must not be used for anything else
 * @param maxSize in bytes
 * @param clock epoch in milliseconds
 */
class RadarTileDiskCache(
    private val directory: File,
    private val maxSize: Long,
    private val clock: () -> Long,
) {
    private class Entry(
        val name: String,
        val file: File,
        val size: Long,
        val savedAt: Long,
        val timeToLive: Long,
    ) {
        /**
         * If it was saved in the future, the clock changed and nothing can be said about its age
         */
        fun isExpired(now: Long): Boolean = now < savedAt || now - savedAt >= timeToLive
    }

    /**
     * From the least to the most recently used. Reading one makes it the last one.
     */
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var isLoaded = false

    private var totalSize = 0L

    /**
     * In bytes
     */
    val size: Long
        @Synchronized get() {
            load()
            return totalSize
        }

    val count: Int
        @Synchronized get() {
            load()
            return entries.size
        }

    /**
     * @return null if it’s not there, or no longer valid
     */
    @Synchronized
    fun get(key: String): ByteArray? {
        load()
        val name = nameOf(key)
        val entry = entries[name] ?: return null
        val now = clock()
        if (entry.isExpired(now)) {
            delete(name)
            return null
        }
        return try {
            entry.file.readBytes().also {
                // Files are sorted by this date when starting again
                entry.file.setLastModified(now)
            }
        } catch (_: IOException) {
            delete(name)
            null
        }
    }

    /**
     * @param timeToLive in milliseconds
     */
    @Synchronized
    fun put(key: String, bytes: ByteArray, timeToLive: Long) {
        load()
        val name = nameOf(key)
        delete(name)
        if (bytes.size > maxSize || timeToLive <= 0) return

        val now = clock()
        val fileName = listOf(name, now.toString(RADIX), timeToLive.toString(RADIX)).joinToString(SEPARATOR)
        val file = File(directory, fileName + EXTENSION)
        // Never a half-written tile, even if the app is killed in the meantime
        val temporaryFile = File(directory, name + TEMPORARY_EXTENSION)
        try {
            directory.mkdirs()
            temporaryFile.writeBytes(bytes)
            if (!temporaryFile.renameTo(file)) throw IOException("Can’t rename $temporaryFile")
            file.setLastModified(now)
        } catch (_: IOException) {
            temporaryFile.delete()
            file.delete()
            return
        }
        add(Entry(name, file, bytes.size.toLong(), now, timeToLive))
        trim(now)
    }

    @Synchronized
    fun remove(key: String) {
        load()
        delete(nameOf(key))
    }

    /**
     * Reads what previous launches left
     */
    private fun load() {
        if (isLoaded) return
        isLoaded = true
        val now = clock()
        directory.listFiles().orEmpty()
            .mapNotNull { file ->
                when {
                    !file.isFile -> null
                    // Writing it was interrupted
                    file.name.endsWith(TEMPORARY_EXTENSION) -> null.also { file.delete() }
                    file.name.endsWith(EXTENSION) -> parse(file)?.takeUnless { it.isExpired(now) }
                        ?: null.also { file.delete() }
                    else -> null
                }
            }
            .sortedWith(compareBy<Entry> { it.file.lastModified() }.thenBy { it.name })
            .forEach { entry ->
                val existing = entries[entry.name]
                when {
                    existing == null -> add(entry)
                    // Two files for the same tile: the previous one could not be deleted
                    existing.savedAt >= entry.savedAt -> entry.file.delete()
                    else -> {
                        delete(existing.name)
                        add(entry)
                    }
                }
            }
        trim(now)
    }

    private fun parse(file: File): Entry? {
        val parts = file.name.removeSuffix(EXTENSION).split(SEPARATOR)
        if (parts.size != 3) return null
        return Entry(
            name = parts[0],
            file = file,
            size = file.length(),
            savedAt = parts[1].toLongOrNull(RADIX) ?: return null,
            timeToLive = parts[2].toLongOrNull(RADIX) ?: return null
        )
    }

    private fun trim(now: Long) {
        if (totalSize <= maxSize) return
        // Rather those that can’t be used anymore
        entries.values.filter { it.isExpired(now) }.forEach { delete(it.name) }
        while (totalSize > maxSize) delete(entries.keys.firstOrNull() ?: break)
    }

    private fun add(entry: Entry) {
        entries[entry.name] = entry
        totalSize += entry.size
    }

    private fun delete(name: String) {
        val entry = entries.remove(name) ?: return
        totalSize -= entry.size
        entry.file.delete()
    }

    /**
     * Addresses are too long, and have characters that are not allowed in the name of a file
     */
    private fun nameOf(key: String): String {
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }

    companion object {
        const val DIRECTORY_NAME = "radar_tiles"
        const val MAX_SIZE = 25L * 1024 * 1024

        /**
         * The map hardly changes, and OpenStreetMap asks for its tiles to be kept
         */
        const val MAP_TIME_TO_LIVE = 7 * 24 * 3_600_000L

        /**
         * Enough to come back to the map or to play the animation again. Images of the radar are replaced by new ones
         * all the time, so keeping them longer would only fill the disk.
         */
        const val RADAR_TIME_TO_LIVE = 20 * 60_000L

        private const val EXTENSION = ".tile"
        private const val TEMPORARY_EXTENSION = ".tmp"
        private const val SEPARATOR = "_"
        private const val RADIX = 36
    }
}
