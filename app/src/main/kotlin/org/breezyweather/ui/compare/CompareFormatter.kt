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

package org.breezyweather.ui.compare

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import breezyweather.domain.location.model.Location
import org.breezyweather.R
import org.breezyweather.common.extensions.currentLocale
import org.breezyweather.common.extensions.formatMeasure
import org.breezyweather.common.extensions.getFormattedTime
import org.breezyweather.common.extensions.getHour
import org.breezyweather.common.extensions.getHourIn24Format
import org.breezyweather.common.extensions.getWeek
import org.breezyweather.common.extensions.is12Hour
import org.breezyweather.common.extensions.toDate
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.unit.formatting.UnitWidth
import org.breezyweather.unit.precipitation.Precipitation.Companion.millimeters
import org.breezyweather.unit.precipitation.PrecipitationUnit
import org.breezyweather.unit.speed.Speed.Companion.metersPerSecond
import org.breezyweather.unit.speed.SpeedUnit
import org.breezyweather.unit.temperature.Temperature.Companion.celsius
import org.breezyweather.unit.temperature.TemperatureUnit
import java.text.NumberFormat

/**
 * Formats values with units chosen by the user
 *
 * There are hundreds of values in the table, so units and number formats are only initialized once. Must be used from a
 * single thread.
 */
internal class CompareFormatter(
    private val context: Context,
    private val location: Location,
    units: CompareUnits,
) {
    private val temperatureUnit = units.temperature
    private val speedUnit = units.speed
    private val precipitationUnit = units.precipitation
    private val is12Hour = units.is12Hour

    private val numberFormats = List(4) { decimals ->
        NumberFormat.getNumberInstance(context.currentLocale).apply {
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
        }
    }
    private val percentFormat = NumberFormat.getPercentInstance(context.currentLocale)

    // Extracted from a formatted value, to be consistent with the rest of the app (mph instead of mi/h)
    private val speedUnitName = 0.0.metersPerSecond
        .formatMeasure(context, valueWidth = UnitWidth.NARROW)
        .withoutNumber()
    private val precipitationUnitName = 0.0.millimeters
        .formatMeasure(context, precipitationUnit, valueWidth = UnitWidth.NARROW)
        .withoutNumber()

    private fun String.withoutNumber() = stripNumericParts(this)

    /**
     * Converts a value from the unit used in the domain to the one chosen by the user
     */
    fun convert(metric: CompareMetric, value: Double): Double = when (metric) {
        CompareMetric.TEMPERATURE -> value.celsius.toDouble(temperatureUnit)
        CompareMetric.WIND -> value.metersPerSecond.toDouble(speedUnit)
        CompareMetric.PRECIPITATION -> value.millimeters.toDouble(precipitationUnit)
        CompareMetric.CLOUD_COVER, CompareMetric.HUMIDITY -> value
    }

    /**
     * Without unit, except for symbols
     */
    fun value(metric: CompareMetric, value: Double): String {
        return convertedValue(metric, convert(metric, value), decimalsOf(metric))
    }

    fun measure(metric: CompareMetric, value: Double): String = withUnit(metric, value(metric, value))

    /**
     * Difference between the lowest and the highest model. It’s made from converted values, as some units don’t start
     * at 0, or are not linear.
     */
    fun spread(metric: CompareMetric, low: Double, high: Double): String {
        val spread = convert(metric, high) - convert(metric, low)
        return withUnit(metric, convertedValue(metric, spread, spreadDecimalsOf(metric)))
    }

    /**
     * From the lowest to the highest model, such as 0.2–1.5 mm. A single value when they are displayed the same way.
     */
    fun range(metric: CompareMetric, low: Double, high: Double): String {
        return withUnit(metric, joinRange(value(metric, low), value(metric, high)))
    }

    /**
     * Half of the spread, such as ±1.2°
     */
    fun uncertainty(metric: CompareMetric, envelope: Envelope): String {
        val spread = convert(metric, envelope.max) - convert(metric, envelope.min)
        return "±" + withUnit(metric, convertedValue(metric, spread / 2, spreadDecimalsOf(metric)))
    }

    /**
     * Average error, such as 1.2°
     */
    fun meanError(metric: CompareMetric, error: Double): String {
        // Some units don’t start at 0
        val converted = convert(metric, error) - convert(metric, 0.0)
        return withUnit(metric, convertedValue(metric, converted, decimals = 1))
    }

    /**
     * For chart axes, which are already in the unit chosen by the user
     */
    fun tick(metric: CompareMetric, convertedValue: Double, step: Double): String {
        val decimals = when {
            metric == CompareMetric.CLOUD_COVER || metric == CompareMetric.HUMIDITY -> 0
            step >= 1 && step % 1 == 0.0 -> 0
            step * 10 % 1 < 1e-6 -> 1
            else -> 2
        }
        return convertedValue(metric, convertedValue, decimals)
    }

    fun percent(value: Double): String = percentFormat.format(value / 100)

    /**
     * Null if it is already part of values
     */
    fun unitName(metric: CompareMetric): String? = when (metric) {
        CompareMetric.TEMPERATURE -> null
        CompareMetric.WIND -> speedUnitName
        CompareMetric.PRECIPITATION -> precipitationUnitName
        CompareMetric.CLOUD_COVER, CompareMetric.HUMIDITY -> null
    }

    fun time(time: Long): String = time.toDate().getFormattedTime(location, context, is12Hour)

    /**
     * As short as possible, for columns and axes
     */
    fun hour(time: Long): String {
        val date = time.toDate()
        return if (is12Hour) date.getHour(location, context) else date.getHourIn24Format(location)
    }

    fun weekday(time: Long, full: Boolean = false): String = time.toDate().getWeek(location, context, full)

    /**
     * @param dayOffset number of days after today
     */
    fun day(time: Long, dayOffset: Int, full: Boolean = false): String = when (dayOffset) {
        0 -> context.getString(R.string.daily_today)
        1 -> context.getString(R.string.daily_tomorrow)
        else -> weekday(time, full)
    }

    private fun withUnit(metric: CompareMetric, value: String): String {
        val unit = unitName(metric) ?: return value
        return context.getString(R.string.compare_value_with_unit, value, unit)
    }

    private fun convertedValue(metric: CompareMetric, value: Double, decimals: Int): String = when (metric) {
        CompareMetric.TEMPERATURE -> number(value, decimals) +
            if (temperatureUnit == TemperatureUnit.KELVIN) "" else "°"
        CompareMetric.WIND, CompareMetric.PRECIPITATION -> number(value, decimals)
        CompareMetric.CLOUD_COVER, CompareMetric.HUMIDITY -> percent(value)
    }

    private fun number(value: Double, decimals: Int): String {
        val format = numberFormats[decimals.coerceIn(0, numberFormats.lastIndex)]
        val text = format.format(value)
        // -0.3 is displayed as “-0”
        return if (value < 0 && text.none { it.isNonZeroDigit() }) {
            format.format(0)
        } else {
            text
        }
    }

    private fun decimalsOf(metric: CompareMetric): Int = when (metric) {
        CompareMetric.PRECIPITATION -> precipitationUnit.getPrecision(UnitWidth.SHORT)
        else -> 0
    }

    private fun spreadDecimalsOf(metric: CompareMetric): Int = when (metric) {
        CompareMetric.TEMPERATURE -> 1
        else -> decimalsOf(metric)
    }
}

/**
 * @param low formatted value, without unit
 * @param high formatted value, without unit
 */
internal fun joinRange(low: String, high: String): String = if (low == high) low else "$low–$high"

/**
 * Handles all Unicode decimal digits (e.g. Arabic-Indic, Persian, Bengali), unlike [Char.digitToInt] which throws on
 * non-ASCII digits.
 */
internal fun Char.isNonZeroDigit(): Boolean = isDigit() && Character.digit(this, 10) > 0

/**
 * Extracts a localized unit symbol from a formatted zero-value measurement, stripping Unicode digits, regular and
 * non-breaking spaces (such as U+00A0 / U+202F used by ICU), decimal/grouping punctuation, and BiDi isolates/marks.
 */
internal fun stripNumericParts(formatted: String): String = formatted.filterNot { ch ->
    ch.isDigit() ||
        ch.isWhitespace() ||
        Character.isSpaceChar(ch) ||
        ch == '.' ||
        ch == ',' ||
        ch == '\u066B' ||
        ch == '\u066C' ||
        ch == '\u200E' ||
        ch == '\u200F' ||
        ch in '\u2066'..'\u2069'
}.trim()

/**
 * What the user chose in settings
 */
internal data class CompareUnits(
    val temperature: TemperatureUnit,
    val speed: SpeedUnit,
    val precipitation: PrecipitationUnit,
    val is12Hour: Boolean,
) {
    constructor(context: Context, settings: SettingsManager) : this(
        temperature = settings.getTemperatureUnit(context),
        speed = settings.getSpeedUnit(context),
        precipitation = settings.getPrecipitationUnit(context),
        is12Hour = context.is12Hour
    )
}

/**
 * Settings are not observable, so units are read again on each recomposition
 */
@Composable
internal fun rememberCompareFormatter(location: Location): CompareFormatter {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val units = CompareUnits(context, SettingsManager.getInstance(context))
    return remember(context, configuration, location.formattedId, location.timeZone, units) {
        CompareFormatter(context, location, units)
    }
}
