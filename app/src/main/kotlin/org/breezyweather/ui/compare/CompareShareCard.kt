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

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.breezyweather.R
import org.breezyweather.common.extensions.currentLocale
import org.breezyweather.common.extensions.getUriCompat
import org.breezyweather.domain.compare.CompareInsights
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.ModelComparison
import org.breezyweather.domain.compare.OutdoorPreset
import org.breezyweather.domain.compare.RainAgreement
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.ui.compare.components.RAIN_OUTLOOK_HOURS
import org.breezyweather.ui.compare.components.findBestWindow
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * What the image to share is made of. Everything is already formatted, so that drawing it is only about layout.
 */
internal data class CompareShareCard(
    val appName: String,
    val subtitle: String,
    val place: String,
    val timestamp: String,
    val consensusTitle: String,
    /**
     * Consensus for the current hour, such as 21°
     */
    val temperature: String,
    /**
     * Null if there are less than two models
     */
    val confidence: Confidence?,
    /**
     * Such as “±1.2° · High agreement”
     */
    val agreement: String?,
    /**
     * Such as “4/5 see rain within 12 h”
     */
    val rain: String?,
    /**
     * Such as “Best cycling window · Today 14:00–18:00”
     */
    val window: String?,
    val chart: Chart,
    /**
     * Titles of [Row.high], [Row.low], [Row.rain] and [Row.wind]
     */
    val columns: List<String>,
    val rows: List<Row>,
    val footer: String,
) {
    /**
     * Temperature of each model for the next 24 hours, with rain models agree on
     */
    data class Chart(
        val title: String,
        val series: List<Series>,
        /**
         * In mm, for each hour
         */
        val rain: List<Double?>,
        /**
         * Lowest and highest temperatures of all models. Null if there is nothing to draw.
         */
        val min: Double?,
        val max: Double?,
        val minLabel: String,
        val maxLabel: String,
        /**
         * Index of the hour, with its label
         */
        val hours: List<Pair<Int, String>>,
    ) {
        /**
         * Number of points of each series
         */
        val size: Int
            get() = rain.size
    }

    data class Series(
        val color: Long,
        /**
         * In °C. Only their shape matters, which is the same in all units.
         */
        val temperatures: List<Double?>,
    )

    /**
     * What a model forecasts for the next 24 hours
     */
    data class Row(
        val name: String,
        val color: Long,
        val high: String,
        val low: String,
        /**
         * Total amount
         */
        val rain: String,
        /**
         * Strongest wind
         */
        val wind: String,
    )

    /**
     * Words and number formats, which depend on the language and on units chosen by the user
     */
    interface Texts {
        val appName: String
        val subtitle: String
        val consensusTitle: String
        val chartTitle: String
        val high: String
        val low: String
        val rain: String
        val wind: String
        val footer: String

        /**
         * @param value in °C
         */
        fun temperature(value: Double): String

        /**
         * @param value in mm
         */
        fun precipitation(value: Double): String

        /**
         * @param value in m/s
         */
        fun windSpeed(value: Double): String

        /**
         * Such as ±1.2°
         */
        fun uncertainty(temperature: Envelope): String
        fun agreement(confidence: Confidence): String
        fun rainOutlook(outlook: RainAgreement): String
        fun hour(time: Long): String
    }

    companion object {
        /**
         * Like the first chart of the screen
         */
        const val HOURS = 24
        const val HOUR_LABEL_INTERVAL = 6
        const val MISSING = "–"

        /**
         * @param models in display order. Those that are not in [comparison] are ignored.
         * @param window see [OutdoorPreset.formatWindow]
         */
        fun create(
            comparison: ModelComparison,
            models: List<CompareModel>,
            place: String,
            timestamp: String,
            window: String?,
            texts: Texts,
        ): CompareShareCard {
            val displayed = models.filter { it.id in comparison.samples }
            val now = comparison.consensus.firstOrNull()
            val temperature = now?.get(CompareMetric.TEMPERATURE)
            val confidence = now?.confidence
            // One more point than hours, as the curve ends at the beginning of the next hour
            val points = minOf(HOURS + 1, comparison.grid.size)
            val hours = minOf(HOURS, comparison.grid.size)

            val series = displayed.map { model ->
                Series(
                    color = model.darkColor,
                    temperatures = comparison.samples.getValue(model.id).take(points).map { it?.temperature }
                )
            }
            val temperatures = series.flatMap { it.temperatures }.filterNotNull()
            val min = temperatures.minOrNull()
            val max = temperatures.maxOrNull()

            return CompareShareCard(
                appName = texts.appName,
                subtitle = texts.subtitle,
                place = place,
                timestamp = timestamp,
                consensusTitle = texts.consensusTitle,
                temperature = temperature?.let { texts.temperature(it.median) } ?: MISSING,
                confidence = confidence,
                agreement = confidence?.let { level ->
                    listOfNotNull(
                        temperature?.takeIf { it.count >= 2 }?.let { texts.uncertainty(it) },
                        texts.agreement(level)
                    ).joinToString(" · ")
                },
                rain = CompareInsights.findRainOutlook(comparison, RAIN_OUTLOOK_HOURS)?.let { texts.rainOutlook(it) },
                window = window,
                chart = Chart(
                    title = texts.chartTitle,
                    series = series,
                    rain = comparison.consensus.take(points).map { it[CompareMetric.PRECIPITATION]?.median },
                    min = min,
                    max = max,
                    minLabel = min?.let { texts.temperature(it) }.orEmpty(),
                    maxLabel = max?.let { texts.temperature(it) }.orEmpty(),
                    hours = (0 until points step HOUR_LABEL_INTERVAL).map {
                        it to texts.hour(comparison.grid.timeAt(it))
                    }
                ),
                columns = listOf(texts.high, texts.low, texts.rain, texts.wind),
                rows = displayed.map { model ->
                    val samples = comparison.samples.getValue(model.id).take(hours).filterNotNull()
                    Row(
                        name = model.shortName,
                        color = model.darkColor,
                        high = samples.mapNotNull { it.temperature }.maxOrNull()?.let { texts.temperature(it) }
                            ?: MISSING,
                        low = samples.mapNotNull { it.temperature }.minOrNull()?.let { texts.temperature(it) }
                            ?: MISSING,
                        rain = samples.mapNotNull { it.precipitation }.takeIf { it.isNotEmpty() }
                            ?.let { texts.precipitation(it.sum()) }
                            ?: MISSING,
                        wind = samples.mapNotNull { it.windSpeed }.maxOrNull()?.let { texts.windSpeed(it) }
                            ?: MISSING
                    )
                },
                footer = texts.footer
            )
        }
    }
}

/**
 * Where each part of the image is, in pixels. The image is always [WIDTH] pixels wide, and as tall as needed.
 */
internal data class ShareCardLayout(
    val height: Int,
    val header: Box,
    val place: Box,
    val timestamp: Box,
    val headline: Box,
    /**
     * Null if there is no best window to display
     */
    val window: Box?,
    val chartTitle: Box,
    /**
     * Where curves are drawn. Labels of temperatures are on its left, and hours are below.
     */
    val plot: Box,
    val hours: Box,
    val tableHeader: Box,
    val rows: List<Box>,
    val footer: Box,
) {
    val width: Int
        get() = WIDTH

    /**
     * Everything is inside, including the border
     */
    val bounds: Box
        get() = Box(0f, 0f, WIDTH.toFloat(), height.toFloat())

    /**
     * Where the content is, between margins
     */
    val content: Box
        get() = Box(PADDING, PADDING, WIDTH - PADDING, height - PADDING)

    /**
     * From top to bottom
     */
    val sections: List<Box>
        get() = listOfNotNull(header, place, timestamp, headline, window, chartTitle, plot, hours, tableHeader) +
            rows + footer

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float
            get() = right - left
        val height: Float
            get() = bottom - top
        val centerY: Float
            get() = (top + bottom) / 2

        operator fun contains(other: Box): Boolean {
            return other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
        }
    }

    companion object {
        const val WIDTH = 1080
        const val PADDING = 72f

        /**
         * Distance between the edge of the image and the border
         */
        const val BORDER_INSET = 20f
        const val ROW_HEIGHT = 84f

        /**
         * Room for labels of temperatures
         */
        const val AXIS_WIDTH = 96f

        private const val HEADER_HEIGHT = 64f
        private const val PLACE_HEIGHT = 84f
        private const val TIMESTAMP_HEIGHT = 44f
        private const val HEADLINE_HEIGHT = 184f
        private const val WINDOW_HEIGHT = 72f
        private const val CHART_TITLE_HEIGHT = 40f
        private const val PLOT_HEIGHT = 320f
        private const val HOURS_HEIGHT = 44f
        private const val TABLE_HEADER_HEIGHT = 56f
        private const val FOOTER_HEIGHT = 36f

        private const val SMALL_GAP = 12f
        private const val GAP = 28f
        private const val LARGE_GAP = 48f

        fun of(rowCount: Int, hasWindow: Boolean): ShareCardLayout {
            val left = PADDING
            val right = WIDTH - PADDING
            var y = PADDING

            /**
             * @param gap space above
             */
            fun next(height: Float, gap: Float = 0f): Box {
                y += gap
                return Box(left, y, right, y + height).also { y += height }
            }

            val header = next(HEADER_HEIGHT)
            val place = next(PLACE_HEIGHT, LARGE_GAP)
            val timestamp = next(TIMESTAMP_HEIGHT, SMALL_GAP)
            val headline = next(HEADLINE_HEIGHT, LARGE_GAP)
            val window = if (hasWindow) next(WINDOW_HEIGHT, GAP) else null
            val chartTitle = next(CHART_TITLE_HEIGHT, LARGE_GAP)
            val plot = next(PLOT_HEIGHT, GAP).let { it.copy(left = it.left + AXIS_WIDTH) }
            val hours = next(HOURS_HEIGHT, SMALL_GAP).let { it.copy(left = it.left + AXIS_WIDTH) }
            val tableHeader = next(TABLE_HEADER_HEIGHT, LARGE_GAP)
            val rows = List(rowCount) { next(ROW_HEIGHT) }
            val footer = next(FOOTER_HEIGHT, LARGE_GAP)
            return ShareCardLayout(
                height = (y + PADDING).toInt(),
                header = header,
                place = place,
                timestamp = timestamp,
                headline = headline,
                window = window,
                chartTitle = chartTitle,
                plot = plot,
                hours = hours,
                tableHeader = tableHeader,
                rows = rows,
                footer = footer
            )
        }

        /**
         * Position of an hour in the chart: the first one on the left edge, the last one on the right edge
         *
         * @param count number of hours
         */
        fun xOf(index: Int, count: Int, plot: Box): Float {
            return if (count <= 1) plot.left else plot.left + plot.width * index / (count - 1)
        }

        /**
         * Position of a value in the chart: the lowest at the bottom, the highest at the top. When all values are the
         * same, the line is in the middle.
         */
        fun yOf(value: Double, min: Double, max: Double, plot: Box): Float {
            if (max <= min) return plot.centerY
            return (plot.bottom - (value - min) / (max - min) * plot.height).toFloat()
        }

        /**
         * Right edges of the four columns of values. Names of models take what remains on the left.
         */
        fun columnEnds(table: Box): List<Float> = COLUMN_ENDS.map { table.left + table.width * it }

        private val COLUMN_ENDS = listOf(0.50f, 0.64f, 0.83f, 1f)
    }
}

/**
 * Draws [CompareShareCard] for dark screens, whatever the theme of the app is: it’s meant to be seen elsewhere
 */
internal object ShareCardRenderer {

    const val BACKGROUND = 0xFF0B0D12.toInt()
    private const val BORDER = 0x24FFFFFF
    private const val DIVIDER = 0x16FFFFFF
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val MUTED = 0xFF98A1B3.toInt()
    private const val RAIN = 0xFF4C9BF0.toInt()
    private const val SUN = 0xFFF2B33D.toInt()

    private const val BORDER_RADIUS = 44f
    private const val LINE_WIDTH = 5f
    private const val DOT_RADIUS = 9f
    private const val PILL_HEIGHT = 60f
    private const val PILL_PADDING = 24f

    /**
     * Same colors as the screen with a dark theme
     */
    fun colorOf(confidence: Confidence?): Int = when (confidence) {
        Confidence.HIGH -> 0xFF3DBE6C.toInt()
        Confidence.MEDIUM -> 0xFFF2B33D.toInt()
        Confidence.LOW -> 0xFFFF7B72.toInt()
        null -> MUTED
    }

    fun render(card: CompareShareCard): Bitmap {
        val layout = ShareCardLayout.of(card.rows.size, hasWindow = card.window != null)
        val bitmap = createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        Painter(Canvas(bitmap), card, layout).draw()
        return bitmap
    }

    private class Painter(
        private val canvas: Canvas,
        private val card: CompareShareCard,
        private val layout: ShareCardLayout,
    ) {
        private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
        private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private val bold = Typeface.create("sans-serif", Typeface.BOLD)
        private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)

        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()
        private val locale = Locale.getDefault()

        fun draw() {
            canvas.drawColor(BACKGROUND)
            stroke.color = BORDER
            stroke.strokeWidth = 2f
            rect.set(
                ShareCardLayout.BORDER_INSET,
                ShareCardLayout.BORDER_INSET,
                layout.width - ShareCardLayout.BORDER_INSET,
                layout.height - ShareCardLayout.BORDER_INSET
            )
            canvas.drawRoundRect(rect, BORDER_RADIUS, BORDER_RADIUS, stroke)

            drawHeader()
            drawText(card.place, layout.place, size = 68f, typeface = bold)
            drawText(card.timestamp, layout.timestamp, size = 34f, color = MUTED)
            drawHeadline()
            layout.window?.let { box ->
                card.window?.let { drawPill(it, SUN, box.left, box.centerY, box.width) }
            }
            drawChart()
            drawTable()
            drawText(card.footer, layout.footer, size = 24f, color = MUTED, align = Paint.Align.CENTER)
        }

        private fun drawHeader() {
            val box = layout.header
            // Two halves of a sky that models don’t see the same way
            val radius = box.height / 2 - 4
            rect.set(box.left, box.centerY - radius, box.left + radius * 2, box.centerY + radius)
            fill.color = RAIN
            canvas.drawArc(rect, 135f, 180f, true, fill)
            fill.color = SUN
            canvas.drawArc(rect, 315f, 180f, true, fill)
            stroke.color = BACKGROUND
            stroke.strokeWidth = 6f
            canvas.withRotation(45f, rect.centerX(), rect.centerY()) {
                drawLine(rect.centerX(), rect.top - 4, rect.centerX(), rect.bottom + 4, stroke)
            }

            val nameLeft = box.left + radius * 2 + 20
            val nameWidth = drawText(card.appName, box.copy(left = nameLeft), size = 44f, typeface = bold)
            drawText(
                card.subtitle,
                box.copy(left = nameLeft + nameWidth + 32),
                size = 30f,
                color = MUTED,
                align = Paint.Align.RIGHT
            )
        }

        private fun drawHeadline() {
            val box = layout.headline
            val temperatureWidth = drawText(card.temperature, box, size = 168f, typeface = light)
            val left = box.left + temperatureWidth + 44
            val available = box.right - left
            drawText(
                card.consensusTitle.uppercase(locale),
                Box(left, box.top, box.right, box.top + 36),
                size = 26f,
                color = MUTED,
                typeface = medium,
                letterSpacing = 0.08f
            )
            val firstPill = box.top + 52 + PILL_HEIGHT / 2
            card.agreement?.let { drawPill(it, colorOf(card.confidence), left, firstPill, available) }
            card.rain?.let {
                val center = if (card.agreement != null) firstPill + PILL_HEIGHT + 12 else firstPill
                drawPill(it, RAIN, left, center, available)
            }
        }

        private fun drawChart() {
            val chart = card.chart
            val plot = layout.plot
            drawText(
                chart.title.uppercase(locale),
                layout.chartTitle,
                size = 26f,
                color = MUTED,
                typeface = medium,
                letterSpacing = 0.08f
            )

            // Top, middle and bottom
            stroke.color = DIVIDER
            stroke.strokeWidth = 2f
            for (step in 0..2) {
                val y = plot.top + plot.height * step / 2
                canvas.drawLine(plot.left, y, plot.right, y, stroke)
            }
            val axis = Box(layout.chartTitle.left, 0f, plot.left - 20, 0f)
            drawText(
                chart.maxLabel,
                axis.copy(top = plot.top - 4, bottom = plot.top + 36),
                size = 28f,
                color = MUTED,
                align = Paint.Align.RIGHT
            )
            drawText(
                chart.minLabel,
                axis.copy(top = plot.bottom - 36, bottom = plot.bottom + 4),
                size = 28f,
                color = MUTED,
                align = Paint.Align.RIGHT
            )
            chart.hours.forEachIndexed { position, (index, label) ->
                val x = ShareCardLayout.xOf(index, chart.size, plot)
                // Labels of both ends stay inside
                val align = when {
                    position == 0 -> Paint.Align.LEFT
                    index == chart.size - 1 -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                val box = when (align) {
                    Paint.Align.LEFT -> layout.hours.copy(left = x)
                    Paint.Align.RIGHT -> layout.hours.copy(right = x)
                    else -> layout.hours.copy(left = x - 120, right = x + 120)
                }
                drawText(label, box, size = 26f, color = MUTED, align = align)
            }

            drawRain(chart, plot)
            val min = chart.min ?: return
            val max = chart.max ?: return
            // Curves don’t touch the edges, nor rain at the bottom
            val inner = plot.copy(top = plot.top + 20, bottom = plot.bottom - 20)
            stroke.strokeWidth = LINE_WIDTH
            chart.series.forEach { series ->
                stroke.color = series.color.toInt()
                canvas.drawPath(curveOf(series.temperatures, min, max, inner), stroke)
            }
        }

        private fun drawRain(chart: CompareShareCard.Chart, plot: Box) {
            val peak = chart.rain.filterNotNull().maxOrNull() ?: return
            val barWidth = plot.width / maxOf(chart.size - 1, 1)
            fill.color = RAIN
            fill.alpha = 96
            // Each bar is the hour that starts at this point, so there is none for the last one
            chart.rain.dropLast(1).forEachIndexed { index, amount ->
                val fraction = ChartMath.rainBarFraction(amount ?: return@forEachIndexed, peak)
                if (fraction <= 0f) return@forEachIndexed
                val x = ShareCardLayout.xOf(index, chart.size, plot)
                // Rain never hides more than the lower half of the chart
                rect.set(x + 3, plot.bottom - plot.height / 2 * fraction, x + barWidth - 3, plot.bottom)
                canvas.drawRoundRect(rect, 6f, 6f, fill)
            }
            fill.alpha = 255
        }

        /**
         * Same smooth curves as the chart of the screen, interrupted where a model has nothing
         */
        private fun curveOf(values: List<Double?>, min: Double, max: Double, plot: Box): Path {
            val path = Path()
            val slopes = ChartMath.slopes(values)

            fun x(index: Float) = plot.left + plot.width * index / maxOf(values.size - 1, 1)
            fun y(value: Double) = ShareCardLayout.yOf(value, min, max, plot)

            ChartMath.segments(values).forEach { segment ->
                val first = values[segment.first]!!
                path.moveTo(x(segment.first.toFloat()), y(first))
                if (segment.first == segment.last) {
                    // A single hour would be invisible
                    path.lineTo(x(segment.first.toFloat()) + 1, y(first))
                }
                for (index in segment.first until segment.last) {
                    val from = values[index]!!
                    val to = values[index + 1]!!
                    path.cubicTo(
                        x(index + 1 / 3f),
                        y(from + slopes[index] / 3),
                        x(index + 2 / 3f),
                        y(to - slopes[index + 1] / 3),
                        x(index + 1f),
                        y(to)
                    )
                }
            }
            return path
        }

        private fun drawTable() {
            val header = layout.tableHeader
            val ends = ShareCardLayout.columnEnds(header)
            card.columns.forEachIndexed { index, title ->
                drawText(
                    title.uppercase(locale),
                    header.copy(left = if (index == 0) header.left else ends[index - 1] + 16, right = ends[index]),
                    size = 24f,
                    color = MUTED,
                    typeface = medium,
                    align = Paint.Align.RIGHT,
                    letterSpacing = 0.08f
                )
            }
            card.rows.forEachIndexed { index, row ->
                val box = layout.rows[index]
                stroke.color = DIVIDER
                stroke.strokeWidth = 2f
                canvas.drawLine(box.left, box.top, box.right, box.top, stroke)

                fill.color = row.color.toInt()
                canvas.drawCircle(box.left + DOT_RADIUS, box.centerY, DOT_RADIUS, fill)
                val values = listOf(row.high, row.low, row.rain, row.wind)
                // Names take what values of the first column leave
                text.typeface = regular
                text.textSize = 32f
                val nameEnd = ends[0] - text.measureText(values[0]) - 24
                drawText(row.name, box.copy(left = box.left + DOT_RADIUS * 2 + 20, right = nameEnd), 34f, medium)
                values.forEachIndexed { column, value ->
                    drawText(
                        value,
                        box.copy(left = if (column == 0) nameEnd else ends[column - 1] + 16, right = ends[column]),
                        size = 32f,
                        align = Paint.Align.RIGHT
                    )
                }
            }
        }

        /**
         * @param centerY middle of the pill
         * @param maxWidth the text is shortened if there is not enough room
         */
        private fun drawPill(label: String, color: Int, left: Float, centerY: Float, maxWidth: Float) {
            val dotSpace = DOT_RADIUS * 2 + 14
            val available = maxWidth - PILL_PADDING * 2 - dotSpace
            if (available <= 0f) return
            text.typeface = medium
            text.textSize = 30f
            text.letterSpacing = 0f
            val shortened = TextUtils.ellipsize(
                label,
                text,
                available,
                TextUtils.TruncateAt.END
            ).toString()
            rect.set(
                left,
                centerY - PILL_HEIGHT / 2,
                minOf(left + maxWidth, left + PILL_PADDING * 2 + dotSpace + text.measureText(shortened)),
                centerY + PILL_HEIGHT / 2
            )
            fill.color = color
            fill.alpha = 40
            canvas.drawRoundRect(rect, PILL_HEIGHT / 2, PILL_HEIGHT / 2, fill)
            stroke.color = color
            stroke.alpha = 96
            stroke.strokeWidth = 2f
            canvas.drawRoundRect(rect, PILL_HEIGHT / 2, PILL_HEIGHT / 2, stroke)
            stroke.alpha = 255
            fill.alpha = 255
            canvas.drawCircle(left + PILL_PADDING + DOT_RADIUS, centerY, DOT_RADIUS, fill)
            drawText(
                shortened,
                Box(left + PILL_PADDING + dotSpace, rect.top, rect.right, rect.bottom),
                size = 30f,
                typeface = medium
            )
        }

        /**
         * Draws a single line in the middle of [box], shortened if it’s too long
         *
         * @param align side of [box] the text is on
         * @return width of what was drawn
         */
        private fun drawText(
            value: String,
            box: Box,
            size: Float,
            typeface: Typeface = regular,
            color: Int = TEXT,
            align: Paint.Align = Paint.Align.LEFT,
            letterSpacing: Float = 0f,
        ): Float {
            if (value.isEmpty() || box.width <= 0f) return 0f
            text.typeface = typeface
            text.textSize = size
            text.color = color
            text.letterSpacing = letterSpacing
            text.textAlign = Paint.Align.LEFT
            val shortened = TextUtils.ellipsize(value, text, box.width, TextUtils.TruncateAt.END).toString()
            val width = text.measureText(shortened)
            val x = when (align) {
                Paint.Align.RIGHT -> box.right - width
                Paint.Align.CENTER -> box.left + (box.width - width) / 2
                else -> box.left
            }
            val metrics = text.fontMetrics
            canvas.drawText(shortened, x, box.centerY - (metrics.ascent + metrics.descent) / 2, text)
            return width
        }
    }
}

private typealias Box = ShareCardLayout.Box

/**
 * Texts of the app, with units chosen by the user
 */
private class AndroidShareCardTexts(
    private val context: Context,
    private val formatter: CompareFormatter,
) : CompareShareCard.Texts {
    override val appName: String = context.getString(R.string.app_name)
    override val subtitle: String = context.getString(R.string.compare_title)
    override val consensusTitle: String = context.getString(R.string.compare_consensus)

    override val chartTitle: String = context.getString(R.string.compare_share_next_hours, CompareShareCard.HOURS)
    override val high: String = context.getString(R.string.compare_share_high)
    override val low: String = context.getString(R.string.compare_share_low)
    override val rain: String = context.getString(R.string.compare_metric_rain)
    override val wind: String = context.getString(R.string.compare_metric_wind)
    override val footer: String = context.getString(R.string.compare_attribution)

    override fun temperature(value: Double) = formatter.value(CompareMetric.TEMPERATURE, value)
    override fun precipitation(value: Double) = formatter.measure(CompareMetric.PRECIPITATION, value)
    override fun windSpeed(value: Double) = formatter.measure(CompareMetric.WIND, value)
    override fun uncertainty(temperature: Envelope) = formatter.uncertainty(CompareMetric.TEMPERATURE, temperature)
    override fun agreement(confidence: Confidence) = context.getString(confidence.nameId)
    override fun rainOutlook(outlook: RainAgreement): String = if (outlook.rainyModels == 0) {
        context.getString(R.string.compare_rain_none, RAIN_OUTLOOK_HOURS)
    } else {
        context.getString(
            R.string.compare_rain_agreement,
            "${outlook.rainyModels}/${outlook.totalModels}",
            RAIN_OUTLOOK_HOURS
        )
    }

    override fun hour(time: Long) = formatter.hour(time)
}

/**
 * Makes an image of the comparison, and gives it to another app
 */
internal object CompareShare {

    const val FILE_NAME = "skysplit-compare.png"
    const val MIME_TYPE = "image/png"

    /**
     * Folder for what is shared, inside a folder that other apps can be given access to
     */
    const val DIRECTORY = "shared"

    /**
     * Folder of the internal cache that is declared in provider_paths.xml
     */
    private const val INTERNAL_ROOT = "updates"

    enum class Result {
        SHARED,

        /**
         * There is nothing to draw
         */
        NO_DATA,

        /**
         * The image could not be written
         */
        FAILED,
        NO_APP,
    }

    /**
     * The file provider of the app only gives access to the external cache, and to the folder of updates in the
     * internal one: anything else would crash.
     */
    fun fileIn(externalCacheDir: File?, cacheDir: File): File {
        val root = externalCacheDir ?: File(cacheDir, INTERNAL_ROOT)
        return File(File(root, DIRECTORY), FILE_NAME)
    }

    fun createCard(context: Context, data: CompareData, preset: OutdoorPreset, now: Long): CompareShareCard {
        val location = data.location
        val formatter = CompareFormatter(context, location, CompareUnits(context, SettingsManager.getInstance(context)))
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM, context.currentLocale)
            .apply { timeZone = location.timeZone }
            .format(Date(now))
        // Other activities are not translated yet
        val windowTitle = if (preset == OutdoorPreset.GENERAL) {
            context.getString(R.string.compare_best_window)
        } else {
            preset.windowTitle
        }
        return CompareShareCard.create(
            comparison = data.comparison,
            models = data.displayedModels,
            place = location.getPlace(context),
            timestamp = "$date · ${formatter.time(now)}",
            window = data.findBestWindow(preset)?.let {
                preset.formatWindow(
                    day = formatter.day(it.start, data.dayOffsetAt(it.start)),
                    start = formatter.time(it.start),
                    end = formatter.time(it.end),
                    title = windowTitle
                )
            },
            texts = AndroidShareCardTexts(context, formatter)
        )
    }

    /**
     * @param context of an activity, for the list of apps to be displayed above it
     */
    suspend fun share(context: Context, data: CompareData, preset: OutdoorPreset): Result {
        if (data.isEmpty) return Result.NO_DATA
        val file = try {
            withContext(Dispatchers.Default) {
                val card = createCard(context, data, preset, System.currentTimeMillis())
                val bitmap = ShareCardRenderer.render(card)
                try {
                    write(bitmap, fileIn(context.externalCacheDir, context.cacheDir))
                } finally {
                    bitmap.recycle()
                }
            }
        } catch (e: IOException) {
            e.printStackTrace()
            return Result.FAILED
        } catch (e: OutOfMemoryError) {
            e.printStackTrace()
            return Result.FAILED
        }

        return try {
            val uri = file.getUriCompat(context)
            val title = "${data.location.getPlace(context)} · ${context.getString(R.string.app_name)}"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = MIME_TYPE
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TITLE, title)
                // For the preview of the image, and for the permission to be given to the app that is chosen
                clipData = ClipData.newUri(context.contentResolver, title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, context.getString(R.string.action_share)).apply {
                clipData = intent.clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            Result.SHARED
        } catch (e: ActivityNotFoundException) {
            Result.NO_APP
        } catch (e: IllegalArgumentException) {
            // The file provider doesn’t know this folder
            e.printStackTrace()
            Result.FAILED
        }
    }

    @Throws(IOException::class)
    private fun write(bitmap: Bitmap, file: File): File {
        val directory = file.parentFile ?: throw IOException("No folder for $file")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Can’t create $directory")
        file.outputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Can’t write $file")
        }
        return file
    }
}
