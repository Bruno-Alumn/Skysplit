package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracySummary
import io.github.brunoalumn.skysplit.core.model.AccuracyTrend
import io.github.brunoalumn.skysplit.core.model.AccuracyTrendPoint
import io.github.brunoalumn.skysplit.core.model.LeadScore
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyScore
import io.github.brunoalumn.skysplit.core.model.ModelAccuracyTrend
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Observed actual weather for a UTC hour, used to verify matured forecast snapshots.
 */
data class HourlyObservation(
    val epochMillis: Long,
    val temperatureC: Double? = null,
    val windSpeedMs: Double? = null,
    val precipitationMm: Double? = null,
)

/**
 * Snapshot of what a model predicted at a fixed lead time (6 h, 12 h, or 24 h ahead),
 * stored with compact JSON keys so per-city history files stay tiny.
 */
@Serializable
data class AccuracySnapshot(
    @SerialName("m") val modelWireId: String,
    @SerialName("l") val leadHours: Int,
    @SerialName("t") val targetEpochMillis: Long,
    @SerialName("c") val temperatureC: Double? = null,
    @SerialName("w") val windSpeedMs: Double? = null,
    @SerialName("p") val precipitationMm: Double? = null,
    @SerialName("s") val rainStartEpochMillis: Long? = null,
    @SerialName("h") val rainHours: Int = 1,
) {
    val effectiveRainStartMillis: Long
        get() = rainStartEpochMillis ?: targetEpochMillis

    /** Earliest epoch-millis at which this snapshot's hour and precipitation step have finished. */
    val maturityEpochMillis: Long
        get() {
            val targetEnd = safeAddMillis(targetEpochMillis, ForecastAligner.HOUR_MILLIS)
            val safeHours = rainHours.coerceIn(1, AccuracyEngine.MAX_SNAPSHOT_RAIN_HOURS).toLong()
            val rainWindow = safeHours * ForecastAligner.HOUR_MILLIS
            val safeStart = effectiveRainStartMillis.coerceIn(
                safeSubMillis(targetEpochMillis, AccuracyEngine.MAX_SNAPSHOT_RAIN_HOURS * ForecastAligner.HOUR_MILLIS),
                targetEpochMillis,
            )
            val rainEnd = safeAddMillis(safeStart, rainWindow)
            return maxOf(targetEnd, rainEnd)
        }

    private fun safeAddMillis(base: Long, delta: Long): Long =
        if (delta > 0L && base > Long.MAX_VALUE - delta) Long.MAX_VALUE else base + delta

    private fun safeSubMillis(base: Long, delta: Long): Long =
        if (delta > 0L && base < Long.MIN_VALUE + delta) Long.MIN_VALUE else base - delta

    fun isSameTarget(other: AccuracySnapshot): Boolean {
        return modelWireId == other.modelWireId &&
            leadHours == other.leadHours &&
            targetEpochMillis == other.targetEpochMillis
    }
}

/**
 * Aggregated verification sums for one model, one UTC day, and one lead time.
 * Keeps 30 days × 6 models × 3 leads compact on disk.
 */
@Serializable
data class AccuracyBucket(
    @SerialName("m") val modelWireId: String,
    @SerialName("d") val utcDay: Int,
    @SerialName("l") val leadHours: Int,
    @SerialName("n") val sampleCount: Int = 0,
    @SerialName("cn") val temperatureCount: Int = 0,
    @SerialName("ce") val temperatureErrorSum: Double = 0.0,
    @SerialName("wn") val windCount: Int = 0,
    @SerialName("we") val windErrorSum: Double = 0.0,
    @SerialName("rn") val rainCount: Int = 0,
    @SerialName("rh") val rainHits: Int = 0,
    @SerialName("vn") val relativeCount: Int = 0,
    @SerialName("vs") val relativeScoreSum: Double = 0.0,
    @SerialName("cb") val temperatureBiasSum: Double = 0.0,
    @SerialName("wb") val windBiasSum: Double = 0.0,
    @SerialName("rf") val rainFalseAlarms: Int = 0,
    @SerialName("cv") val temperatureRelativeCount: Int = 0,
    @SerialName("cs") val temperatureRelativeSum: Double = 0.0,
    @SerialName("rv") val rainRelativeCount: Int = 0,
    @SerialName("rs") val rainRelativeSum: Double = 0.0,
    @SerialName("wv") val windRelativeCount: Int = 0,
    @SerialName("ws") val windRelativeSum: Double = 0.0,
    @SerialName("hm") val verifiedHoursMask: Int = 0,
) {
    operator fun plus(other: AccuracyBucket): AccuracyBucket {
        val nextSamples = saturatingAdd(sampleCount, other.sampleCount)
        val maskA = AccuracyEngine.sanitizeHoursMask(verifiedHoursMask, sampleCount)
        val maskB = AccuracyEngine.sanitizeHoursMask(other.verifiedHoursMask, other.sampleCount)
        val combinedMask = AccuracyEngine.sanitizeHoursMask(maskA or maskB, nextSamples)
        return copy(
            sampleCount = nextSamples,
            temperatureCount = saturatingAdd(temperatureCount, other.temperatureCount),
            temperatureErrorSum = temperatureErrorSum + other.temperatureErrorSum,
            windCount = saturatingAdd(windCount, other.windCount),
            windErrorSum = windErrorSum + other.windErrorSum,
            rainCount = saturatingAdd(rainCount, other.rainCount),
            rainHits = saturatingAdd(rainHits, other.rainHits),
            relativeCount = saturatingAdd(relativeCount, other.relativeCount),
            relativeScoreSum = relativeScoreSum + other.relativeScoreSum,
            temperatureBiasSum = temperatureBiasSum + other.temperatureBiasSum,
            windBiasSum = windBiasSum + other.windBiasSum,
            rainFalseAlarms = saturatingAdd(rainFalseAlarms, other.rainFalseAlarms),
            temperatureRelativeCount = saturatingAdd(temperatureRelativeCount, other.temperatureRelativeCount),
            temperatureRelativeSum = temperatureRelativeSum + other.temperatureRelativeSum,
            rainRelativeCount = saturatingAdd(rainRelativeCount, other.rainRelativeCount),
            rainRelativeSum = rainRelativeSum + other.rainRelativeSum,
            windRelativeCount = saturatingAdd(windRelativeCount, other.windRelativeCount),
            windRelativeSum = windRelativeSum + other.windRelativeSum,
            verifiedHoursMask = combinedMask,
        )
    }

    private fun saturatingAdd(a: Int, b: Int): Int {
        val sum = a.toLong() + b.toLong()
        return sum.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}

/**
 * Serializable per-city accuracy history file that `data-services` can persist as a single JSON file.
 */
@Serializable
data class AccuracyHistoryFile(
    val version: Int = CURRENT_VERSION,
    val cityId: String = "",
    val pending: List<AccuracySnapshot> = emptyList(),
    val buckets: List<AccuracyBucket> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/**
 * Clear leaderboard leader meeting minimum sample count and point margin requirements.
 */
data class AccuracyLeader(
    val leader: WeatherModel,
    val runnerUp: WeatherModel,
    val marginPoints: Double,
)

/**
 * Pure, stateless forecast verification and scoring engine.
 *
 * Parity-aligned with `mac-companion/Sources/Core/AccuracyEngine.swift`:
 * - Captures 6 h, 12 h, and 24 h ahead snapshots per model.
 * - Verifies matured snapshots against observed actuals with 30-day rolling retention.
 * - Overall score weights: 50% temperature, 30% rain, 20% wind (adjusted relative to co-verified models).
 * - Minimum 6 verified checks to rank; clear leader requires >= 12 checks and >= 5 pt lead.
 * - Systematic bias detection with human-readable tendency notes.
 */
object AccuracyEngine {
    val LEAD_HOURS: IntArray = intArrayOf(6, 12, 24)

    const val WET_THRESHOLD_MM = 0.2
    const val MIN_RANK_SAMPLES = 6
    const val WINDOW_DAYS = 30

    const val CLEAR_LEAD_SAMPLES = 12
    const val CLEAR_LEAD_MARGIN_POINTS = 5.0
    const val SCORE_PRECISION = 1e-9

    const val MIN_BIAS_SAMPLES = 8
    const val MIN_TEMP_BIAS_C = 0.5
    const val MIN_WIND_BIAS_MS = 1.0
    const val MIN_RAIN_ERRORS = 4
    const val MIN_RAIN_ERROR_SHARE = 0.75

    const val MAX_PENDING_AGE_MILLIS = 72L * ForecastAligner.HOUR_MILLIS
    const val RAIN_PATIENCE_MILLIS = 36L * ForecastAligner.HOUR_MILLIS
    const val MAX_FORECAST_AGE_MILLIS = 3L * ForecastAligner.HOUR_MILLIS

    /** Hard per-city storage caps preventing unbounded JSON growth on offline or corrupted schedules. */
    const val MAX_PENDING_SNAPSHOTS = 1_536
    const val MAX_BUCKETS = 1_024
    const val MAX_BUCKET_SAMPLES = 100_000
    const val MAX_SNAPSHOT_RAIN_HOURS = 24
    /** 24-bit bitmask covering UTC hours 0..23 inside [AccuracyBucket.verifiedHoursMask]. */
    const val VALID_HOURS_MASK: Int = 0x00FF_FFFF

    /**
     * Validates a 24-bit UTC hour bitmask (`0..0x00FF_FFFF`) against [sampleCount].
     * Rejects negative masks (never turning `-1` into `0x00FF_FFFF`), bits above bit 23,
     * and impossible masks with `popcount(hm) > sampleCount`, resetting invalid masks to `0`.
     */
    internal fun sanitizeHoursMask(rawMask: Int, sampleCount: Int): Int {
        if (sampleCount <= 0) return 0
        if (rawMask <= 0 || (rawMask and VALID_HOURS_MASK.inv()) != 0) return 0
        return if (Integer.bitCount(rawMask) <= sampleCount) rawMask else 0
    }

    const val WEIGHT_TEMPERATURE = 0.5
    const val WEIGHT_RAIN = 0.3
    const val WEIGHT_WIND = 0.2

    private const val WORST_TEMP_ERROR_C = 5.0
    private const val WORST_WIND_ERROR_MS = 5.0
    private const val MIN_VALID_TEMP_C = -95.0
    private const val MAX_VALID_TEMP_C = 65.0
    private const val MAX_VALID_WIND_MS = 120.0
    private const val MAX_VALID_PRECIP_MM = 500.0
    private const val EPSILON = 1e-6
    private const val SCORE_QUANTIZE_SCALE = 1e7
    private const val MIN_CRITERION_RELATIVE_SCORE = -100.0
    private const val MAX_CRITERION_RELATIVE_SCORE = 100.0
    private const val MAX_WEIGHT_EXPONENT = 20.0

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    /** Serializes [history] to compact JSON without reflection, sanitizing any non-finite values first. */
    fun encodeHistory(history: AccuracyHistoryFile): String {
        val safe = sanitizeHistory(history)
        return json.encodeToString(AccuracyHistoryFile.serializer(), safe)
    }

    /** Deserializes an [AccuracyHistoryFile] from JSON, salvaging valid entries from partial or truncated files. */
    fun decodeHistory(text: String, fallbackCityId: String = ""): AccuracyHistoryFile =
        decodeHistoryWithSalvage(text, fallbackCityId).first

    /**
     * Deserializes [AccuracyHistoryFile] with element-level and truncated-prefix salvage.
     * Returns `(history, recoveredValidData)` where `recoveredValidData` is true when the input
     * was valid JSON or when truncated salvage recovered at least one valid pending snapshot or bucket.
     */
    internal fun decodeHistoryWithSalvage(text: String, fallbackCityId: String = ""): Pair<AccuracyHistoryFile, Boolean> {
        val clean = text.removePrefix("\uFEFF")
        val strict = runCatching {
            sanitizeHistory(json.decodeFromString(AccuracyHistoryFile.serializer(), clean))
        }.getOrNull()
        if (strict != null) {
            val resolved = if (strict.cityId.isBlank()) strict.copy(cityId = fallbackCityId) else strict
            return resolved to true
        }

        val root = runCatching { json.parseToJsonElement(clean) as? JsonObject }.getOrNull()
        if (root != null) {
            val salvaged = sanitizeHistory(decodeHistoryObjectTolerant(root, fallbackCityId))
            return salvaged to true
        }

        val truncated = salvageTruncatedHistory(clean, fallbackCityId)
        if (truncated != null) {
            return sanitizeHistory(truncated) to true
        }
        return AccuracyHistoryFile(cityId = fallbackCityId) to false
    }

    /** Weight of each criterion in the overall accuracy score. */
    fun weightOf(metric: AccuracyMetric): Double = when (metric) {
        AccuracyMetric.TEMPERATURE -> WEIGHT_TEMPERATURE
        AccuracyMetric.RAIN -> WEIGHT_RAIN
        AccuracyMetric.WIND -> WEIGHT_WIND
        AccuracyMetric.OVERALL -> 1.0
    }

    /** True when [precipitationMm] is finite and counts as a wet hour (`>= 0.2 mm`). */
    fun isWet(precipitationMm: Double): Boolean = precipitationMm.isFinite() && precipitationMm >= WET_THRESHOLD_MM - EPSILON

    /** UTC day number since Unix epoch, clamped to [Int] bounds to prevent overflow wrap-around. */
    fun utcDay(epochMillis: Long): Int =
        epochMillis.floorDiv(ForecastAligner.DAY_MILLIS)
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()

    /** Single-bit 24-hour UTC hour bitmask (`1 shl utcHour`, `0..23`) for [epochMillis]. */
    fun utcHourBit(epochMillis: Long): Int {
        val hour = ((epochMillis.floorDiv(ForecastAligner.HOUR_MILLIS) % 24L) + 24L).toInt() % 24
        return 1 shl hour
    }

    // MARK: - Snapshot capture

    /** Captures 6 h, 12 h, and 24 h ahead snapshots from [forecasts] mapped by model. */
    fun capture(
        history: AccuracyHistoryFile,
        forecasts: Map<WeatherModel, ModelForecast>,
        nowMillis: Long,
    ): AccuracyHistoryFile = capture(history, forecasts.values.toList(), nowMillis)

    /**
     * Captures 6 h, 12 h, and 24 h ahead snapshots from fresh [forecasts] (within 3 hours of [nowMillis]).
     * Safe to invoke repeatedly during the same hour without creating duplicate snapshots.
     */
    fun capture(
        history: AccuracyHistoryFile,
        forecasts: List<ModelForecast>,
        nowMillis: Long,
    ): AccuracyHistoryFile {
        val baseHour = ForecastAligner.roundToClosestHour(nowMillis)
        val added = ArrayList<AccuracySnapshot>()
        val targetGrid = LongArray(1)

        for (forecast in forecasts) {
            if (forecast.error != null || forecast.points.isEmpty()) continue
            if (abs(nowMillis - forecast.fetchedAtMillis) > MAX_FORECAST_AGE_MILLIS) continue

            val wireId = forecast.model.wireId
            for (lead in LEAD_HOURS) {
                val targetTime = baseHour + lead * ForecastAligner.HOUR_MILLIS
                targetGrid[0] = targetTime
                val aligned = ForecastAligner.align(forecast, targetGrid)[0] ?: continue

                val temp = aligned.temperatureC?.takeIf(::isValidTemp)?.let(::roundTwoDecimalsOrNull)
                val wind = aligned.windSpeedMs?.takeIf(::isValidWind)?.let(::roundTwoDecimalsOrNull)
                val precip = aligned.effectiveRainMm?.takeIf(::isValidPrecip)?.let(::roundTwoDecimalsOrNull)
                if (temp == null && wind == null && precip == null) continue

                val stepHours = aligned.precipitationStepHours.coerceIn(1, MAX_SNAPSHOT_RAIN_HOURS)
                val rainStart = if (stepHours > 1) {
                    aligned.precipitationStepStartMillis ?: findStepStart(forecast, targetTime, stepHours)
                } else {
                    null
                }
                val snapshot = AccuracySnapshot(
                    modelWireId = wireId,
                    leadHours = lead,
                    targetEpochMillis = targetTime,
                    temperatureC = temp,
                    windSpeedMs = wind,
                    precipitationMm = precip,
                    rainStartEpochMillis = rainStart?.takeIf { it != targetTime },
                    rainHours = stepHours,
                )

                val targetDay = utcDay(targetTime)
                val targetHourBit = utcHourBit(targetTime)
                val alreadyVerified = history.buckets.any { b ->
                    b.modelWireId == wireId &&
                        b.utcDay == targetDay &&
                        b.leadHours == lead &&
                        (sanitizeHoursMask(b.verifiedHoursMask, b.sampleCount) and targetHourBit) != 0
                }
                val exists = alreadyVerified ||
                    history.pending.any { it.isSameTarget(snapshot) } ||
                    added.any { it.isSameTarget(snapshot) }
                if (!exists) {
                    added.add(snapshot)
                }
            }
        }

        if (added.isEmpty() && history.pending.size <= MAX_PENDING_SNAPSHOTS && history.buckets.size <= MAX_BUCKETS) {
            return history
        }
        return prune(history.copy(pending = history.pending + added), nowMillis)
    }

    /** Returns pending snapshots whose verification group has matured by [nowMillis]. */
    fun maturedPending(history: AccuracyHistoryFile, nowMillis: Long): List<AccuracySnapshot> {
        val result = ArrayList<AccuracySnapshot>()
        for (group in groupPending(history.pending)) {
            if (isGroupMatured(group, nowMillis)) {
                result.addAll(group)
            }
        }
        return result
    }

    // MARK: - Verification

    /**
     * Verifies matured pending snapshots against [observations], updates rolling daily buckets,
     * and prunes expired snapshots and buckets outside the 30-day retention window.
     */
    fun verify(
        history: AccuracyHistoryFile,
        observations: List<HourlyObservation>,
        nowMillis: Long,
    ): AccuracyHistoryFile {
        val obsByHour = HashMap<Long, HourlyObservation>(observations.size * 2)
        for (obs in observations) {
            val hour = ForecastAligner.floorToHour(obs.epochMillis)
            val existing = obsByHour[hour]
            obsByHour[hour] = if (existing == null) {
                obs.copy(epochMillis = hour)
            } else {
                HourlyObservation(
                    epochMillis = hour,
                    temperatureC = obs.temperatureC?.takeIf(::isValidTemp) ?: existing.temperatureC?.takeIf(::isValidTemp),
                    windSpeedMs = obs.windSpeedMs?.takeIf(::isValidWind) ?: existing.windSpeedMs?.takeIf(::isValidWind),
                    precipitationMm = obs.precipitationMm?.takeIf(::isValidPrecip) ?: existing.precipitationMm?.takeIf(::isValidPrecip),
                )
            }
        }

        val buckets = mergeAndCapBuckets(history.buckets.mapNotNull(::sanitizeBucket)).toMutableList()
        val bucketIndices = HashMap<BucketKey, Int>(buckets.size * 2)
        for (i in buckets.indices) {
            val b = buckets[i]
            bucketIndices[BucketKey(b.modelWireId, b.utcDay, b.leadHours)] = i
        }

        val cleanPending = deduplicatePending(history.pending.mapNotNull(::sanitizeSnapshot))
        val unverifiedPending = ArrayList<AccuracySnapshot>(cleanPending.size)
        for (snap in cleanPending) {
            val key = BucketKey(snap.modelWireId, utcDay(snap.targetEpochMillis), snap.leadHours)
            val existingBucket = bucketIndices[key]?.let { buckets[it] }
            val hourBit = utcHourBit(snap.targetEpochMillis)
            val alreadyVerified = existingBucket != null &&
                (sanitizeHoursMask(existingBucket.verifiedHoursMask, existingBucket.sampleCount) and hourBit) != 0
            if (!alreadyVerified) {
                unverifiedPending.add(snap)
            }
        }

        val verifiedSnapshots = HashSet<AccuracySnapshot>()
        for (group in groupPending(unverifiedPending)) {
            if (!isGroupMatured(group, nowMillis)) continue
            val targetTime = group[0].targetEpochMillis
            val obs = obsByHour[ForecastAligner.floorToHour(targetTime)]

            val errors = ArrayList<SnapshotError>(group.size)
            var waitingForRain = false
            for (snapshot in group) {
                val observedRain = observedRainFor(snapshot, obsByHour)
                val snapPrecip = snapshot.precipitationMm?.takeIf(::isValidPrecip)
                if (snapPrecip != null && observedRain == null && (nowMillis - targetTime) < RAIN_PATIENCE_MILLIS) {
                    waitingForRain = true
                    break
                }
                errors.add(
                    SnapshotError(
                        tempBias = bias(
                            snapshot.temperatureC?.takeIf(::isValidTemp),
                            obs?.temperatureC?.takeIf(::isValidTemp),
                        ),
                        windBias = bias(
                            snapshot.windSpeedMs?.takeIf(::isValidWind),
                            obs?.windSpeedMs?.takeIf(::isValidWind),
                        ),
                        rainForecast = snapPrecip?.let(::isWet),
                        rainObserved = observedRain?.let(::isWet),
                    )
                )
            }
            if (waitingForRain || errors.all { it.isEmpty }) continue

            for (i in group.indices) {
                val snapshot = group[i]
                val error = errors[i]
                if (error.isEmpty) continue

                val relTemp = relativeScore(error.tempScore, errors) { it.tempScore }
                val relRain = relativeScore(error.rainScore, errors) { it.rainScore }
                val relWind = relativeScore(error.windScore, errors) { it.windScore }
                val relOverall = weightedAverage(
                    temp = relTemp,
                    rain = relRain,
                    wind = relWind,
                )

                val increment = AccuracyBucket(
                    modelWireId = snapshot.modelWireId,
                    utcDay = utcDay(snapshot.targetEpochMillis),
                    leadHours = snapshot.leadHours,
                    sampleCount = 1,
                    temperatureCount = if (error.tempBias != null) 1 else 0,
                    temperatureErrorSum = error.tempBias?.let(::abs) ?: 0.0,
                    windCount = if (error.windBias != null) 1 else 0,
                    windErrorSum = error.windBias?.let(::abs) ?: 0.0,
                    rainCount = if (error.rainHit != null) 1 else 0,
                    rainHits = if (error.rainHit == true) 1 else 0,
                    relativeCount = if (relOverall != null) 1 else 0,
                    relativeScoreSum = relOverall ?: 0.0,
                    temperatureBiasSum = error.tempBias ?: 0.0,
                    windBiasSum = error.windBias ?: 0.0,
                    rainFalseAlarms = if (error.isRainFalseAlarm) 1 else 0,
                    temperatureRelativeCount = if (relTemp != null) 1 else 0,
                    temperatureRelativeSum = relTemp ?: 0.0,
                    rainRelativeCount = if (relRain != null) 1 else 0,
                    rainRelativeSum = relRain ?: 0.0,
                    windRelativeCount = if (relWind != null) 1 else 0,
                    windRelativeSum = relWind ?: 0.0,
                    verifiedHoursMask = utcHourBit(snapshot.targetEpochMillis),
                )

                val key = BucketKey(increment.modelWireId, increment.utcDay, increment.leadHours)
                val existingIdx = bucketIndices[key]
                if (existingIdx != null) {
                    buckets[existingIdx] = buckets[existingIdx] + increment
                } else {
                    bucketIndices[key] = buckets.size
                    buckets.add(increment)
                }
            }
            verifiedSnapshots.addAll(group)
        }

        val remainingPending = if (verifiedSnapshots.isEmpty()) {
            unverifiedPending
        } else {
            unverifiedPending.filterNot { it in verifiedSnapshots }
        }
        return prune(history.copy(pending = remainingPending, buckets = buckets), nowMillis)
    }

    /**
     * Drops stale pending snapshots (>72 h old or far future) and buckets older than 30 days,
     * sanitizes corrupt/non-finite entries, merges duplicate bucket keys, and enforces hard
     * per-city storage bounds ([MAX_PENDING_SNAPSHOTS] and [MAX_BUCKETS], keeping newest).
     */
    fun prune(history: AccuracyHistoryFile, nowMillis: Long): AccuracyHistoryFile {
        val today = utcDay(nowMillis)
        val firstDay = safeFirstWindowDay(today)
        val oldestPending = if (nowMillis < Long.MIN_VALUE + MAX_PENDING_AGE_MILLIS) {
            Long.MIN_VALUE
        } else {
            nowMillis - MAX_PENDING_AGE_MILLIS
        }
        val maxLeadWindow = (LEAD_HOURS.max() + 1L) * ForecastAligner.HOUR_MILLIS
        val newestPending = if (nowMillis > Long.MAX_VALUE - maxLeadWindow) {
            Long.MAX_VALUE
        } else {
            nowMillis + maxLeadWindow
        }

        val prunedPending = deduplicatePending(
            history.pending.mapNotNull { snap ->
                if (snap.targetEpochMillis !in oldestPending..newestPending) return@mapNotNull null
                sanitizeSnapshot(snap)
            },
        ).let { list ->
            if (list.size <= MAX_PENDING_SNAPSHOTS) {
                list
            } else {
                list.sortedWith(
                    compareByDescending<AccuracySnapshot> { it.targetEpochMillis }
                        .thenBy { it.leadHours }
                        .thenBy { it.modelWireId },
                ).take(MAX_PENDING_SNAPSHOTS)
            }
        }

        val prunedBuckets = mergeAndCapBuckets(
            history.buckets.mapNotNull { bucket ->
                if (bucket.utcDay !in firstDay..today) return@mapNotNull null
                sanitizeBucket(bucket)
            },
        )
        return history.copy(pending = prunedPending, buckets = prunedBuckets)
    }

    /**
     * Strictly idempotent, commutative CRDT merge of two accuracy histories for the same city.
     *
     * Rules (wire-locked across Android, macOS, and iOS):
     * - Verified buckets keyed by `(modelWireId, utcDay, leadHours)` within the 30-day rolling window:
     *   - If both buckets have non-zero [AccuracyBucket.verifiedHoursMask] (`hm`) AND
     *     `(local.hm and remote.hm) == 0` (disjoint UTC hours), sums them exactly with
     *     `hm = local.hm or remote.hm`.
     *   - Otherwise (overlapping hours or legacy `hm == 0`), selects deterministically by
     *     max-richness (`sampleCount` desc, `bitCount(hm)` desc, `temperatureCount + windCount + rainCount` desc,
     *     `relativeCount` desc, `temperatureErrorSum` asc, `windErrorSum` asc, `rainHits` desc, `hm` desc).
     * - Pending snapshots: union keyed by `(modelWireId, leadHours, targetEpochMillis)` within 72 h,
     *   preferring the richer snapshot on collision, and dropping any pending snapshot whose target UTC hour
     *   bit is already verified in the merged buckets' `hm`.
     */
    fun mergeHistories(
        local: AccuracyHistoryFile,
        remote: AccuracyHistoryFile,
        nowMillis: Long,
    ): AccuracyHistoryFile {
        val today = utcDay(nowMillis)
        val firstDay = safeFirstWindowDay(today)
        val oldestPending = if (nowMillis < Long.MIN_VALUE + MAX_PENDING_AGE_MILLIS) {
            Long.MIN_VALUE
        } else {
            nowMillis - MAX_PENDING_AGE_MILLIS
        }
        val maxLeadWindow = (LEAD_HOURS.max() + 1L) * ForecastAligner.HOUR_MILLIS
        val newestPending = if (nowMillis > Long.MAX_VALUE - maxLeadWindow) {
            Long.MAX_VALUE
        } else {
            nowMillis + maxLeadWindow
        }

        fun collapseSideBuckets(raw: List<AccuracyBucket>): Map<BucketKey, AccuracyBucket> {
            val map = LinkedHashMap<BucketKey, AccuracyBucket>(raw.size)
            for (item in raw) {
                if (item.utcDay !in firstDay..today) continue
                val clean = sanitizeBucket(item) ?: continue
                val key = BucketKey(clean.modelWireId, clean.utcDay, clean.leadHours)
                val existing = map[key]
                map[key] = if (existing == null) clean else mergeBucket(existing, clean)
            }
            return map
        }

        val localBuckets = collapseSideBuckets(local.buckets)
        val remoteBuckets = collapseSideBuckets(remote.buckets)
        val mergedBuckets = LinkedHashMap<BucketKey, AccuracyBucket>(localBuckets.size + remoteBuckets.size)
        for ((key, bucket) in localBuckets) {
            mergedBuckets[key] = bucket
        }
        for ((key, bucket) in remoteBuckets) {
            val existing = mergedBuckets[key]
            mergedBuckets[key] = if (existing == null) bucket else mergeBucket(existing, bucket)
        }

        val sortedBuckets = mergedBuckets.values
            .sortedWith(
                compareBy<AccuracyBucket> { it.utcDay }
                    .thenBy { it.leadHours }
                    .thenBy { it.modelWireId },
            )
            .let { list -> if (list.size <= MAX_BUCKETS) list else list.takeLast(MAX_BUCKETS) }

        val activeBucketMaskByKey = HashMap<BucketKey, Int>(sortedBuckets.size * 2)
        for (b in sortedBuckets) {
            if (b.verifiedHoursMask != 0) {
                activeBucketMaskByKey[BucketKey(b.modelWireId, b.utcDay, b.leadHours)] = b.verifiedHoursMask
            }
        }

        val pendingByKey = LinkedHashMap<Triple<String, Int, Long>, AccuracySnapshot>(
            local.pending.size + remote.pending.size,
        )
        fun ingestPending(list: List<AccuracySnapshot>) {
            for (rawSnap in list) {
                val snap = sanitizeSnapshot(rawSnap, floorToUtcHour = true) ?: continue
                if (snap.targetEpochMillis !in oldestPending..newestPending) continue
                val bucketKey = BucketKey(snap.modelWireId, utcDay(snap.targetEpochMillis), snap.leadHours)
                val mask = activeBucketMaskByKey[bucketKey] ?: 0
                if ((mask and utcHourBit(snap.targetEpochMillis)) != 0) continue
                val key = Triple(snap.modelWireId, snap.leadHours, snap.targetEpochMillis)
                val existing = pendingByKey[key]
                pendingByKey[key] = if (existing == null) snap else pickRicherSnapshot(existing, snap)
            }
        }
        ingestPending(local.pending)
        ingestPending(remote.pending)

        val sortedPending = pendingByKey.values
            .sortedWith(
                compareBy<AccuracySnapshot> { it.targetEpochMillis }
                    .thenBy { it.leadHours }
                    .thenBy { it.modelWireId },
            )
            .let { list -> if (list.size <= MAX_PENDING_SNAPSHOTS) list else list.takeLast(MAX_PENDING_SNAPSHOTS) }

        val resolvedCityId = local.cityId.ifBlank { remote.cityId }
        return AccuracyHistoryFile(
            version = AccuracyHistoryFile.CURRENT_VERSION,
            cityId = resolvedCityId,
            pending = sortedPending,
            buckets = sortedBuckets,
        )
    }

    /**
     * Merges two sanitized buckets sharing the same `(modelWireId, utcDay, leadHours)` key.
     * Strictly commutative (`mergeBucket(a, b) == mergeBucket(b, a)`), strictly idempotent
     * (`mergeBucket(mergeBucket(a, b), b) == mergeBucket(a, b)`), and associative on disjoint
     * and mutually-overlapping/legacy triples.
     */
    fun mergeBucket(a: AccuracyBucket, b: AccuracyBucket): AccuracyBucket {
        val hmA = sanitizeHoursMask(a.verifiedHoursMask, a.sampleCount)
        val hmB = sanitizeHoursMask(b.verifiedHoursMask, b.sampleCount)
        val cleanA = if (hmA == a.verifiedHoursMask) a else a.copy(verifiedHoursMask = hmA)
        val cleanB = if (hmB == b.verifiedHoursMask) b else b.copy(verifiedHoursMask = hmB)
        if (hmA != 0 && hmB != 0 && (hmA and hmB) == 0) {
            return (cleanA + cleanB).copy(
                verifiedHoursMask = sanitizeHoursMask(hmA or hmB, cleanA.sampleCount + cleanB.sampleCount),
            )
        }
        return if (compareBucketRichness(cleanA, cleanB) >= 0) cleanA else cleanB
    }

    /**
     * Strict total-order richness comparator locked across Android and macOS/iOS Swift Core.
     */
    private fun compareBucketRichness(a: AccuracyBucket, b: AccuracyBucket): Int {
        val hmA = sanitizeHoursMask(a.verifiedHoursMask, a.sampleCount)
        val hmB = sanitizeHoursMask(b.verifiedHoursMask, b.sampleCount)
        a.sampleCount.compareTo(b.sampleCount).takeIf { it != 0 }?.let { return it }
        Integer.bitCount(hmA).compareTo(Integer.bitCount(hmB)).takeIf { it != 0 }?.let { return it }
        val metricsA = a.temperatureCount + a.windCount + a.rainCount
        val metricsB = b.temperatureCount + b.windCount + b.rainCount
        metricsA.compareTo(metricsB).takeIf { it != 0 }?.let { return it }
        a.relativeCount.compareTo(b.relativeCount).takeIf { it != 0 }?.let { return it }
        // Lower error sums win (deterministic quantized comparison).
        quantizedScoreKey(b.temperatureErrorSum).compareTo(quantizedScoreKey(a.temperatureErrorSum)).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(b.windErrorSum).compareTo(quantizedScoreKey(a.windErrorSum)).takeIf { it != 0 }?.let { return it }
        a.rainHits.compareTo(b.rainHits).takeIf { it != 0 }?.let { return it }
        hmA.compareTo(hmB).takeIf { it != 0 }?.let { return it }
        a.temperatureCount.compareTo(b.temperatureCount).takeIf { it != 0 }?.let { return it }
        a.windCount.compareTo(b.windCount).takeIf { it != 0 }?.let { return it }
        a.rainCount.compareTo(b.rainCount).takeIf { it != 0 }?.let { return it }
        b.rainFalseAlarms.compareTo(a.rainFalseAlarms).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.relativeScoreSum).compareTo(quantizedScoreKey(b.relativeScoreSum)).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.temperatureBiasSum).compareTo(quantizedScoreKey(b.temperatureBiasSum)).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.windBiasSum).compareTo(quantizedScoreKey(b.windBiasSum)).takeIf { it != 0 }?.let { return it }
        a.temperatureRelativeCount.compareTo(b.temperatureRelativeCount).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.temperatureRelativeSum).compareTo(quantizedScoreKey(b.temperatureRelativeSum)).takeIf { it != 0 }?.let { return it }
        a.rainRelativeCount.compareTo(b.rainRelativeCount).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.rainRelativeSum).compareTo(quantizedScoreKey(b.rainRelativeSum)).takeIf { it != 0 }?.let { return it }
        a.windRelativeCount.compareTo(b.windRelativeCount).takeIf { it != 0 }?.let { return it }
        quantizedScoreKey(a.windRelativeSum).compareTo(quantizedScoreKey(b.windRelativeSum)).takeIf { it != 0 }?.let { return it }
        // Final exact-Double tie-break for sub-1e-7 differences guarantees strict antisymmetry.
        b.temperatureErrorSum.compareTo(a.temperatureErrorSum).takeIf { it != 0 }?.let { return it }
        b.windErrorSum.compareTo(a.windErrorSum).takeIf { it != 0 }?.let { return it }
        a.relativeScoreSum.compareTo(b.relativeScoreSum).takeIf { it != 0 }?.let { return it }
        a.temperatureBiasSum.compareTo(b.temperatureBiasSum).takeIf { it != 0 }?.let { return it }
        a.windBiasSum.compareTo(b.windBiasSum).takeIf { it != 0 }?.let { return it }
        a.temperatureRelativeSum.compareTo(b.temperatureRelativeSum).takeIf { it != 0 }?.let { return it }
        a.rainRelativeSum.compareTo(b.rainRelativeSum).takeIf { it != 0 }?.let { return it }
        return a.windRelativeSum.compareTo(b.windRelativeSum)
    }

    private fun pickRicherSnapshot(a: AccuracySnapshot, b: AccuracySnapshot): AccuracySnapshot {
        val scoreA = (if (a.temperatureC != null) 1 else 0) +
            (if (a.windSpeedMs != null) 1 else 0) +
            (if (a.precipitationMm != null) 1 else 0)
        val scoreB = (if (b.temperatureC != null) 1 else 0) +
            (if (b.windSpeedMs != null) 1 else 0) +
            (if (b.precipitationMm != null) 1 else 0)
        if (scoreA != scoreB) return if (scoreA > scoreB) a else b
        val rainStepCmp = a.rainHours.compareTo(b.rainHours)
        if (rainStepCmp != 0) return if (rainStepCmp > 0) a else b
        val tempCmp = quantizedScoreKey(a.temperatureC).compareTo(quantizedScoreKey(b.temperatureC))
        if (tempCmp != 0) return if (tempCmp > 0) a else b
        val windCmp = quantizedScoreKey(a.windSpeedMs).compareTo(quantizedScoreKey(b.windSpeedMs))
        if (windCmp != 0) return if (windCmp > 0) a else b
        val precipCmp = quantizedScoreKey(a.precipitationMm).compareTo(quantizedScoreKey(b.precipitationMm))
        if (precipCmp != 0) return if (precipCmp > 0) a else b
        val rainStartCmp = a.effectiveRainStartMillis.compareTo(b.effectiveRainStartMillis)
        if (rainStartCmp != 0) return if (rainStartCmp > 0) a else b
        val rawTempCmp = compareValues(a.temperatureC, b.temperatureC)
        if (rawTempCmp != 0) return if (rawTempCmp > 0) a else b
        val rawWindCmp = compareValues(a.windSpeedMs, b.windSpeedMs)
        if (rawWindCmp != 0) return if (rawWindCmp > 0) a else b
        val rawPrecipCmp = compareValues(a.precipitationMm, b.precipitationMm)
        return if (rawPrecipCmp >= 0) a else b
    }

    // MARK: - Reporting & leaderboard

    /**
     * Produces the UI-ready [AccuracySummary] ranked for [metric] with localized bias notes.
     */
    fun summarize(
        history: AccuracyHistoryFile,
        cityName: String,
        metric: AccuracyMetric = AccuracyMetric.OVERALL,
        tempUnit: TempUnit = TempUnit.CELSIUS,
        windUnit: WindUnit = WindUnit.KMH,
        locale: Locale = Locale.getDefault(),
        nowMillis: Long? = null,
    ): AccuracySummary {
        val cleanBuckets = prepareReportBuckets(history.buckets, nowMillis)
        val allCombined = sumBuckets(cleanBuckets)
        val allByLead = cleanBuckets.groupBy { it.leadHours }.mapValues { (_, list) -> sumBuckets(list) }

        val bucketsByModel = LinkedHashMap<WeatherModel, MutableList<AccuracyBucket>>()
        for (bucket in cleanBuckets) {
            val model = WeatherModel.fromWireId(bucket.modelWireId) ?: continue
            bucketsByModel.getOrPut(model) { ArrayList() }.add(bucket)
        }

        data class ScoredEntry(
            val model: WeatherModel,
            val total: AccuracyBucket,
            val overallScore: Double,
            val tempScore: Double?,
            val rainScore: Double?,
            val windScore: Double?,
            val metricScore: Double?,
            val metricSampleCount: Int,
            val leadScores: List<LeadScore>,
        )

        val entries = ArrayList<ScoredEntry>(bucketsByModel.size)
        for ((model, modelBuckets) in bucketsByModel) {
            val total = sumBuckets(modelBuckets) ?: continue
            val overall = adjustedScore(total, AccuracyMetric.OVERALL, allCombined) ?: continue
            val tempScore = adjustedScore(total, AccuracyMetric.TEMPERATURE, allCombined)
            val rainScore = adjustedScore(total, AccuracyMetric.RAIN, allCombined)
            val windScore = adjustedScore(total, AccuracyMetric.WIND, allCombined)

            val metricScore = when (metric) {
                AccuracyMetric.OVERALL -> overall
                AccuracyMetric.TEMPERATURE -> tempScore
                AccuracyMetric.RAIN -> rainScore
                AccuracyMetric.WIND -> windScore
            }
            val metricSamples = sampleCountFor(total, metric)

            val byLead = modelBuckets.groupBy { it.leadHours }
            val leads = byLead.keys.sorted().mapNotNull { lead ->
                val leadBucket = sumBuckets(byLead.getValue(lead)) ?: return@mapNotNull null
                LeadScore(
                    leadHours = lead,
                    sampleCount = leadBucket.sampleCount,
                    score = adjustedScore(leadBucket, AccuracyMetric.OVERALL, allByLead[lead]),
                )
            }

            entries.add(
                ScoredEntry(
                    model = model,
                    total = total,
                    overallScore = overall,
                    tempScore = tempScore,
                    rainScore = rainScore,
                    windScore = windScore,
                    metricScore = metricScore,
                    metricSampleCount = metricSamples,
                    leadScores = leads,
                )
            )
        }

        fun isRankable(entry: ScoredEntry): Boolean {
            return entry.metricScore != null && entry.metricSampleCount >= MIN_RANK_SAMPLES
        }

        entries.sortWith { a, b ->
            val aRanked = isRankable(a)
            val bRanked = isRankable(b)
            if (aRanked != bRanked) return@sortWith if (aRanked) -1 else 1
            val scoreCmp = quantizedScoreKey(b.metricScore).compareTo(quantizedScoreKey(a.metricScore))
            if (scoreCmp != 0) return@sortWith scoreCmp
            val sampleCmp = b.metricSampleCount.compareTo(a.metricSampleCount)
            if (sampleCmp != 0) return@sortWith sampleCmp
            a.model.wireId.compareTo(b.model.wireId)
        }

        val scores = entries.mapIndexed { idx, entry ->
            val rank = if (isRankable(entry)) idx + 1 else null
            val tendency = tendencyNote(entry.total, metric, tempUnit, windUnit, locale)
            ModelAccuracyScore(
                model = entry.model,
                rank = rank,
                overallScore = entry.overallScore,
                temperatureScore = entry.tempScore,
                rainScore = entry.rainScore,
                windScore = entry.windScore,
                temperatureMaeC = temperatureMae(entry.total),
                windMaeMs = windMae(entry.total),
                rainHitRatePct = rainHitRate(entry.total),
                temperatureBiasC = temperatureBias(entry.total),
                windBiasMs = windBias(entry.total),
                sampleCount = entry.total.sampleCount,
                tendencyLabel = tendency,
                leadScores = entry.leadScores,
                temperatureSampleCount = entry.total.temperatureCount,
                windSampleCount = entry.total.windCount,
                rainSampleCount = entry.total.rainCount,
            )
        }

        val activePending = if (nowMillis != null) {
            val oldestPending = if (nowMillis < Long.MIN_VALUE + MAX_PENDING_AGE_MILLIS) {
                Long.MIN_VALUE
            } else {
                nowMillis - MAX_PENDING_AGE_MILLIS
            }
            val maxLeadWindow = (LEAD_HOURS.max() + 1L) * ForecastAligner.HOUR_MILLIS
            val newestPending = if (nowMillis > Long.MAX_VALUE - maxLeadWindow) {
                Long.MAX_VALUE
            } else {
                nowMillis + maxLeadWindow
            }
            deduplicatePending(
                history.pending.mapNotNull { snap ->
                    if (snap.targetEpochMillis !in oldestPending..newestPending) return@mapNotNull null
                    sanitizeSnapshot(snap)
                },
            )
        } else {
            history.pending
        }
        val pendingGroups = groupPending(activePending)
        val nextVerification = pendingGroups.minOfOrNull { group -> group.maxOf { it.maturityEpochMillis } }
        val hasAnyRanked = scores.any { it.rank != null }
        val rankingReady = if (hasAnyRanked) null else computeRankingReadyMillis(entries.associate { it.model.wireId to it.metricSampleCount }, pendingGroups)

        val trend = computeTrend(history.copy(pending = activePending, buckets = cleanBuckets), metric, nowMillis = nowMillis)
        val tempSummary = AccuracySummary(
            cityName = cityName,
            windowDays = WINDOW_DAYS,
            scores = scores,
            pendingCount = activePending.size,
            nextVerificationMillis = nextVerification,
            rankingReadyMillis = rankingReady,
            headline = "",
            trend = trend,
        )
        val leader = findLeader(tempSummary, metric)
        val headline = buildHeadline(scores, metric, leader)

        return tempSummary.copy(headline = headline)
    }

    /**
     * Computes per-city daily accuracy trend trajectories for each model across verified UTC days
     * in [history] for [metric], ordered by each model's latest score descending.
     */
    fun computeTrend(
        history: AccuracyHistoryFile,
        metric: AccuracyMetric = AccuracyMetric.OVERALL,
        nowMillis: Long? = null,
    ): AccuracyTrend {
        val cleanBuckets = prepareReportBuckets(history.buckets, nowMillis)
        if (cleanBuckets.isEmpty()) return AccuracyTrend()
        val byDay = cleanBuckets.groupBy { it.utcDay }
        val sortedDays = byDay.keys.sorted()
        val pointsByModel = LinkedHashMap<WeatherModel, MutableList<AccuracyTrendPoint>>()

        for (day in sortedDays) {
            val dayBuckets = byDay.getValue(day)
            val allDay = sumBuckets(dayBuckets)
            val dayByModel = dayBuckets.groupBy { it.modelWireId }
            for ((wireId, modelBuckets) in dayByModel) {
                val model = WeatherModel.fromWireId(wireId) ?: continue
                val combined = sumBuckets(modelBuckets) ?: continue
                val score = adjustedScore(combined, metric, allDay) ?: continue
                pointsByModel.getOrPut(model) { ArrayList() }.add(
                    AccuracyTrendPoint(utcDay = day, score = score)
                )
            }
        }

        val series = pointsByModel.entries
            .filter { it.value.isNotEmpty() }
            .map { (model, pts) ->
                val latest = pts.last().score
                val delta: Double? = when {
                    pts.size >= 4 -> {
                        val split = pts.size / 2
                        val earlierMean = pts.subList(0, split).map { it.score }.average()
                        val recentMean = pts.subList(split, pts.size).map { it.score }.average()
                        recentMean - earlierMean
                    }
                    pts.size >= 2 -> pts.last().score - pts.first().score
                    else -> null
                }
                ModelAccuracyTrend(
                    model = model,
                    points = pts,
                    latestScore = latest,
                    deltaPoints = delta,
                )
            }
            .sortedWith(
                compareByDescending<ModelAccuracyTrend> { quantizedScoreKey(it.latestScore) }
                    .thenBy { it.model.wireId },
            )

        val activeDays = series.flatMap { s -> s.points.map { it.utcDay } }.distinct().sorted()
        return AccuracyTrend(days = activeDays, series = series)
    }

    /**
     * Derives bounded consensus weights from [summary] when at least 2 models are ranked (`>= 6` checks).
     *
     * Higher-scoring models smoothly receive more weight via `exp(((score - mean) / 12) * shrinkage)`
     * clamped to `[0.35, 3.0]`, where `shrinkage = min(sampleCount / 12.0, 1.0)` pulls sparse cold-start
     * histories (`6..11` checks) toward neutral `1.0`. Unranked models receive a neutral `0.5` baseline
     * weight so no single model can monopolize consensus. Returns an empty map when fewer than 2 models
     * are ranked for [metric].
     */
    fun modelWeights(
        summary: AccuracySummary?,
        metric: AccuracyMetric = AccuracyMetric.OVERALL,
    ): Map<WeatherModel, Double> {
        if (summary == null) return emptyMap()
        val ranked = summary.scores.filter { item ->
            val score = item.scoreFor(metric)
            item.sampleCountFor(metric) >= MIN_RANK_SAMPLES &&
                score != null &&
                score.isFinite()
        }
        if (ranked.size < 2) return emptyMap()
        val meanScore = ranked.mapNotNull { it.scoreFor(metric)?.takeIf { s -> s.isFinite() } }.average()
        if (!meanScore.isFinite()) return emptyMap()
        val weights = LinkedHashMap<WeatherModel, Double>(ranked.size)
        for (item in ranked) {
            val score = item.scoreFor(metric)?.takeIf { it.isFinite() } ?: continue
            val shrinkage = (item.sampleCountFor(metric).toDouble() / CLEAR_LEAD_SAMPLES.toDouble()).coerceIn(0.0, 1.0)
            val exponent = (((score - meanScore) / WEIGHT_TEMPERATURE_SCALE) * shrinkage)
                .coerceIn(-MAX_WEIGHT_EXPONENT, MAX_WEIGHT_EXPONENT)
            val raw = exp(exponent)
            val weight = when {
                raw.isFinite() -> raw.coerceIn(MIN_MODEL_WEIGHT, MAX_MODEL_WEIGHT)
                score > meanScore -> MAX_MODEL_WEIGHT
                else -> MIN_MODEL_WEIGHT
            }
            weights[item.model] = weight
        }
        return if (weights.size >= 2) weights else emptyMap()
    }

    const val UNRANKED_MODEL_WEIGHT = 0.5
    private const val MIN_MODEL_WEIGHT = 0.35
    private const val MAX_MODEL_WEIGHT = 3.0
    private const val WEIGHT_TEMPERATURE_SCALE = 12.0

    /**
     * Returns the clear leader for [metric] only when >= 2 models are ranked, the #1 model has
     * at least [CLEAR_LEAD_SAMPLES] (12) checks for [metric], and leads #2 by at least
     * [CLEAR_LEAD_MARGIN_POINTS] (5) pts.
     */
    fun findLeader(
        summary: AccuracySummary,
        metric: AccuracyMetric = AccuracyMetric.OVERALL,
    ): AccuracyLeader? {
        val ranked = summary.scores
            .filter { item ->
                val s = item.scoreFor(metric)
                item.sampleCountFor(metric) >= MIN_RANK_SAMPLES && s != null && s.isFinite()
            }
            .sortedWith(
                compareByDescending<ModelAccuracyScore> { quantizedScoreKey(it.scoreFor(metric)) }
                    .thenByDescending { it.sampleCountFor(metric) }
                    .thenBy { it.model.wireId },
            )
        if (ranked.size < 2) return null

        val first = ranked[0]
        val second = ranked[1]
        val firstScore = first.scoreFor(metric)?.takeIf { it.isFinite() } ?: return null
        val secondScore = second.scoreFor(metric)?.takeIf { it.isFinite() } ?: return null
        val margin = firstScore - secondScore
        if (!margin.isFinite()) return null

        if (first.sampleCountFor(metric) < CLEAR_LEAD_SAMPLES) return null
        if (margin < CLEAR_LEAD_MARGIN_POINTS - SCORE_PRECISION) return null

        return AccuracyLeader(
            leader = first.model,
            runnerUp = second.model,
            marginPoints = margin,
        )
    }

    /**
     * Generates a concise human-readable bias note for a model bucket, or null if no systematic bias exists.
     *
     * Examples: `"Runs warm by 0.8°"`, `"Runs cool by 1.2°"`, `"Wind 4.2 km/h too strong"`,
     * `"Often misses rain"`, `"Over-predicts rain"`.
     */
    fun tendencyNote(
        bucket: AccuracyBucket,
        metric: AccuracyMetric = AccuracyMetric.OVERALL,
        tempUnit: TempUnit = TempUnit.CELSIUS,
        windUnit: WindUnit = WindUnit.KMH,
        locale: Locale = Locale.getDefault(),
    ): String? {
        val notes = ArrayList<String>(3)
        if (metric == AccuracyMetric.OVERALL || metric == AccuracyMetric.TEMPERATURE) {
            val tBias = temperatureBias(bucket)
            if (tBias != null && bucket.temperatureCount >= MIN_BIAS_SAMPLES && abs(tBias) >= MIN_TEMP_BIAS_C - EPSILON) {
                val gap = "${Formatters.formatNumber(tempUnit.convertDelta(abs(tBias)), 1, locale)}°"
                notes.add(if (tBias > 0.0) "Runs warm by $gap" else "Runs cool by $gap")
            }
        }
        if (metric == AccuracyMetric.OVERALL || metric == AccuracyMetric.RAIN) {
            val rainErrors = bucket.rainCount - bucket.rainHits
            if (bucket.rainCount >= MIN_BIAS_SAMPLES && rainErrors >= MIN_RAIN_ERRORS) {
                val falseAlarmShare = (bucket.rainFalseAlarms.toDouble() / rainErrors.toDouble()).coerceIn(0.0, 1.0)
                if (maxOf(falseAlarmShare, 1.0 - falseAlarmShare) >= MIN_RAIN_ERROR_SHARE - EPSILON) {
                    notes.add(if (falseAlarmShare >= 0.5) "Over-predicts rain" else "Often misses rain")
                }
            }
        }
        if (metric == AccuracyMetric.OVERALL || metric == AccuracyMetric.WIND) {
            val wBias = windBias(bucket)
            if (wBias != null && bucket.windCount >= MIN_BIAS_SAMPLES && abs(wBias) >= MIN_WIND_BIAS_MS - EPSILON) {
                val gap = Formatters.formatWindSpeed(abs(wBias), windUnit, decimals = 1, includeUnit = true, locale = locale)
                notes.add(if (wBias > 0.0) "Wind $gap too strong" else "Wind $gap too weak")
            }
        }
        return notes.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    // MARK: - Internal math

    private data class GroupKey(
        val targetEpochMillis: Long,
        val leadHours: Int,
    ) : Comparable<GroupKey> {
        override fun compareTo(other: GroupKey): Int {
            val t = targetEpochMillis.compareTo(other.targetEpochMillis)
            return if (t != 0) t else leadHours.compareTo(other.leadHours)
        }
    }

    private data class BucketKey(
        val modelWireId: String,
        val utcDay: Int,
        val leadHours: Int,
    )

    private class SnapshotError(
        val tempBias: Double?,
        val windBias: Double?,
        rainForecast: Boolean?,
        rainObserved: Boolean?,
    ) {
        val rainHit: Boolean? = if (rainForecast != null && rainObserved != null) {
            rainForecast == rainObserved
        } else {
            null
        }
        val isRainFalseAlarm: Boolean = rainHit == false && rainForecast == true
        // Clamp extreme per-snapshot errors to [-100, 100] so one corrupt outlier cannot blow up co-verified relativeScores.
        val tempScore: Double? = tempBias?.let {
            rawTemperatureScore(abs(it)).coerceIn(MIN_CRITERION_RELATIVE_SCORE, MAX_CRITERION_RELATIVE_SCORE)
        }
        val rainScore: Double? = rainHit?.let { if (it) 100.0 else 0.0 }
        val windScore: Double? = windBias?.let {
            rawWindScore(abs(it)).coerceIn(MIN_CRITERION_RELATIVE_SCORE, MAX_CRITERION_RELATIVE_SCORE)
        }
        val isEmpty: Boolean = tempScore == null && rainScore == null && windScore == null
    }

    private fun rawTemperatureScore(absErrorC: Double): Double = 100.0 * (1.0 - absErrorC / WORST_TEMP_ERROR_C)
    private fun rawWindScore(absErrorMs: Double): Double = 100.0 * (1.0 - absErrorMs / WORST_WIND_ERROR_MS)

    private fun relativeScore(
        ownScore: Double?,
        all: List<SnapshotError>,
        selector: (SnapshotError) -> Double?,
    ): Double? {
        if (ownScore == null) return null
        var sum = 0.0
        var count = 0
        for (item in all) {
            val s = selector(item) ?: continue
            sum += s
            count++
        }
        return if (count >= 2) ownScore - (sum / count.toDouble()) else null
    }

    private fun weightedAverage(temp: Double?, rain: Double?, wind: Double?): Double? {
        var weightedSum = 0.0
        var weightTotal = 0.0
        if (temp != null) {
            weightedSum += WEIGHT_TEMPERATURE * temp
            weightTotal += WEIGHT_TEMPERATURE
        }
        if (rain != null) {
            weightedSum += WEIGHT_RAIN * rain
            weightTotal += WEIGHT_RAIN
        }
        if (wind != null) {
            weightedSum += WEIGHT_WIND * wind
            weightTotal += WEIGHT_WIND
        }
        return if (weightTotal > 0.0) weightedSum / weightTotal else null
    }

    private fun rawBucketScore(bucket: AccuracyBucket, metric: AccuracyMetric): Double? = when (metric) {
        AccuracyMetric.TEMPERATURE -> temperatureMae(bucket)?.let(::rawTemperatureScore)
        AccuracyMetric.RAIN -> rainHitRate(bucket)
        AccuracyMetric.WIND -> windMae(bucket)?.let(::rawWindScore)
        AccuracyMetric.OVERALL -> weightedAverage(
            temp = rawBucketScore(bucket, AccuracyMetric.TEMPERATURE),
            rain = rawBucketScore(bucket, AccuracyMetric.RAIN),
            wind = rawBucketScore(bucket, AccuracyMetric.WIND),
        )
    }

    private fun adjustedScore(
        bucket: AccuracyBucket,
        metric: AccuracyMetric,
        allModelsCombined: AccuracyBucket?,
    ): Double? {
        val relCount: Int
        val relSum: Double
        when (metric) {
            AccuracyMetric.OVERALL -> {
                relCount = bucket.relativeCount
                relSum = bucket.relativeScoreSum
            }
            AccuracyMetric.TEMPERATURE -> {
                relCount = bucket.temperatureRelativeCount
                relSum = bucket.temperatureRelativeSum
            }
            AccuracyMetric.RAIN -> {
                relCount = bucket.rainRelativeCount
                relSum = bucket.rainRelativeSum
            }
            AccuracyMetric.WIND -> {
                relCount = bucket.windRelativeCount
                relSum = bucket.windRelativeSum
            }
        }

        val rawOwn: Double? = if (metric == AccuracyMetric.OVERALL) {
            weightedAverage(
                temp = temperatureMae(bucket)?.let { rawTemperatureScore(it).coerceAtLeast(0.0) },
                rain = rainHitRate(bucket),
                wind = windMae(bucket)?.let { rawWindScore(it).coerceAtLeast(0.0) },
            )?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        } else {
            rawBucketScore(bucket, metric)?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
        }

        if (relCount > 0 && relSum.isFinite() && allModelsCombined != null) {
            val average = rawBucketScore(allModelsCombined, metric)
            if (average != null && average.isFinite()) {
                val clampedAverage = average.coerceIn(MIN_CRITERION_RELATIVE_SCORE, MAX_CRITERION_RELATIVE_SCORE)
                val relAdjusted = (clampedAverage + relSum / relCount.toDouble())
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0.0, 100.0)
                if (relAdjusted != null) {
                    val totalCount = sampleCountFor(bucket, metric)
                    if (rawOwn != null && totalCount > relCount && totalCount > 0) {
                        val relShare = (relCount.toDouble() / totalCount.toDouble()).coerceIn(0.0, 1.0)
                        val blended = relShare * relAdjusted + (1.0 - relShare) * rawOwn
                        if (blended.isFinite()) return blended.coerceIn(0.0, 100.0)
                    }
                    return relAdjusted
                }
            }
        }
        return rawOwn
    }

    private fun sampleCountFor(bucket: AccuracyBucket, metric: AccuracyMetric): Int = when (metric) {
        AccuracyMetric.OVERALL -> bucket.sampleCount
        AccuracyMetric.TEMPERATURE -> bucket.temperatureCount
        AccuracyMetric.RAIN -> bucket.rainCount
        AccuracyMetric.WIND -> bucket.windCount
    }

    private fun temperatureMae(bucket: AccuracyBucket): Double? =
        if (bucket.temperatureCount > 0 && bucket.temperatureErrorSum.isFinite() && bucket.temperatureErrorSum >= 0.0) {
            (bucket.temperatureErrorSum / bucket.temperatureCount.toDouble()).takeIf { it.isFinite() }
        } else {
            null
        }

    private fun windMae(bucket: AccuracyBucket): Double? =
        if (bucket.windCount > 0 && bucket.windErrorSum.isFinite() && bucket.windErrorSum >= 0.0) {
            (bucket.windErrorSum / bucket.windCount.toDouble()).takeIf { it.isFinite() }
        } else {
            null
        }

    private fun rainHitRate(bucket: AccuracyBucket): Double? =
        if (bucket.rainCount > 0) {
            val safeHits = bucket.rainHits.coerceIn(0, bucket.rainCount)
            (safeHits.toDouble() * 100.0 / bucket.rainCount.toDouble()).coerceIn(0.0, 100.0)
        } else {
            null
        }

    private fun temperatureBias(bucket: AccuracyBucket): Double? =
        if (bucket.temperatureCount > 0 && bucket.temperatureBiasSum.isFinite()) {
            (bucket.temperatureBiasSum / bucket.temperatureCount.toDouble()).takeIf { it.isFinite() }
        } else {
            null
        }

    private fun windBias(bucket: AccuracyBucket): Double? =
        if (bucket.windCount > 0 && bucket.windBiasSum.isFinite()) {
            (bucket.windBiasSum / bucket.windCount.toDouble()).takeIf { it.isFinite() }
        } else {
            null
        }

    private fun sumBuckets(buckets: List<AccuracyBucket>): AccuracyBucket? {
        if (buckets.isEmpty()) return null
        var acc = buckets[0]
        for (i in 1 until buckets.size) {
            acc += buckets[i]
        }
        return acc
    }

    private fun groupPending(pending: List<AccuracySnapshot>): List<List<AccuracySnapshot>> {
        if (pending.isEmpty()) return emptyList()
        val map = LinkedHashMap<GroupKey, MutableList<AccuracySnapshot>>()
        for (snapshot in pending) {
            val key = GroupKey(snapshot.targetEpochMillis, snapshot.leadHours)
            map.getOrPut(key) { ArrayList() }.add(snapshot)
        }
        return map.keys.sorted().map { map.getValue(it) }
    }

    private fun isGroupMatured(group: List<AccuracySnapshot>, nowMillis: Long): Boolean {
        return group.all { it.maturityEpochMillis <= nowMillis }
    }

    private fun observedRainFor(
        snapshot: AccuracySnapshot,
        observationsByHour: Map<Long, HourlyObservation>,
    ): Double? {
        val firstHour = ForecastAligner.floorToHour(snapshot.effectiveRainStartMillis)
        val hours = snapshot.rainHours.coerceIn(1, MAX_SNAPSHOT_RAIN_HOURS)
        var total = 0.0
        for (h in 0 until hours) {
            val time = firstHour + h * ForecastAligner.HOUR_MILLIS
            val amount = observationsByHour[time]?.precipitationMm?.takeIf(::isValidPrecip) ?: return null
            total += amount
        }
        return total.takeIf { it.isFinite() }
    }

    private fun computeRankingReadyMillis(
        verifiedByModel: Map<String, Int>,
        pendingGroups: List<List<AccuracySnapshot>>,
    ): Long? {
        val maturitiesByModel = HashMap<String, MutableList<Long>>()
        for (group in pendingGroups) {
            val groupMaturity = group.maxOf { it.maturityEpochMillis }
            for (snapshot in group) {
                maturitiesByModel.getOrPut(snapshot.modelWireId) { ArrayList() }.add(groupMaturity)
            }
        }
        var earliest: Long? = null
        for ((modelWireId, times) in maturitiesByModel) {
            val already = verifiedByModel[modelWireId] ?: 0
            val neededIndex = MIN_RANK_SAMPLES - already - 1
            if (neededIndex < 0) continue
            times.sort()
            if (neededIndex < times.size) {
                val candidate = times[neededIndex]
                if (earliest == null || candidate < earliest) {
                    earliest = candidate
                }
            }
        }
        return earliest
    }

    internal fun buildHeadline(
        scores: List<ModelAccuracyScore>,
        metric: AccuracyMetric,
        leader: AccuracyLeader?,
    ): String {
        if (leader != null) {
            val pts = round(leader.marginPoints).toInt()
            return "${leader.leader.displayName} leads by $pts pts"
        }
        val rankedCount = scores.count { it.rank != null }
        if (rankedCount == 0) {
            val maxChecks = scores.maxOfOrNull { it.sampleCountFor(metric) }?.coerceAtMost(MIN_RANK_SAMPLES) ?: 0
            return "Learning accuracy · $maxChecks/$MIN_RANK_SAMPLES checks"
        }
        if (rankedCount == 1) {
            val only = scores.first { it.rank != null }
            return "${only.model.displayName} ranked · waiting for more models"
        }
        val ranked = scores.filter { it.rank != null }.sortedBy { it.rank }
        val best = ranked[0].scoreFor(metric)?.roundToInt()
        val levelCount = ranked.count { it.scoreFor(metric)?.roundToInt() == best }
        val (first, second) = ranked.map { it.model.shortName }
        return when (levelCount) {
            1 -> "$first is ahead of $second, but not clearly yet"
            2 -> "$first and $second are level so far"
            else -> "$levelCount models are level so far"
        }
    }

    private fun findStepStart(forecast: ModelForecast, targetTime: Long, stepHours: Int): Long? {
        val safeStep = stepHours.coerceIn(1, MAX_SNAPSHOT_RAIN_HOURS)
        val duration = safeStep * ForecastAligner.HOUR_MILLIS
        for (pt in forecast.points) {
            if (pt.epochMillis == targetTime && pt.precipitationStepStartMillis != null) {
                return pt.precipitationStepStartMillis
            }
        }
        for (pt in forecast.points) {
            if (pt.precipitationStepStartMillis == null && pt.precipitationStepHours >= safeStep && pt.epochMillis <= targetTime && pt.epochMillis + duration > targetTime) {
                return pt.epochMillis
            }
        }
        for (pt in forecast.points) {
            if (pt.precipitationStepStartMillis == null && pt.epochMillis <= targetTime && pt.epochMillis + duration > targetTime) {
                return pt.epochMillis
            }
        }
        return null
    }

    internal fun quantizedScoreKey(score: Double?): Long =
        if (score != null && score.isFinite()) {
            round(score.coerceIn(-1e6, 1e6) * SCORE_QUANTIZE_SCALE).toLong()
        } else {
            Long.MIN_VALUE
        }

    private fun bias(predicted: Double?, actual: Double?): Double? {
        if (predicted == null || actual == null || !predicted.isFinite() || !actual.isFinite()) return null
        return (predicted - actual).takeIf { it.isFinite() }
    }

    private fun roundTwoDecimalsOrNull(value: Double): Double? {
        if (!value.isFinite()) return null
        val rounded = round(value * 100.0) / 100.0
        return if (rounded.isFinite()) (if (rounded == 0.0) 0.0 else rounded) else null
    }

    private fun isValidTemp(value: Double): Boolean = value.isFinite() && value in MIN_VALID_TEMP_C..MAX_VALID_TEMP_C

    private fun isValidWind(value: Double): Boolean = value.isFinite() && value in 0.0..MAX_VALID_WIND_MS

    private fun isValidPrecip(value: Double): Boolean = value.isFinite() && value in 0.0..MAX_VALID_PRECIP_MM

    private fun sanitizeHistory(history: AccuracyHistoryFile): AccuracyHistoryFile {
        val cleanPending = deduplicatePending(history.pending.mapNotNull(::sanitizeSnapshot)).let { list ->
            if (list.size <= MAX_PENDING_SNAPSHOTS) {
                list
            } else {
                list.sortedWith(
                    compareByDescending<AccuracySnapshot> { it.targetEpochMillis }
                        .thenBy { it.leadHours }
                        .thenBy { it.modelWireId },
                ).take(MAX_PENDING_SNAPSHOTS)
            }
        }
        val cleanBuckets = mergeAndCapBuckets(history.buckets.mapNotNull(::sanitizeBucket))
        return history.copy(pending = cleanPending, buckets = cleanBuckets)
    }

    internal fun sanitizeSnapshotForSync(snapshot: AccuracySnapshot): AccuracySnapshot? =
        sanitizeSnapshot(snapshot, floorToUtcHour = true)

    internal fun sanitizeBucketForSync(bucket: AccuracyBucket): AccuracyBucket? = sanitizeBucket(bucket)

    private fun sanitizeSnapshot(snapshot: AccuracySnapshot, floorToUtcHour: Boolean = false): AccuracySnapshot? {
        val model = WeatherModel.fromWireId(snapshot.modelWireId) ?: return null
        if (snapshot.leadHours !in LEAD_HOURS) return null
        if (snapshot.targetEpochMillis <= 0L) return null
        val targetMillis = if (floorToUtcHour) ForecastAligner.floorToHour(snapshot.targetEpochMillis) else snapshot.targetEpochMillis
        if (targetMillis <= 0L) return null
        val temp = snapshot.temperatureC?.takeIf(::isValidTemp)?.let { if (it == 0.0) 0.0 else it }
        val wind = snapshot.windSpeedMs?.takeIf(::isValidWind)?.let { if (it == 0.0) 0.0 else it }
        val precip = snapshot.precipitationMm?.takeIf(::isValidPrecip)?.let { if (it == 0.0) 0.0 else it }
        if (temp == null && wind == null && precip == null) return null
        val clampedRainHours = snapshot.rainHours.coerceIn(1, MAX_SNAPSHOT_RAIN_HOURS)
        val maxRainLookback = MAX_SNAPSHOT_RAIN_HOURS * ForecastAligner.HOUR_MILLIS
        val minRainStart = if (targetMillis < Long.MIN_VALUE + maxRainLookback) Long.MIN_VALUE else targetMillis - maxRainLookback
        val safeRainStart = snapshot.rainStartEpochMillis
            ?.takeIf { it > 0L }
            ?.let { if (floorToUtcHour) ForecastAligner.floorToHour(it) else it }
            ?.takeIf { it in minRainStart..targetMillis && it != targetMillis }
        return snapshot.copy(
            modelWireId = model.wireId,
            targetEpochMillis = targetMillis,
            temperatureC = temp,
            windSpeedMs = wind,
            precipitationMm = precip,
            rainStartEpochMillis = safeRainStart,
            rainHours = clampedRainHours,
        )
    }

    private fun normalizeZero(value: Double): Double = if (value == 0.0) 0.0 else value

    private fun sanitizeBucket(bucket: AccuracyBucket): AccuracyBucket? {
        val model = WeatherModel.fromWireId(bucket.modelWireId) ?: return null
        if (bucket.leadHours !in LEAD_HOURS) return null
        val sampleCount = bucket.sampleCount.coerceIn(0, MAX_BUCKET_SAMPLES)
        if (sampleCount == 0) return null
        val tempCount = bucket.temperatureCount.coerceIn(0, sampleCount)
        val maxTempErrBound = 200.0 * tempCount
        val safeTempCount = if (tempCount > 0 && bucket.temperatureErrorSum.isFinite() && bucket.temperatureErrorSum >= 0.0) tempCount else 0
        val tempErr = if (safeTempCount > 0) {
            normalizeZero(bucket.temperatureErrorSum.coerceIn(0.0, maxTempErrBound))
        } else {
            0.0
        }
        val tempBias = if (safeTempCount > 0 && bucket.temperatureBiasSum.isFinite()) {
            normalizeZero(bucket.temperatureBiasSum.coerceIn(-tempErr, tempErr))
        } else {
            0.0
        }

        val windCount = bucket.windCount.coerceIn(0, sampleCount)
        val maxWindErrBound = 200.0 * windCount
        val safeWindCount = if (windCount > 0 && bucket.windErrorSum.isFinite() && bucket.windErrorSum >= 0.0) windCount else 0
        val windErr = if (safeWindCount > 0) {
            normalizeZero(bucket.windErrorSum.coerceIn(0.0, maxWindErrBound))
        } else {
            0.0
        }
        val windBias = if (safeWindCount > 0 && bucket.windBiasSum.isFinite()) {
            normalizeZero(bucket.windBiasSum.coerceIn(-windErr, windErr))
        } else {
            0.0
        }

        val rainCount = bucket.rainCount.coerceIn(0, sampleCount)
        val rainHits = bucket.rainHits.coerceIn(0, rainCount)
        val rainFalseAlarms = bucket.rainFalseAlarms.coerceIn(0, (rainCount - rainHits).coerceAtLeast(0))

        val relCount = if (bucket.relativeCount > 0 && bucket.relativeScoreSum.isFinite()) {
            bucket.relativeCount.coerceAtMost(sampleCount)
        } else {
            0
        }
        val relSum = if (relCount > 0) {
            val bound = 200.0 * relCount
            normalizeZero(bucket.relativeScoreSum.coerceIn(-bound, bound))
        } else {
            0.0
        }
        val tempRelCount = if (bucket.temperatureRelativeCount > 0 && bucket.temperatureRelativeSum.isFinite()) {
            bucket.temperatureRelativeCount.coerceAtMost(safeTempCount)
        } else {
            0
        }
        val tempRelSum = if (tempRelCount > 0) {
            val bound = 200.0 * tempRelCount
            normalizeZero(bucket.temperatureRelativeSum.coerceIn(-bound, bound))
        } else {
            0.0
        }
        val rainRelCount = if (bucket.rainRelativeCount > 0 && bucket.rainRelativeSum.isFinite()) {
            bucket.rainRelativeCount.coerceAtMost(rainCount)
        } else {
            0
        }
        val rainRelSum = if (rainRelCount > 0) {
            val bound = 200.0 * rainRelCount
            normalizeZero(bucket.rainRelativeSum.coerceIn(-bound, bound))
        } else {
            0.0
        }
        val windRelCount = if (bucket.windRelativeCount > 0 && bucket.windRelativeSum.isFinite()) {
            bucket.windRelativeCount.coerceAtMost(safeWindCount)
        } else {
            0
        }
        val windRelSum = if (windRelCount > 0) {
            val bound = 200.0 * windRelCount
            normalizeZero(bucket.windRelativeSum.coerceIn(-bound, bound))
        } else {
            0.0
        }

        return AccuracyBucket(
            modelWireId = model.wireId,
            utcDay = bucket.utcDay,
            leadHours = bucket.leadHours,
            sampleCount = sampleCount,
            temperatureCount = safeTempCount,
            temperatureErrorSum = tempErr,
            windCount = safeWindCount,
            windErrorSum = windErr,
            rainCount = rainCount,
            rainHits = rainHits,
            relativeCount = relCount,
            relativeScoreSum = relSum,
            temperatureBiasSum = tempBias,
            windBiasSum = windBias,
            rainFalseAlarms = rainFalseAlarms,
            temperatureRelativeCount = tempRelCount,
            temperatureRelativeSum = tempRelSum,
            rainRelativeCount = rainRelCount,
            rainRelativeSum = rainRelSum,
            windRelativeCount = windRelCount,
            windRelativeSum = windRelSum,
            verifiedHoursMask = sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount),
        )
    }

    private fun deduplicatePending(pending: List<AccuracySnapshot>): List<AccuracySnapshot> {
        if (pending.size <= 1) return pending
        val seen = LinkedHashMap<Triple<String, Int, Long>, AccuracySnapshot>(pending.size)
        for (snap in pending) {
            val key = Triple(snap.modelWireId, snap.leadHours, snap.targetEpochMillis)
            if (key !in seen) seen[key] = snap
        }
        return seen.values.toList()
    }

    internal fun prepareBucketsForExport(buckets: List<AccuracyBucket>): List<AccuracyBucket> =
        mergeAndCapBuckets(buckets.mapNotNull(::sanitizeBucket))

    private fun prepareReportBuckets(buckets: List<AccuracyBucket>, nowMillis: Long?): List<AccuracyBucket> {
        val sanitized = if (nowMillis != null) {
            val today = utcDay(nowMillis)
            val firstDay = safeFirstWindowDay(today)
            buckets.mapNotNull { bucket ->
                if (bucket.utcDay !in firstDay..today) return@mapNotNull null
                sanitizeBucket(bucket)
            }
        } else {
            buckets.mapNotNull(::sanitizeBucket)
        }
        return mergeAndCapBuckets(sanitized)
    }

    private fun safeFirstWindowDay(today: Int): Int =
        if (today < Int.MIN_VALUE + (WINDOW_DAYS - 1)) Int.MIN_VALUE else today - WINDOW_DAYS + 1

    private fun decodeHistoryObjectTolerant(root: JsonObject, fallbackCityId: String): AccuracyHistoryFile {
        val version = (root["version"] as? JsonPrimitive)?.intOrNull ?: AccuracyHistoryFile.CURRENT_VERSION
        val cityId = (root["cityId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() } ?: fallbackCityId
        val pending = (root["pending"] as? JsonArray)?.mapNotNull { elem ->
            runCatching { json.decodeFromJsonElement(AccuracySnapshot.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeSnapshotTolerant)
        }.orEmpty()
        val buckets = (root["buckets"] as? JsonArray)?.mapNotNull { elem ->
            runCatching { json.decodeFromJsonElement(AccuracyBucket.serializer(), elem) }.getOrNull()
                ?: (elem as? JsonObject)?.let(::decodeBucketTolerant)
        }.orEmpty()
        return AccuracyHistoryFile(version = version, cityId = cityId, pending = pending, buckets = buckets)
    }

    private fun decodeSnapshotTolerant(obj: JsonObject): AccuracySnapshot? {
        val model = (obj["m"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val lead = (obj["l"] as? JsonPrimitive)?.intOrNull ?: return null
        val target = (obj["t"] as? JsonPrimitive)?.longOrNull ?: return null
        return AccuracySnapshot(
            modelWireId = model,
            leadHours = lead,
            targetEpochMillis = target,
            temperatureC = (obj["c"] as? JsonPrimitive)?.doubleOrNull,
            windSpeedMs = (obj["w"] as? JsonPrimitive)?.doubleOrNull,
            precipitationMm = (obj["p"] as? JsonPrimitive)?.doubleOrNull,
            rainStartEpochMillis = (obj["s"] as? JsonPrimitive)?.longOrNull,
            rainHours = (obj["h"] as? JsonPrimitive)?.intOrNull ?: 1,
        )
    }

    private fun decodeBucketTolerant(obj: JsonObject): AccuracyBucket? {
        val model = (obj["m"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val day = (obj["d"] as? JsonPrimitive)?.intOrNull ?: return null
        val lead = (obj["l"] as? JsonPrimitive)?.intOrNull ?: return null
        val sampleCount = (obj["n"] as? JsonPrimitive)?.intOrNull ?: return null
        return AccuracyBucket(
            modelWireId = model,
            utcDay = day,
            leadHours = lead,
            sampleCount = sampleCount,
            temperatureCount = (obj["cn"] as? JsonPrimitive)?.intOrNull ?: 0,
            temperatureErrorSum = (obj["ce"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            windCount = (obj["wn"] as? JsonPrimitive)?.intOrNull ?: 0,
            windErrorSum = (obj["we"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            rainCount = (obj["rn"] as? JsonPrimitive)?.intOrNull ?: 0,
            rainHits = (obj["rh"] as? JsonPrimitive)?.intOrNull ?: 0,
            relativeCount = (obj["vn"] as? JsonPrimitive)?.intOrNull ?: 0,
            relativeScoreSum = (obj["vs"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            temperatureBiasSum = (obj["cb"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            windBiasSum = (obj["wb"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            rainFalseAlarms = (obj["rf"] as? JsonPrimitive)?.intOrNull ?: 0,
            temperatureRelativeCount = (obj["cv"] as? JsonPrimitive)?.intOrNull ?: 0,
            temperatureRelativeSum = (obj["cs"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            rainRelativeCount = (obj["rv"] as? JsonPrimitive)?.intOrNull ?: 0,
            rainRelativeSum = (obj["rs"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            windRelativeCount = (obj["wv"] as? JsonPrimitive)?.intOrNull ?: 0,
            windRelativeSum = (obj["ws"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            verifiedHoursMask = (obj["hm"] as? JsonPrimitive)?.intOrNull ?: 0,
        )
    }

    private fun salvageTruncatedHistory(raw: String, fallbackCityId: String): AccuracyHistoryFile? {
        val trimmed = raw.trimStart()
        if (!trimmed.startsWith('{')) return null
        val cityId = extractJsonStringField(trimmed, "cityId")?.takeIf { it.isNotBlank() } ?: fallbackCityId
        val pending = extractCompleteObjectsFromArrayField(trimmed, "pending").mapNotNull { objStr ->
            val elem = runCatching { json.parseToJsonElement(objStr) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            val decoded = runCatching { json.decodeFromJsonElement(AccuracySnapshot.serializer(), elem) }.getOrNull()
                ?: decodeSnapshotTolerant(elem)
            decoded?.let(::sanitizeSnapshot)
        }
        val buckets = extractCompleteObjectsFromArrayField(trimmed, "buckets").mapNotNull { objStr ->
            val elem = runCatching { json.parseToJsonElement(objStr) as? JsonObject }.getOrNull() ?: return@mapNotNull null
            val decoded = runCatching { json.decodeFromJsonElement(AccuracyBucket.serializer(), elem) }.getOrNull()
                ?: decodeBucketTolerant(elem)
            decoded?.let(::sanitizeBucket)
        }
        if (pending.isEmpty() && buckets.isEmpty()) return null
        return AccuracyHistoryFile(
            version = AccuracyHistoryFile.CURRENT_VERSION,
            cityId = cityId,
            pending = pending,
            buckets = buckets,
        )
    }

    private fun extractJsonStringField(raw: String, fieldName: String): String? {
        val keyToken = "\"$fieldName\""
        val keyIdx = raw.indexOf(keyToken)
        if (keyIdx < 0) return null
        var i = keyIdx + keyToken.length
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length || raw[i] != ':') return null
        i++
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length || raw[i] != '"') return null
        val start = i
        i++
        var escaped = false
        while (i < raw.length) {
            val ch = raw[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                val literal = raw.substring(start, i + 1)
                return runCatching { (json.parseToJsonElement(literal) as? JsonPrimitive)?.content }.getOrNull()
            }
            i++
        }
        return null
    }

    private fun extractCompleteObjectsFromArrayField(raw: String, fieldName: String): List<String> {
        val keyToken = "\"$fieldName\""
        val keyIdx = raw.indexOf(keyToken)
        if (keyIdx < 0) return emptyList()
        var i = keyIdx + keyToken.length
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length || raw[i] != ':') return emptyList()
        i++
        while (i < raw.length && raw[i].isWhitespace()) i++
        if (i >= raw.length || raw[i] != '[') return emptyList()
        i++
        val results = ArrayList<String>()
        var inString = false
        var escaped = false
        var objDepth = 0
        var objStart = -1
        while (i < raw.length) {
            val ch = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> {
                        if (objDepth == 0) objStart = i
                        objDepth++
                    }
                    '}' -> {
                        if (objDepth > 0) {
                            objDepth--
                            if (objDepth == 0 && objStart >= 0) {
                                results.add(raw.substring(objStart, i + 1))
                                objStart = -1
                            }
                        }
                    }
                    ']' -> if (objDepth == 0) break
                }
            }
            i++
        }
        return results
    }

    private fun mergeAndCapBuckets(buckets: List<AccuracyBucket>): List<AccuracyBucket> {
        if (buckets.isEmpty()) return emptyList()
        val merged = LinkedHashMap<BucketKey, AccuracyBucket>(buckets.size)
        for (bucket in buckets) {
            val key = BucketKey(bucket.modelWireId, bucket.utcDay, bucket.leadHours)
            val existing = merged[key]
            merged[key] = when {
                existing == null -> bucket
                existing.verifiedHoursMask != 0 || bucket.verifiedHoursMask != 0 -> mergeBucket(existing, bucket)
                else -> existing + bucket
            }
        }
        val list = merged.values.toList()
        if (list.size <= MAX_BUCKETS) return list
        return list.sortedWith(
            compareByDescending<AccuracyBucket> { it.utcDay }
                .thenBy { it.modelWireId }
                .thenBy { it.leadHours },
        ).take(MAX_BUCKETS)
    }
}
