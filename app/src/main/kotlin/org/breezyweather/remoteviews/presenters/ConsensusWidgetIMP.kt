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

package org.breezyweather.remoteviews.presenters

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import org.breezyweather.BuildConfig
import org.breezyweather.R
import org.breezyweather.background.receiver.widget.SkysplitConsensusWidgetProvider
import org.breezyweather.common.utils.helpers.IntentHelper
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.ConsensusCalculator
import org.breezyweather.domain.compare.ConsensusSummary
import org.breezyweather.domain.compare.Envelope
import org.breezyweather.domain.compare.OutdoorWindow
import org.breezyweather.domain.compare.PeakDivergence
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.remoteviews.Widgets
import org.breezyweather.remoteviews.common.WidgetSizeUtils
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareUnits
import org.breezyweather.ui.compare.components.RAIN_OUTLOOK_HOURS
import org.breezyweather.ui.compare.nameId

/**
 * What models agree on, always on a black card
 */
object ConsensusWidgetIMP {
    private val pillIds = intArrayOf(
        R.id.widget_consensus_model1,
        R.id.widget_consensus_model2,
        R.id.widget_consensus_model3,
        R.id.widget_consensus_model4
    )

    private const val ACTION_INSIGHT = "${BuildConfig.APPLICATION_ID}.CONSENSUS_WIDGET_INSIGHT"

    /**
     * Same blue as in widget_consensus_pill_rain
     */
    @ColorInt
    private const val RAIN_COLOR = 0xFF6CB4FF.toInt()

    private const val DOT = "●"
    private const val DOT_SIZE = 0.7f

    fun isInUse(context: Context): Boolean = getWidgetIds(context).isNotEmpty()

    private fun getWidgetIds(context: Context): IntArray = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, SkysplitConsensusWidgetProvider::class.java))

    /**
     * Can be called at any time, does nothing if there is no widget
     */
    fun requestUpdate(context: Context) {
        val widgetIds = getWidgetIds(context)
        if (widgetIds.isEmpty()) return
        context.sendBroadcast(
            Intent(context, SkysplitConsensusWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds)
            }
        )
    }

    /**
     * @param data null if there is no location
     * @param isRefreshing shows a progress indicator until the next call
     */
    internal fun updateWidgetView(context: Context, data: CompareData?, isRefreshing: Boolean = false) {
        val widgetIds = getWidgetIds(context)
        if (widgetIds.isEmpty()) return

        val appWidgetManager = AppWidgetManager.getInstance(context)
        val summary = data?.let { ConsensusSummary.create(it.comparison, RAIN_OUTLOOK_HOURS, it.bestWindow) }
        val texts = ResourceTexts(
            context = context,
            data = data,
            formatter = data?.let {
                CompareFormatter(context, it.location, CompareUnits(context, SettingsManager.getInstance(context)))
            }
        )
        val place = data?.location?.getPlace(context)
        val now = System.currentTimeMillis()
        val fontScale = context.resources.configuration.fontScale
        widgetIds.forEach { widgetId ->
            appWidgetManager.updateAppWidget(
                widgetId,
                // One layout for each size the launcher may give to the widget, such as when a foldable is unfolded
                WidgetSizeUtils.initializeRemoteViews(appWidgetManager, widgetId) { size ->
                    buildRemoteViews(
                        context = context,
                        data = data,
                        content = ConsensusWidgetContent.create(
                            place = place,
                            summary = summary,
                            models = data?.models.orEmpty(),
                            lastUpdate = data?.lastUpdate,
                            now = now,
                            widthDp = size.widthDp,
                            heightDp = size.heightDp,
                            fontScale = fontScale,
                            isRefreshing = isRefreshing,
                            texts = texts
                        )
                    )
                }
            )
        }
    }

    private fun buildRemoteViews(context: Context, data: CompareData?, content: ConsensusWidgetContent): RemoteViews {
        val isCompact = content.bucket == ConsensusWidgetBucket.COMPACT
        val views = RemoteViews(
            context.packageName,
            if (isCompact) R.layout.widget_consensus else R.layout.widget_consensus_expanded
        )
        // The button can’t be clicked while it’s hidden
        views.setViewVisibility(
            R.id.widget_consensus_refresh,
            if (content.isRefreshing) View.INVISIBLE else View.VISIBLE
        )
        views.setViewVisibility(R.id.widget_consensus_progress, if (content.isRefreshing) View.VISIBLE else View.GONE)
        views.setOnClickPendingIntent(android.R.id.background, getCompareIntent(context, data))
        views.setOnClickPendingIntent(R.id.widget_consensus_refresh, getRefreshIntent(context))

        views.setTextViewText(R.id.widget_consensus_temperature, content.temperature)
        views.setTextViewTextSize(
            R.id.widget_consensus_temperature,
            TypedValue.COMPLEX_UNIT_DIP,
            content.temperatureSizeDp
        )
        views.setTextViewText(R.id.widget_consensus_location, content.location)

        val spread = content.spread
        views.setViewVisibility(R.id.widget_consensus_spread, if (spread != null) View.VISIBLE else View.GONE)
        if (spread != null) {
            views.setTextViewText(R.id.widget_consensus_spread, spread.text)
            views.setTextColor(
                R.id.widget_consensus_spread,
                ContextCompat.getColor(context, spread.confidence.widgetColorId)
            )
            views.setBackgroundResource(R.id.widget_consensus_spread, spread.confidence.widgetPillId)
        }

        views.setTextViewText(R.id.widget_consensus_rain, content.rain)
        views.setTextColor(
            R.id.widget_consensus_rain,
            if (content.isRainExpected) RAIN_COLOR else ContextCompat.getColor(context, R.color.widget_consensus_text)
        )
        views.setBackgroundResource(
            R.id.widget_consensus_rain,
            if (content.isRainExpected) R.drawable.widget_consensus_pill_rain else R.drawable.widget_consensus_pill
        )

        if (!isCompact) {
            bindModels(context, views, content)
            bindFooter(context, views, data, content.footer)
        }
        return views
    }

    private fun bindModels(context: Context, views: RemoteViews, content: ConsensusWidgetContent) {
        views.setViewVisibility(
            R.id.widget_consensus_models,
            if (content.models.isEmpty()) View.GONE else View.VISIBLE
        )
        val nameColor = ContextCompat.getColor(context, R.color.widget_consensus_text_secondary)
        val valueColor = ContextCompat.getColor(context, R.color.widget_consensus_text)
        pillIds.forEachIndexed { index, viewId ->
            val pill = content.models.getOrNull(index)
            views.setViewVisibility(viewId, if (pill != null) View.VISIBLE else View.GONE)
            if (pill != null) views.setTextViewText(viewId, getPillText(pill, nameColor, valueColor))
        }
        views.setViewVisibility(R.id.widget_consensus_more, if (content.hiddenModels > 0) View.VISIBLE else View.GONE)
        views.setTextViewText(R.id.widget_consensus_more, "+${content.hiddenModels}")
    }

    private fun bindFooter(
        context: Context,
        views: RemoteViews,
        data: CompareData?,
        footer: ConsensusWidgetContent.Footer?,
    ) {
        // Without it, what remains is centered
        val visibility = if (footer != null) View.VISIBLE else View.GONE
        views.setViewVisibility(R.id.widget_consensus_footer, visibility)
        views.setViewVisibility(R.id.widget_consensus_space_top, visibility)
        views.setViewVisibility(R.id.widget_consensus_space_bottom, visibility)
        if (footer == null) return

        views.setTextViewText(R.id.widget_consensus_insight_title, footer.title)
        views.setTextColor(
            R.id.widget_consensus_insight_title,
            ContextCompat.getColor(context, footer.tone.colorId)
        )
        views.setTextViewText(R.id.widget_consensus_insight, footer.text)
        views.setViewVisibility(R.id.widget_consensus_updated, if (footer.status != null) View.VISIBLE else View.GONE)
        views.setTextViewText(R.id.widget_consensus_updated, footer.status.orEmpty())
        views.setTextColor(
            R.id.widget_consensus_updated,
            ContextCompat.getColor(
                context,
                if (footer.isStale) R.color.widget_consensus_medium else R.color.widget_consensus_text_secondary
            )
        )
        views.setOnClickPendingIntent(R.id.widget_consensus_footer, getCompareIntent(context, data, footer.focusTime))
    }

    private fun RemoteViews.setBackgroundResource(viewId: Int, @DrawableRes drawableId: Int) {
        setInt(viewId, "setBackgroundResource", drawableId)
    }

    /**
     * The name can be read whatever the color of the model, which is only a hint
     */
    private fun getPillText(
        pill: ConsensusWidgetContent.Pill,
        @ColorInt nameColor: Int,
        @ColorInt valueColor: Int,
    ): CharSequence {
        return SpannableStringBuilder()
            .append(DOT, ForegroundColorSpan(pill.color), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            .apply { setSpan(RelativeSizeSpan(DOT_SIZE), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            .append(" ")
            .append(pill.name, ForegroundColorSpan(nameColor), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            .append(" ")
            .append(pill.value, ForegroundColorSpan(valueColor), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private val Confidence.widgetNameId: Int
        get() = when (this) {
            Confidence.HIGH -> R.string.widget_consensus_agreement_high
            Confidence.MEDIUM -> R.string.widget_consensus_agreement_medium
            Confidence.LOW -> R.string.widget_consensus_agreement_low
        }

    private val Confidence.widgetColorId: Int
        get() = when (this) {
            Confidence.HIGH -> R.color.widget_consensus_high
            Confidence.MEDIUM -> R.color.widget_consensus_medium
            Confidence.LOW -> R.color.widget_consensus_low
        }

    private val Confidence.widgetPillId: Int
        @DrawableRes
        get() = when (this) {
            Confidence.HIGH -> R.drawable.widget_consensus_pill_high
            Confidence.MEDIUM -> R.drawable.widget_consensus_pill_medium
            Confidence.LOW -> R.drawable.widget_consensus_pill_low
        }

    private val ConsensusWidgetContent.Tone.colorId: Int
        get() = when (this) {
            ConsensusWidgetContent.Tone.NEUTRAL -> R.color.widget_consensus_text_secondary
            ConsensusWidgetContent.Tone.GOOD -> R.color.widget_consensus_high
            ConsensusWidgetContent.Tone.NOTABLE -> R.color.widget_consensus_medium
            ConsensusWidgetContent.Tone.SPLIT -> R.color.widget_consensus_low
        }

    /**
     * @param focusTime what to show in the comparison, when the insight is clicked
     */
    private fun getCompareIntent(context: Context, data: CompareData?, focusTime: Long? = null): PendingIntent {
        return PendingIntent.getActivity(
            context,
            Widgets.CONSENSUS_PENDING_INTENT_CODE_COMPARE,
            // There is nothing to compare without a location
            if (data != null) {
                IntentHelper.buildCompareActivityIntent(
                    context = context,
                    formattedId = data.location.formattedId,
                    focusTime = focusTime,
                    focusMetric = focusTime?.let { CompareMetric.TEMPERATURE }
                )
                    // Extras are not enough for Android to tell both intents apart
                    .setAction(focusTime?.let { ACTION_INSIGHT })
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } else {
                IntentHelper.buildMainActivityIntent(null).setPackage(context.packageName)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun getRefreshIntent(context: Context): PendingIntent {
        return PendingIntent.getBroadcast(
            context,
            Widgets.CONSENSUS_PENDING_INTENT_CODE_REFRESH,
            Intent(context, SkysplitConsensusWidgetProvider::class.java)
                .setAction(SkysplitConsensusWidgetProvider.ACTION_REFRESH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Texts of the app, with units chosen by the user
     *
     * @param formatter null if there is no location, in which case there is nothing to format
     */
    private class ResourceTexts(
        private val context: Context,
        private val data: CompareData?,
        private val formatter: CompareFormatter?,
    ) : ConsensusWidgetTexts {
        private val values: CompareFormatter
            get() = checkNotNull(formatter) { "There is no forecast without a location" }

        override val title: String = context.getString(R.string.compare_card_title)
        override val tapToCompare: String = context.getString(R.string.widget_consensus_empty)
        override val noData: String = context.getString(R.string.compare_no_data)
        override val updating: String = context.getString(R.string.compare_loading)
        override val biggestSplit: String = context.getString(R.string.compare_biggest_split)
        override val bestWindow: String = context.getString(R.string.compare_best_window)
        override val modelsAgree: String = context.getString(R.string.compare_biggest_split_none)
        override val needsTwoModels: String = context.getString(R.string.compare_needs_two_models)

        override fun temperature(celsius: Double): String = values.value(CompareMetric.TEMPERATURE, celsius)

        override fun uncertainty(temperature: Envelope): String {
            return values.uncertainty(CompareMetric.TEMPERATURE, temperature)
        }

        override fun confidence(confidence: Confidence): String = context.getString(confidence.widgetNameId)

        override fun dry(models: Int, totalModels: Int): String {
            return context.getString(R.string.widget_consensus_dry, "$models/$totalModels", RAIN_OUTLOOK_HOURS)
        }

        override fun rain(models: Int, totalModels: Int, time: Long): String {
            return context.getString(R.string.widget_consensus_rain, "$models/$totalModels", values.time(time))
        }

        override fun time(time: Long): String = values.time(time)

        override fun updatedAt(time: Long): String {
            return context.getString(R.string.compare_updated_at, values.time(time))
        }

        override fun split(divergence: PeakDivergence, highestName: String, lowestName: String): String {
            return context.getString(
                R.string.compare_biggest_split_description,
                context.getString(
                    R.string.compare_day_and_time,
                    values.weekday(divergence.time),
                    values.time(divergence.time)
                ),
                highestName,
                values.measure(divergence.metric, divergence.highestValue),
                lowestName,
                values.measure(divergence.metric, divergence.lowestValue)
            )
        }

        override fun window(window: OutdoorWindow): String {
            return context.getString(
                R.string.compare_best_window_description,
                values.day(window.start, data?.dayOffsetAt(window.start) ?: 0),
                values.time(window.start),
                values.time(window.end),
                context.getString(window.confidence.nameId)
            )
        }
    }
}

/**
 * How much the widget displays, which depends on its height
 */
internal enum class ConsensusWidgetBucket {
    /**
     * A single row, such as 4×1: location, consensus, spread and rain
     */
    COMPACT,

    /**
     * Also displays models, when a row is tall or when two rows are short, such as in landscape
     */
    STANDARD,

    /**
     * Two rows or more, such as 4×2: also displays an insight and when forecasts were updated
     */
    EXPANDED,
    ;

    companion object {
        // In dp
        private const val STANDARD_MIN_HEIGHT = 96f
        private const val EXPANDED_MIN_HEIGHT = 150f

        /**
         * Height of texts that are added, which is the only thing that grows with the font size
         */
        private const val STANDARD_TEXT_HEIGHT = 30f
        private const val EXPANDED_TEXT_HEIGHT = 60f

        /**
         * @param fontScale 1 unless the user chose a larger or a smaller font
         */
        fun of(heightDp: Float, fontScale: Float = 1f): ConsensusWidgetBucket {
            val largerFont = (fontScale - 1f).coerceAtLeast(0f)
            return when {
                heightDp >= EXPANDED_MIN_HEIGHT + EXPANDED_TEXT_HEIGHT * largerFont -> EXPANDED
                heightDp >= STANDARD_MIN_HEIGHT + STANDARD_TEXT_HEIGHT * largerFont -> STANDARD
                else -> COMPACT
            }
        }
    }
}

/**
 * Texts of the widget. They come from resources and depend on units chosen by the user, which this file doesn’t need to
 * know to decide what to display.
 */
internal interface ConsensusWidgetTexts {
    /**
     * Instead of the location, when there is none
     */
    val title: String
    val tapToCompare: String
    val noData: String
    val updating: String
    val biggestSplit: String
    val bestWindow: String
    val modelsAgree: String
    val needsTwoModels: String

    fun temperature(celsius: Double): String

    /**
     * Such as ±0.9°
     */
    fun uncertainty(temperature: Envelope): String
    fun confidence(confidence: Confidence): String
    fun dry(models: Int, totalModels: Int): String
    fun rain(models: Int, totalModels: Int, time: Long): String
    fun time(time: Long): String
    fun updatedAt(time: Long): String
    fun split(divergence: PeakDivergence, highestName: String, lowestName: String): String
    fun window(window: OutdoorWindow): String
}

/**
 * Everything the widget displays for a given size. No text is ever empty: there is always something to say, even
 * without a location, without forecasts or without network.
 */
internal data class ConsensusWidgetContent(
    val bucket: ConsensusWidgetBucket,
    /**
     * Followed by the time of the update when forecasts are old and when there is no [footer] to tell it
     */
    val location: String,
    val temperature: String,
    val temperatureSizeDp: Float,
    /**
     * Null if there are less than two models
     */
    val spread: Spread?,
    /**
     * What to expect, or why there is nothing to display
     */
    val rain: String,
    val isRainExpected: Boolean,
    /**
     * Only the ones that are not truncated
     */
    val models: List<Pill>,
    /**
     * Number of models for which there is no room
     */
    val hiddenModels: Int,
    val footer: Footer?,
    val isRefreshing: Boolean,
) {
    /**
     * Such as “±0.9° · High”
     */
    data class Spread(val text: String, val confidence: Confidence)

    data class Pill(val name: String, val value: String, @ColorInt val color: Int)

    /**
     * @param title what the insight is about
     * @param status when forecasts were updated, or that they are being updated. Null if nobody knows.
     * @param isStale whether forecasts are old enough for the user to be warned
     * @param focusTime what the insight is about, to show it in the comparison
     */
    data class Footer(
        val title: String,
        val tone: Tone,
        val text: String,
        val status: String?,
        val isStale: Boolean,
        val focusTime: Long?,
    )

    enum class Tone {
        NEUTRAL,
        GOOD,
        NOTABLE,
        SPLIT,
    }

    companion object {
        /**
         * Beyond that, tell the user when forecasts were updated
         */
        const val MAX_FRESH_AGE = 2 * 3_600_000L

        const val NO_VALUE = "–"
        const val MAX_MODELS = 4

        // In dp
        private const val TEMPERATURE_SIZE = 38f
        private const val LARGE_TEMPERATURE_SIZE = 48f
        private const val LARGE_TEMPERATURE_MIN_HEIGHT = 180f
        private const val HORIZONTAL_PADDING = 32f

        /**
         * Padding and margin of a pill. The last one doesn’t need its margin.
         */
        private const val PILL_CHROME = 22f
        private const val PILL_MARGIN = 6f

        /**
         * Average width of a character in a pill. It’s a bit more than what it is for most names, as truncated models
         * are worse than hidden ones.
         */
        private const val PILL_CHARACTER_WIDTH = 5.8f

        /**
         * A dot and two spaces
         */
        private const val PILL_EXTRA_CHARACTERS = 3

        /**
         * Such as +2
         */
        private const val MORE_CHARACTERS = 2

        /**
         * @param place null if there is no location
         * @param summary null if there is no location
         * @param models to get names and colors of models of the summary
         * @param lastUpdate when the oldest forecast was fetched, null if there is none
         * @param fontScale 1 unless the user chose a larger or a smaller font
         */
        fun create(
            place: String?,
            summary: ConsensusSummary?,
            models: List<CompareModel>,
            lastUpdate: Long?,
            now: Long,
            widthDp: Float,
            heightDp: Float,
            fontScale: Float = 1f,
            isRefreshing: Boolean = false,
            texts: ConsensusWidgetTexts,
        ): ConsensusWidgetContent {
            val bucket = ConsensusWidgetBucket.of(heightDp, fontScale)
            val isStale = isStale(lastUpdate, now)
            val footer = if (bucket == ConsensusWidgetBucket.EXPANDED && summary != null && summary.modelCount > 0) {
                createFooter(summary, models, lastUpdate, isStale, isRefreshing, texts)
            } else {
                null
            }

            val temperature = summary?.temperature
            val pills = if (bucket == ConsensusWidgetBucket.COMPACT) {
                emptyList()
            } else {
                summary?.modelTemperatures.orEmpty().mapNotNull { (modelId, value) ->
                    models.firstOrNull { it.id == modelId }?.let {
                        // The card is always dark
                        Pill(it.shortName, texts.temperature(value), it.darkColor.toInt())
                    }
                }
            }
            val pillCount = fitPills(
                lengths = pills.map { it.name.length + it.value.length },
                availableWidthDp = widthDp - HORIZONTAL_PADDING,
                fontScale = fontScale
            )
            return ConsensusWidgetContent(
                bucket = bucket,
                location = listOfNotNull(
                    place ?: texts.title,
                    lastUpdate?.takeIf { isStale && footer == null }?.let { texts.time(it) }
                ).joinToString(" · "),
                temperature = temperature?.let { texts.temperature(it.median) } ?: NO_VALUE,
                temperatureSizeDp = if (heightDp >= LARGE_TEMPERATURE_MIN_HEIGHT && footer != null) {
                    LARGE_TEMPERATURE_SIZE
                } else {
                    TEMPERATURE_SIZE
                },
                spread = summary?.confidence?.takeIf { temperature != null }?.let { confidence ->
                    Spread(
                        text = listOfNotNull(
                            temperature?.takeIf { it.count >= 2 }?.let { texts.uncertainty(it) },
                            texts.confidence(confidence)
                        ).joinToString(" · "),
                        confidence = confidence
                    )
                },
                rain = when (val rain = summary?.rain) {
                    is ConsensusSummary.Rain.Dry -> texts.dry(rain.models, rain.totalModels)
                    is ConsensusSummary.Rain.Wet -> texts.rain(rain.models, rain.totalModels, rain.time)
                    null -> when {
                        isRefreshing -> texts.updating
                        place == null -> texts.tapToCompare
                        else -> texts.noData
                    }
                },
                isRainExpected = summary?.rain is ConsensusSummary.Rain.Wet,
                models = pills.take(pillCount),
                hiddenModels = if (pillCount > 0) pills.size - pillCount else 0,
                footer = footer,
                isRefreshing = isRefreshing
            )
        }

        fun isStale(lastUpdate: Long?, now: Long): Boolean = lastUpdate != null && now - lastUpdate > MAX_FRESH_AGE

        private fun createFooter(
            summary: ConsensusSummary,
            models: List<CompareModel>,
            lastUpdate: Long?,
            isStale: Boolean,
            isRefreshing: Boolean,
            texts: ConsensusWidgetTexts,
        ): Footer {
            fun nameOf(modelId: String) = models.firstOrNull { it.id == modelId }?.shortName.orEmpty()

            val insight = summary.insight
            val status = when {
                isRefreshing -> texts.updating
                lastUpdate != null -> texts.updatedAt(lastUpdate)
                else -> null
            }
            // Nobody cares about the age of forecasts while they are being updated
            val isStatusStale = isStale && !isRefreshing
            return when (insight) {
                is ConsensusSummary.Insight.BiggestSplit -> Footer(
                    title = texts.biggestSplit,
                    tone = when {
                        insight.spread > ConsensusCalculator.MEDIUM_CONFIDENCE_MAX_SPREAD -> Tone.SPLIT
                        insight.spread > ConsensusSummary.NOTABLE_SPLIT -> Tone.NOTABLE
                        else -> Tone.NEUTRAL
                    },
                    text = texts.split(
                        divergence = insight.divergence,
                        highestName = nameOf(insight.divergence.highestModelId),
                        lowestName = nameOf(insight.divergence.lowestModelId)
                    ),
                    status = status,
                    isStale = isStatusStale,
                    focusTime = insight.time
                )
                is ConsensusSummary.Insight.BestWindow -> Footer(
                    title = texts.bestWindow,
                    tone = Tone.GOOD,
                    text = texts.window(insight.window),
                    status = status,
                    isStale = isStatusStale,
                    focusTime = insight.time
                )
                null -> Footer(
                    title = texts.biggestSplit,
                    tone = Tone.NEUTRAL,
                    text = if (summary.modelCount >= 2) texts.modelsAgree else texts.needsTwoModels,
                    status = status,
                    isStale = isStatusStale,
                    focusTime = null
                )
            }
        }

        /**
         * How many models can be displayed without being truncated. When there is not enough room for all of them, the
         * number of remaining ones is displayed as well.
         *
         * @param lengths number of characters of the name and of the value of each model
         */
        fun fitPills(lengths: List<Int>, availableWidthDp: Float, fontScale: Float = 1f): Int {
            fun widthOf(characters: Int) = PILL_CHROME + characters * PILL_CHARACTER_WIDTH * fontScale

            val maxWidth = availableWidthDp + PILL_MARGIN
            val widths = lengths.map { widthOf(it + PILL_EXTRA_CHARACTERS) }
            if (widths.size <= MAX_MODELS && widths.sum() <= maxWidth) return widths.size

            var usedWidth = widthOf(MORE_CHARACTERS)
            var count = 0
            for (width in widths) {
                if (count == MAX_MODELS || usedWidth + width > maxWidth) break
                usedWidth += width
                count++
            }
            return count
        }
    }
}
