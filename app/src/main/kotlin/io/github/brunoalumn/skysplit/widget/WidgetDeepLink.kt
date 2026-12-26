package io.github.brunoalumn.skysplit.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.core.net.toUri
import io.github.brunoalumn.skysplit.MainActivity
import io.github.brunoalumn.skysplit.core.model.SkysplitTab
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Shared deep-link contract, collision-free request codes, orientation-aware sizing, and
 * WCAG-verified Light/Dark palettes for Skysplit home-screen widgets.
 */
object WidgetDeepLink {
    const val EXTRA_CITY_ID: String = "io.github.brunoalumn.skysplit.extra.CITY_ID"
    const val EXTRA_TARGET_TAB: String = "io.github.brunoalumn.skysplit.extra.TARGET_TAB"
    const val EXTRA_DEEP_LINK_SOURCE: String = "io.github.brunoalumn.skysplit.extra.DEEP_LINK_SOURCE"

    const val SOURCE_WIDGET_CONSENSUS: String = "widget_consensus"
    const val SOURCE_WIDGET_SPARKLINE: String = "widget_sparkline"

    private const val CONSENSUS_LAUNCH_BASE: Int = 210_000
    private const val SPARKLINE_LAUNCH_BASE: Int = 250_000
    private const val SPARKLINE_TOGGLE_BASE: Int = 290_000
    private const val REQUEST_CODE_MASK: Int = 0x7FFF

    fun consensusLaunchRequestCode(appWidgetId: Int): Int =
        CONSENSUS_LAUNCH_BASE + (appWidgetId and REQUEST_CODE_MASK)

    fun sparklineLaunchRequestCode(appWidgetId: Int): Int =
        SPARKLINE_LAUNCH_BASE + (appWidgetId and REQUEST_CODE_MASK)

    fun sparklineToggleRequestCode(appWidgetId: Int): Int =
        SPARKLINE_TOGGLE_BASE + (appWidgetId and REQUEST_CODE_MASK)

    fun launchUri(source: String, appWidgetId: Int): String =
        "skysplit://widget/$source/$appWidgetId"

    fun toggleUri(appWidgetId: Int): String =
        "skysplit://widget/sparkline/toggle/$appWidgetId"

    fun buildLaunchIntent(
        context: Context,
        appWidgetId: Int,
        cityId: String?,
        source: String,
        targetTab: SkysplitTab = SkysplitTab.MODELS,
    ): Intent = Intent(Intent.ACTION_VIEW).apply {
        component = ComponentName(context, MainActivity::class.java)
        setPackage(context.packageName)
        data = launchUri(source, appWidgetId).toUri()
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
        if (!cityId.isNullOrBlank()) {
            putExtra(EXTRA_CITY_ID, cityId)
        }
        putExtra(EXTRA_TARGET_TAB, targetTab.name)
        putExtra(EXTRA_DEEP_LINK_SOURCE, source)
    }

    fun buildLaunchPendingIntent(
        context: Context,
        appWidgetId: Int,
        cityId: String?,
        source: String,
        requestCode: Int,
        targetTab: SkysplitTab = SkysplitTab.MODELS,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        buildLaunchIntent(
            context = context,
            appWidgetId = appWidgetId,
            cityId = cityId,
            source = source,
            targetTab = targetTab,
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun buildSparklineTogglePendingIntent(
        context: Context,
        appWidgetId: Int,
        action: String,
    ): PendingIntent {
        val toggleIntent = Intent(action).apply {
            component = ComponentName(context, SparklineWidgetProvider::class.java)
            setPackage(context.packageName)
            data = toggleUri(appWidgetId).toUri()
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
        return PendingIntent.getBroadcast(
            context,
            sparklineToggleRequestCode(appWidgetId),
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Resolves the effective `(widthDp, heightDp)` for the current device orientation from
     * [AppWidgetManager] options, falling back cleanly when a launcher reports zero/missing bounds.
     *
     * Android reports portrait dimensions as `(MIN_WIDTH, MAX_HEIGHT)` and landscape dimensions
     * as `(MAX_WIDTH, MIN_HEIGHT)`.
     */
    fun resolveWidgetSizeDp(
        minWidthDp: Int,
        maxWidthDp: Int,
        minHeightDp: Int,
        maxHeightDp: Int,
        isLandscape: Boolean,
        defaultWidthDp: Int,
        defaultHeightDp: Int,
    ): Pair<Int, Int> {
        val resolvedWidth = if (isLandscape) {
            when {
                maxWidthDp > 0 -> maxWidthDp
                minWidthDp > 0 -> minWidthDp
                else -> defaultWidthDp
            }
        } else {
            when {
                minWidthDp > 0 -> minWidthDp
                maxWidthDp > 0 -> maxWidthDp
                else -> defaultWidthDp
            }
        }
        val resolvedHeight = if (isLandscape) {
            when {
                minHeightDp > 0 -> minHeightDp
                maxHeightDp > 0 -> maxHeightDp
                else -> defaultHeightDp
            }
        } else {
            when {
                maxHeightDp > 0 -> maxHeightDp
                minHeightDp > 0 -> minHeightDp
                else -> defaultHeightDp
            }
        }
        return resolvedWidth to resolvedHeight
    }

    fun resolveWidgetSizeDp(
        options: Bundle?,
        configuration: Configuration,
        defaultWidthDp: Int,
        defaultHeightDp: Int,
    ): Pair<Int, Int> {
        val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val maxW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0) ?: 0
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val maxH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return resolveWidgetSizeDp(
            minWidthDp = minW,
            maxWidthDp = maxW,
            minHeightDp = minH,
            maxHeightDp = maxH,
            isLandscape = isLandscape,
            defaultWidthDp = defaultWidthDp,
            defaultHeightDp = defaultHeightDp,
        )
    }
}

/**
 * High-contrast Light and Dark ARGB palettes shared across widget providers so API < 31 and
 * API 31+ (`RemoteViews.setColorInt`) maintain WCAG AA text (>= 4.5:1) and graphical (>= 3.0:1)
 * contrast across system theme switches and Material You launchers.
 */
data class WidgetThemePalette(
    val paper: Int,
    val ink: Int,
    val softInk: Int,
    val rain: Int,
    val agreementHigh: Int,
    val agreementMedium: Int,
    val agreementLow: Int,
    val agreementNeutral: Int,
) {
    fun dotColor(tone: WidgetAgreementTone): Int = when (tone) {
        WidgetAgreementTone.HIGH -> agreementHigh
        WidgetAgreementTone.MEDIUM -> agreementMedium
        WidgetAgreementTone.LOW -> agreementLow
        WidgetAgreementTone.NEUTRAL -> agreementNeutral
    }
}

object WidgetThemePalettes {
    val LIGHT = WidgetThemePalette(
        paper = 0xFFFFFFFF.toInt(),
        ink = 0xFF0D1014.toInt(),
        softInk = 0xFF5D626A.toInt(),
        rain = 0xFF1C64D1.toInt(),
        agreementHigh = 0xFF1A8F5C.toInt(),
        agreementMedium = 0xFFB07200.toInt(),
        agreementLow = 0xFFD6453A.toInt(),
        agreementNeutral = 0xFF5D626A.toInt(),
    )

    val DARK = WidgetThemePalette(
        paper = 0xFF000000.toInt(),
        ink = 0xFFF4F5F6.toInt(),
        softInk = 0xFF8F949C.toInt(),
        rain = 0xFF52A8FF.toInt(),
        agreementHigh = 0xFF28C48B.toInt(),
        agreementMedium = 0xFFE8A825.toInt(),
        agreementLow = 0xFFF06A5E.toInt(),
        agreementNeutral = 0xFF8F949C.toInt(),
    )

    /** WCAG 2.1 contrast ratio between two opaque ARGB colors in `[1.0, 21.0]`. */
    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(argb: Int): Double {
        fun linearize(channel: Int): Double {
            val s = channel / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val r = linearize((argb ushr 16) and 0xFF)
        val g = linearize((argb ushr 8) and 0xFF)
        val b = linearize(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}

/**
 * Pure, JVM-testable concurrency guard for Android home-screen [android.appwidget.AppWidgetProvider]s.
 *
 * Guarantees:
 * 1. Synchronous monotonic generation assignment per `appWidgetId` at broadcast receipt time so a
 *    slower earlier `onUpdate` can never overwrite a newer resize (`onAppWidgetOptionsChanged`),
 *    horizon toggle, or fresh background refresh.
 * 2. Per-widget commit serialization (`Mutex`) so `updateAppWidget` pushes cannot interleave out of order.
 * 3. Shared state lock serializing horizon preference read-modify-writes against deletes and resets.
 */
internal class WidgetRefreshCoordinator {
    private val sequence = AtomicLong(0L)
    private val latestGeneration = ConcurrentHashMap<Int, AtomicLong>()
    private val pushMutexes = ConcurrentHashMap<Int, Mutex>()
    private val stateMutex = Mutex()

    fun beginBatch(appWidgetIds: IntArray): Map<Int, Long> {
        val result = LinkedHashMap<Int, Long>(appWidgetIds.size)
        for (id in appWidgetIds) {
            val gen = sequence.incrementAndGet()
            val slot = latestGeneration.computeIfAbsent(id) { AtomicLong(0L) }
            while (true) {
                val cur = slot.get()
                if (gen <= cur) break
                if (slot.compareAndSet(cur, gen)) break
            }
            result[id] = slot.get()
        }
        return result
    }

    fun isLatest(appWidgetId: Int, generation: Long): Boolean =
        latestGeneration[appWidgetId]?.get() == generation

    fun invalidate(appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            val gen = sequence.incrementAndGet()
            latestGeneration.computeIfAbsent(id) { AtomicLong(0L) }.set(gen)
            pushMutexes.remove(id)
        }
    }

    fun invalidateAll() {
        val gen = sequence.incrementAndGet()
        for (slot in latestGeneration.values) {
            slot.set(gen)
        }
        pushMutexes.clear()
    }

    suspend fun <T> withStateLock(block: suspend () -> T): T = stateMutex.withLock { block() }

    suspend fun commitIfLatest(
        appWidgetId: Int,
        generation: Long,
        push: () -> Unit,
    ): Boolean {
        val mutex = pushMutexes.computeIfAbsent(appWidgetId) { Mutex() }
        return mutex.withLock {
            if (!isLatest(appWidgetId, generation)) {
                false
            } else {
                push()
                true
            }
        }
    }
}
