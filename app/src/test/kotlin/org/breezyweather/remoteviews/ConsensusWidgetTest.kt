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

package org.breezyweather.remoteviews

import io.kotest.matchers.shouldBe
import org.breezyweather.remoteviews.presenters.ConsensusWidgetIMP
import org.junit.jupiter.api.Test

class ConsensusWidgetTest {

    @Test
    fun `models are only displayed when there is enough space`() {
        // 4×1, 4×2, 3×2, 5×2
        ConsensusWidgetIMP.getModelCount(320f, 60f) shouldBe 0
        ConsensusWidgetIMP.getModelCount(320f, 130f) shouldBe 3
        ConsensusWidgetIMP.getModelCount(360f, 130f) shouldBe 4
        ConsensusWidgetIMP.getModelCount(250f, 130f) shouldBe 2
        ConsensusWidgetIMP.getModelCount(500f, 130f) shouldBe 4
        ConsensusWidgetIMP.getModelCount(0f, 130f) shouldBe 0
    }
}
