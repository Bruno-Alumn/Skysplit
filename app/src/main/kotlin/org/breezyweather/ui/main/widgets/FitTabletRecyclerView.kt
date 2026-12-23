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

package org.breezyweather.ui.main.widgets

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.RecyclerView
import org.breezyweather.R

class FitTabletRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : RecyclerView(context, attrs, defStyleAttr) {

    private var horizontalInsetLeft = 0
    private var horizontalInsetRight = 0

    init {
        applyHorizontalPadding()
    }

    fun updateSafeHorizontalInsets(left: Int, right: Int) {
        if (horizontalInsetLeft != left || horizontalInsetRight != right) {
            horizontalInsetLeft = left
            horizontalInsetRight = right
            applyHorizontalPadding()
        }
    }

    private fun applyHorizontalPadding() {
        val baseMargin = resources.getDimensionPixelSize(R.dimen.normal_margin) / 2
        setPadding(
            baseMargin + horizontalInsetLeft,
            paddingTop,
            baseMargin + horizontalInsetRight,
            paddingBottom
        )
    }
}
