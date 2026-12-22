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
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import org.breezyweather.R
import org.breezyweather.background.receiver.widget.SkysplitConsensusWidgetProvider
import org.breezyweather.common.utils.helpers.IntentHelper
import org.breezyweather.domain.compare.CompareMetric
import org.breezyweather.domain.compare.Confidence
import org.breezyweather.domain.compare.ConsensusSummary
import org.breezyweather.domain.location.model.getPlace
import org.breezyweather.domain.settings.SettingsManager
import org.breezyweather.remoteviews.Widgets
import org.breezyweather.remoteviews.common.WidgetSize
import org.breezyweather.remoteviews.common.WidgetSizeUtils
import org.breezyweather.ui.compare.CompareData
import org.breezyweather.ui.compare.CompareFormatter
import org.breezyweather.ui.compare.CompareUnits
import org.breezyweather.ui.compare.components.RAIN_OUTLOOK_HOURS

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

    // In dp
    private const val MIN_HEIGHT_FOR_MODELS = 96f
    private const val HORIZONTAL_PADDING = 28f
    private const val PILL_WIDTH = 82f
    private const val MAX_MODELS = 4

    /**
     * Beyond that, tell the user when forecasts were updated
     */
    private const val MAX_FRESH_AGE = 2 * 3_600_000L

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
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val summary = data?.let { ConsensusSummary.create(it.comparison, RAIN_OUTLOOK_HOURS) }
        val formatter = data?.let {
            CompareFormatter(context, it.location, CompareUnits(context, SettingsManager.getInstance(context)))
        }
        getWidgetIds(context).forEach { widgetId ->
            appWidgetManager.updateAppWidget(
                widgetId,
                WidgetSizeUtils.initializeRemoteViews(appWidgetManager, widgetId) { size ->
                    buildRemoteViews(context, data, summary, formatter, size, isRefreshing)
                }
            )
        }
    }

    private fun buildRemoteViews(
        context: Context,
        data: CompareData?,
        summary: ConsensusSummary?,
        formatter: CompareFormatter?,
        size: WidgetSize,
        isRefreshing: Boolean,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_consensus)
        views.setViewVisibility(R.id.widget_consensus_refresh, if (isRefreshing) View.INVISIBLE else View.VISIBLE)
        views.setViewVisibility(R.id.widget_consensus_progress, if (isRefreshing) View.VISIBLE else View.GONE)
        views.setOnClickPendingIntent(android.R.id.background, getCompareIntent(context, data))
        views.setOnClickPendingIntent(R.id.widget_consensus_refresh, getRefreshIntent(context))

        val temperature = summary?.temperature
        val location = data?.location
        views.setTextViewText(
            R.id.widget_consensus_temperature,
            temperature?.let { formatter?.value(CompareMetric.TEMPERATURE, it.median) } ?: "–"
        )
        views.setTextViewText(
            R.id.widget_consensus_location,
            listOfNotNull(
                location?.getPlace(context) ?: context.getString(R.string.compare_card_title),
                data?.lastUpdate
                    ?.takeIf { System.currentTimeMillis() - it > MAX_FRESH_AGE }
                    ?.let { formatter?.time(it) }
            ).joinToString(" · ")
        )

        val confidence = summary?.confidence
        views.setViewVisibility(
            R.id.widget_consensus_spread,
            if (confidence != null && temperature != null) View.VISIBLE else View.GONE
        )
        if (confidence != null && temperature != null && formatter != null) {
            views.setTextViewText(
                R.id.widget_consensus_spread,
                formatter.uncertainty(CompareMetric.TEMPERATURE, temperature) + " · " +
                    context.getString(confidence.widgetNameId)
            )
            views.setTextColor(
                R.id.widget_consensus_spread,
                ContextCompat.getColor(context, confidence.widgetColorId)
            )
        }
        views.setTextViewText(R.id.widget_consensus_rain, getRainText(context, summary, formatter))

        val models = summary?.modelTemperatures.orEmpty().take(getModelCount(size.widthDp, size.heightDp))
        views.setViewVisibility(R.id.widget_consensus_models, if (models.isEmpty()) View.GONE else View.VISIBLE)
        pillIds.forEachIndexed { index, viewId ->
            val (modelId, value) = models.getOrNull(index) ?: run {
                views.setViewVisibility(viewId, View.GONE)
                return@forEachIndexed
            }
            val model = data?.models?.firstOrNull { it.id == modelId } ?: return@forEachIndexed
            views.setViewVisibility(viewId, View.VISIBLE)
            views.setTextViewText(
                viewId,
                getPillText(
                    name = model.shortName,
                    value = formatter?.value(CompareMetric.TEMPERATURE, value).orEmpty(),
                    valueColor = ContextCompat.getColor(context, R.color.widget_consensus_text)
                )
            )
        }
        return views
    }

    /**
     * How many models can be displayed without being truncated
     */
    internal fun getModelCount(widthDp: Float, heightDp: Float): Int {
        if (heightDp < MIN_HEIGHT_FOR_MODELS) return 0
        return ((widthDp - HORIZONTAL_PADDING) / PILL_WIDTH).toInt().coerceIn(0, MAX_MODELS)
    }

    private fun getPillText(name: String, value: String, @ColorInt valueColor: Int): CharSequence {
        return SpannableStringBuilder(name).append(" ").append(
            value,
            ForegroundColorSpan(valueColor),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    private fun getRainText(context: Context, summary: ConsensusSummary?, formatter: CompareFormatter?): String {
        return when (val rain = summary?.rain) {
            null -> context.getString(R.string.widget_consensus_empty)
            is ConsensusSummary.Rain.Dry -> context.getString(
                R.string.widget_consensus_dry,
                "${rain.models}/${rain.totalModels}",
                RAIN_OUTLOOK_HOURS
            )
            is ConsensusSummary.Rain.Wet -> context.getString(
                R.string.widget_consensus_rain,
                "${rain.models}/${rain.totalModels}",
                formatter?.time(rain.time).orEmpty()
            )
        }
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

    private fun getCompareIntent(context: Context, data: CompareData?): PendingIntent {
        return PendingIntent.getActivity(
            context,
            Widgets.CONSENSUS_PENDING_INTENT_CODE_COMPARE,
            // There is nothing to compare without a location
            if (data != null) {
                IntentHelper.buildCompareActivityIntent(context, data.location.formattedId)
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
}
