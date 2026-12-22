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

package org.breezyweather.sync

import android.content.SharedPreferences
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.breezyweather.background.sync.TailscaleSyncState
import org.breezyweather.sources.sync.TailscaleSyncStore
import org.junit.jupiter.api.Test

class TailscaleSyncStoreTest {

    private val values = HashMap<String, Any?>()
    private val editor = mockk<SharedPreferences.Editor> {
        every { putBoolean(any(), any()) } answers {
            values[firstArg()] = secondArg<Boolean>()
            self as SharedPreferences.Editor
        }
        every { putString(any(), any()) } answers {
            values[firstArg()] = secondArg<String?>()
            self as SharedPreferences.Editor
        }
        every { apply() } returns Unit
    }
    private val preferences = mockk<SharedPreferences> {
        every { getBoolean(any(), any()) } answers { values[firstArg()] as Boolean? ?: secondArg() }
        every { getString(any(), any()) } answers { values[firstArg()] as String? ?: secondArg() }
        every { edit() } returns editor
    }

    @Test
    fun `sync is off, has no passphrase and includes keys until the user says otherwise`() {
        val store = TailscaleSyncStore(preferences)
        store.isEnabled shouldBe false
        store.passphrase shouldBe ""
        store.includeApiKeys shouldBe true
        // What is shown before anything is read
        TailscaleSyncState().includeApiKeys shouldBe true
    }

    @Test
    fun `keys that the user chose not to sync stay so`() {
        TailscaleSyncStore(preferences).includeApiKeys = false
        TailscaleSyncStore(preferences).includeApiKeys shouldBe false
    }
}
