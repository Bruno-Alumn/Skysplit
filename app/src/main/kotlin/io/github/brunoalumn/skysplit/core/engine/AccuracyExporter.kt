package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.AccuracySummary
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class AccuracyExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
) {
    CSV(extension = "csv", mimeType = "text/csv", label = "CSV"),
    JSON(extension = "json", mimeType = "application/json", label = "JSON"),
}

@Serializable
data class AccuracyExportCity(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val timeZone: String,
)

@Serializable
data class AccuracyExportLead(
    val leadHours: Int,
    val sampleCount: Int,
    val score: Double?,
)

@Serializable
data class AccuracyExportModel(
    val modelId: String,
    val displayName: String,
    val rank: Int?,
    val sampleCount: Int,
    val overallScore: Double,
    val temperatureScore: Double?,
    val rainScore: Double?,
    val windScore: Double?,
    val temperatureMaeC: Double?,
    val temperatureBiasC: Double?,
    val windMaeMs: Double?,
    val windBiasMs: Double?,
    val rainHitRatePct: Double?,
    val tendency: String?,
    val leads: List<AccuracyExportLead>,
)

@Serializable
data class AccuracyExportBucket(
    val utcDate: String,
    val modelId: String,
    val leadHours: Int,
    val sampleCount: Int,
    val temperatureCount: Int,
    val temperatureMaeC: Double?,
    val temperatureBiasC: Double?,
    val windCount: Int,
    val windMaeMs: Double?,
    val windBiasMs: Double?,
    val rainCount: Int,
    val rainHits: Int,
    val rainFalseAlarms: Int,
    val rainHitRatePct: Double?,
)

@Serializable
data class AccuracyExportPayload(
    val schemaVersion: Int = 1,
    val exportedAtUtc: String,
    val city: AccuracyExportCity?,
    val windowDays: Int,
    val selectedMetric: String,
    val pendingSnapshots: Int,
    val models: List<AccuracyExportModel>,
    val dailyBuckets: List<AccuracyExportBucket>,
)

/**
 * Pure, dependency-free RFC-4180 CSV and structured JSON serializer for per-city forecast
 * accuracy verification records. Schema-identical to `mac-companion/Sources/Core/AccuracyExporter.swift`.
 */
object AccuracyExporter {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = true
    }

    private const val CSV_HEADER =
        "record_type,city,window_days,model_id,model_name,utc_date,lead_hours,rank," +
            "sample_count,overall_score,temp_score,rain_score,wind_score," +
            "temp_mae_c,temp_bias_c,wind_mae_ms,wind_bias_ms,rain_hit_rate_pct,rain_false_alarms,tendency"

    // Pure numeric CSV columns (indices matching CSV_HEADER) may legitimately start with '-' (negative bias).
    private val NUMERIC_COLUMN_INDICES: Set<Int> = setOf(2, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18)
    private val SIGNED_NUMBER_REGEX = Regex("""^-?\d+(?:\.\d+)?$""")
    private val COMBINING_DIACRITICS_REGEX = Regex("""\p{M}+""")

    private val utcDateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    private val isoUtcFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    fun suggestedFilename(
        cityName: String,
        format: AccuracyExportFormat,
        exportedAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val folded = Normalizer.normalize(cityName, Normalizer.Form.NFKD)
            .replace(COMBINING_DIACRITICS_REGEX, "")
        val slug = folded
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(36)
            .trimEnd('-')
            .ifBlank { "city" }
        val date = formatUtcDate(exportedAtMillis)
        return "skysplit-accuracy-$slug-$date.${format.extension}"
    }

    fun exportCsv(
        city: City?,
        summary: AccuracySummary,
        history: AccuracyHistoryFile,
    ): String {
        val cityLabel = city?.name?.ifBlank { summary.cityName } ?: summary.cityName
        val windowDays = summary.windowDays.toString()
        val sb = StringBuilder(2048)
        sb.append(CSV_HEADER).append("\r\n")

        for (score in summary.scores) {
            appendCsvRow(
                sb,
                listOf(
                    "model_summary",
                    cityLabel,
                    windowDays,
                    score.model.wireId,
                    score.model.displayName,
                    "",
                    "",
                    score.rank?.toString().orEmpty(),
                    score.sampleCount.toString(),
                    fmt(score.overallScore, 2),
                    fmt(score.temperatureScore, 2),
                    fmt(score.rainScore, 2),
                    fmt(score.windScore, 2),
                    fmt(score.temperatureMaeC, 3),
                    fmt(score.temperatureBiasC, 3),
                    fmt(score.windMaeMs, 3),
                    fmt(score.windBiasMs, 3),
                    fmt(score.rainHitRatePct, 2),
                    "",
                    score.tendencyLabel.orEmpty(),
                ),
            )
            for (lead in score.leadScores) {
                appendCsvRow(
                    sb,
                    listOf(
                        "lead_summary",
                        cityLabel,
                        windowDays,
                        score.model.wireId,
                        score.model.displayName,
                        "",
                        lead.leadHours.toString(),
                        "",
                        lead.sampleCount.toString(),
                        fmt(lead.score, 2),
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                    ),
                )
            }
        }

        val sortedBuckets = AccuracyEngine.prepareBucketsForExport(history.buckets).sortedWith(
            compareBy<AccuracyBucket> { it.utcDay }
                .thenBy { it.modelWireId }
                .thenBy { it.leadHours },
        )
        for (bucket in sortedBuckets) {
            val modelName = WeatherModel.fromWireId(bucket.modelWireId)?.displayName ?: bucket.modelWireId
            val tempMae = if (bucket.temperatureCount > 0) bucket.temperatureErrorSum / bucket.temperatureCount else null
            val tempBias = if (bucket.temperatureCount > 0) bucket.temperatureBiasSum / bucket.temperatureCount else null
            val windMae = if (bucket.windCount > 0) bucket.windErrorSum / bucket.windCount else null
            val windBias = if (bucket.windCount > 0) bucket.windBiasSum / bucket.windCount else null
            val clampedRainCount = bucket.rainCount.coerceAtLeast(0)
            val clampedRainHits = bucket.rainHits.coerceIn(0, clampedRainCount)
            val clampedRainFalseAlarms = bucket.rainFalseAlarms.coerceIn(0, (clampedRainCount - clampedRainHits).coerceAtLeast(0))
            val rainHit = if (clampedRainCount > 0) {
                (clampedRainHits * 100.0) / clampedRainCount
            } else {
                null
            }

            appendCsvRow(
                sb,
                listOf(
                    "daily_bucket",
                    cityLabel,
                    windowDays,
                    bucket.modelWireId,
                    modelName,
                    formatUtcDay(bucket.utcDay),
                    bucket.leadHours.toString(),
                    "",
                    bucket.sampleCount.coerceAtLeast(0).toString(),
                    "",
                    "",
                    "",
                    "",
                    fmt(tempMae, 3),
                    fmt(tempBias, 3),
                    fmt(windMae, 3),
                    fmt(windBias, 3),
                    fmt(rainHit, 2),
                    if (clampedRainCount > 0) clampedRainFalseAlarms.toString() else "",
                    "",
                ),
            )
        }

        return sb.toString()
    }

    fun exportJson(
        city: City?,
        summary: AccuracySummary,
        history: AccuracyHistoryFile,
        selectedMetric: AccuracyMetric = AccuracyMetric.OVERALL,
        exportedAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val exportCity = city?.let {
            AccuracyExportCity(
                id = it.id,
                name = it.name,
                latitude = if (it.latitude.isFinite()) it.latitude else 0.0,
                longitude = if (it.longitude.isFinite()) it.longitude else 0.0,
                timeZone = it.timeZoneId,
            )
        }
        val models = summary.scores.map { score ->
            AccuracyExportModel(
                modelId = score.model.wireId,
                displayName = score.model.displayName,
                rank = score.rank,
                sampleCount = score.sampleCount,
                overallScore = roundToOrNull(score.overallScore, 2) ?: 0.0,
                temperatureScore = roundToOrNull(score.temperatureScore, 2),
                rainScore = roundToOrNull(score.rainScore, 2),
                windScore = roundToOrNull(score.windScore, 2),
                temperatureMaeC = roundToOrNull(score.temperatureMaeC, 3),
                temperatureBiasC = roundToOrNull(score.temperatureBiasC, 3),
                windMaeMs = roundToOrNull(score.windMaeMs, 3),
                windBiasMs = roundToOrNull(score.windBiasMs, 3),
                rainHitRatePct = roundToOrNull(score.rainHitRatePct, 2),
                tendency = score.tendencyLabel,
                leads = score.leadScores.map { lead ->
                    AccuracyExportLead(
                        leadHours = lead.leadHours,
                        sampleCount = lead.sampleCount,
                        score = roundToOrNull(lead.score, 2),
                    )
                },
            )
        }
        val buckets = AccuracyEngine.prepareBucketsForExport(history.buckets)
            .sortedWith(
                compareBy<AccuracyBucket> { it.utcDay }
                    .thenBy { it.modelWireId }
                    .thenBy { it.leadHours },
            )
            .map { bucket ->
                AccuracyExportBucket(
                    utcDate = formatUtcDay(bucket.utcDay),
                    modelId = bucket.modelWireId,
                    leadHours = bucket.leadHours,
                    sampleCount = bucket.sampleCount.coerceAtLeast(0),
                    temperatureCount = bucket.temperatureCount.coerceAtLeast(0),
                    temperatureMaeC = if (bucket.temperatureCount > 0) roundToOrNull(bucket.temperatureErrorSum / bucket.temperatureCount, 3) else null,
                    temperatureBiasC = if (bucket.temperatureCount > 0) roundToOrNull(bucket.temperatureBiasSum / bucket.temperatureCount, 3) else null,
                    windCount = bucket.windCount.coerceAtLeast(0),
                    windMaeMs = if (bucket.windCount > 0) roundToOrNull(bucket.windErrorSum / bucket.windCount, 3) else null,
                    windBiasMs = if (bucket.windCount > 0) roundToOrNull(bucket.windBiasSum / bucket.windCount, 3) else null,
                    rainCount = bucket.rainCount.coerceAtLeast(0),
                    rainHits = bucket.rainHits.coerceIn(0, bucket.rainCount.coerceAtLeast(0)),
                    rainFalseAlarms = bucket.rainFalseAlarms.coerceIn(
                        0,
                        (bucket.rainCount.coerceAtLeast(0) - bucket.rainHits.coerceIn(0, bucket.rainCount.coerceAtLeast(0))).coerceAtLeast(0),
                    ),
                    rainHitRatePct = if (bucket.rainCount > 0) {
                        roundToOrNull(bucket.rainHits.coerceIn(0, bucket.rainCount) * 100.0 / bucket.rainCount, 2)
                    } else {
                        null
                    },
                )
            }

        val payload = AccuracyExportPayload(
            schemaVersion = 1,
            exportedAtUtc = formatIsoUtc(exportedAtMillis),
            city = exportCity,
            windowDays = summary.windowDays,
            selectedMetric = selectedMetric.name.lowercase(Locale.US),
            pendingSnapshots = history.pending.size,
            models = models,
            dailyBuckets = buckets,
        )
        return prettyJson.encodeToString(AccuracyExportPayload.serializer(), payload)
    }

    internal fun escapeCsvField(value: String, allowSignedNumber: Boolean = false): String {
        val sanitized = neutralizeFormulaInjection(value, allowSignedNumber)
        val needsQuoting = sanitized.indexOfAny(charArrayOf(',', '"', '\n', '\r')) >= 0
        if (!needsQuoting) return sanitized
        return "\"${sanitized.replace("\"", "\"\"")}\""
    }

    private fun neutralizeFormulaInjection(value: String, allowSignedNumber: Boolean): String {
        if (value.isEmpty()) return value
        if (allowSignedNumber && SIGNED_NUMBER_REGEX.matches(value)) return value
        for (ch in value) {
            if (isIgnorableLeadingChar(ch)) {
                if (ch == '\t' || ch == '\r' || ch == '\n' || ch == '\u000B' || ch == '\u000C') {
                    return "'$value"
                }
                continue
            }
            return if (ch == '=' || ch == '+' || ch == '-' || ch == '@') {
                "'$value"
            } else {
                value
            }
        }
        return value
    }

    private fun isIgnorableLeadingChar(ch: Char): Boolean =
        ch.isWhitespace() ||
            Character.isSpaceChar(ch) ||
            Character.isISOControl(ch) ||
            Character.getType(ch) == Character.FORMAT.toInt()

    private fun appendCsvRow(sb: StringBuilder, fields: List<String>) {
        for (i in fields.indices) {
            if (i > 0) sb.append(',')
            sb.append(escapeCsvField(fields[i], allowSignedNumber = i in NUMERIC_COLUMN_INDICES))
        }
        sb.append("\r\n")
    }

    private fun fmt(value: Double?, decimals: Int): String {
        if (value == null || !value.isFinite()) return ""
        val rounded = roundToOrNull(value, decimals) ?: return ""
        return String.format(Locale.US, "%.${decimals}f", rounded)
    }

    private fun roundToOrNull(value: Double?, decimals: Int): Double? {
        if (value == null || !value.isFinite()) return null
        var scale = 1.0
        repeat(decimals) { scale *= 10.0 }
        val scaled = value * scale
        if (!scaled.isFinite()) return null
        val rounded = kotlin.math.round(scaled) / scale
        if (!rounded.isFinite()) return null
        return if (rounded == 0.0) 0.0 else rounded
    }

    private fun formatUtcDay(utcDay: Int): String =
        formatUtcDate(utcDay.toLong() * ForecastAligner.DAY_MILLIS)

    private fun formatUtcDate(epochMillis: Long): String {
        return utcDateFormat.get()!!.format(Date(epochMillis))
    }

    private fun formatIsoUtc(epochMillis: Long): String {
        return isoUtcFormat.get()!!.format(Date(epochMillis))
    }
}
