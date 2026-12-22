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

package org.breezyweather.compare

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.CompareSelection
import org.junit.jupiter.api.Test

class CompareSelectionTest {

    private var saved: String? = null
    private val available = CompareModel.catalog.map { it.id }
    private fun createSelection() = CompareSelection(read = { saved }, write = { saved = it })

    @Test
    fun `default selection`() {
        createSelection().modelIds.value shouldContainExactlyInAnyOrder
            listOf("ecmwf_ifs025", "gfs_seamless", "icon_seamless", "metno", "meteofrance_seamless")
        // Nothing is saved until the user changes something
        saved shouldBe null
    }

    @Test
    fun `selection is restored`() {
        val selection = createSelection()
        selection.toggle("gfs_seamless", available) shouldBe true
        selection.toggle("gem_seamless", available) shouldBe true
        selection.toggle(CompareModel.PRIMARY_ID, available + CompareModel.PRIMARY_ID) shouldBe true

        val restored = createSelection().modelIds.value
        restored shouldBe selection.modelIds.value
        restored shouldNotContain "gfs_seamless"
        restored shouldContainExactlyInAnyOrder listOf(
            "ecmwf_ifs025",
            "icon_seamless",
            "metno",
            "meteofrance_seamless",
            "gem_seamless",
            "primary"
        )
    }

    @Test
    fun `at least one model that can be displayed stays selected`() {
        saved = "ecmwf_ifs025&primary"
        val selection = createSelection()
        // This location has no distinct main source
        selection.toggle("ecmwf_ifs025", available) shouldBe false
        selection.modelIds.value shouldContainExactlyInAnyOrder listOf("ecmwf_ifs025", "primary")
        saved shouldBe "ecmwf_ifs025&primary"
    }

    @Test
    fun `invalid values are ignored`() {
        CompareSelection.fromValue("unknown&gfs_seamless&") shouldContainExactly setOf("gfs_seamless")
        CompareSelection.fromValue("unknown") shouldBe CompareModel.defaultSelection
        CompareSelection.fromValue("") shouldBe CompareModel.defaultSelection
        CompareSelection.fromValue(null) shouldBe CompareModel.defaultSelection
    }
}
