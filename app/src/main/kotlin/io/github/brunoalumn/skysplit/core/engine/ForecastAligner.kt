package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.ceil

/**
 * Aligns heterogeneous weather model series (hourly, 3-hourly ECMWF, 6-hourly MET Norway long-range)
 * onto a unified 1-hour UTC epoch-millis grid.
 *
 * Continuous metrics are linearly interpolated across gaps up to [MAX_INTERPOLATION_GAP_MILLIS] (6 h)
 * and never fabricated across larger gaps. Multi-hour precipitation totals are evenly distributed across
 * the covered hours while retaining [ForecastPoint.precipitationStepHours] and
 * [ForecastPoint.precipitationStepTotalMm] for accurate rain detection.
 */
object ForecastAligner {
    const val HOUR_MILLIS: Long = 3_600_000L
    const val DAY_MILLIS: Long = 86_400_000L

    /** Beyond 6 hours, interpolation would fabricate weather rather than bridge model steps. */
    const val MAX_INTERPOLATION_GAP_MILLIS: Long = 6L * HOUR_MILLIS

    /** Hard cap on multi-hour precipitation step spans to prevent overflow from malformed data. */
    const val MAX_PRECIP_STEP_HOURS: Int = 24

    /**
     * Floors [epochMillis] to the start of its UTC hour.
     */
    fun floorToHour(epochMillis: Long): Long {
        return epochMillis.floorDiv(HOUR_MILLIS) * HOUR_MILLIS
    }

    /**
     * Rounds [epochMillis] to the nearest UTC hour (half-up).
     */
    fun roundToClosestHour(epochMillis: Long): Long {
        return floorToHour(epochMillis + HOUR_MILLIS / 2L)
    }

    /**
     * Builds an hourly UTC grid starting at the current hour containing [nowMillis].
     */
    fun buildHourlyGrid(nowMillis: Long, hours: Int): LongArray {
        val count = hours.coerceAtLeast(0)
        val start = floorToHour(nowMillis)
        return LongArray(count) { index -> start + index * HOUR_MILLIS }
    }

    /**
     * Builds an hourly UTC grid from the current hour through the end of the local day
     * [daysAfterToday] days after today in [timeZone] (e.g. `daysAfterToday = 6` covers 7 local days).
     *
     * Resolves the target local midnight to the **earliest** valid UTC instant of that local calendar
     * day (matching Swift `Calendar.startOfDay(for:)`) across spring-forward and fall-back midnight-DST
     * transitions (e.g. `America/Santiago`, `America/Havana`).
     */
    fun buildLocalDaysGrid(nowMillis: Long, daysAfterToday: Int, timeZone: TimeZone): LongArray {
        val start = floorToHour(nowMillis)
        val nowCal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
        }
        val utcDayCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                nowCal.get(Calendar.YEAR),
                nowCal.get(Calendar.MONTH),
                nowCal.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0,
            )
            add(Calendar.DAY_OF_YEAR, daysAfterToday.coerceAtLeast(0) + 1)
        }
        val endMillis = startOfLocalDayMillis(
            year = utcDayCal.get(Calendar.YEAR),
            month = utcDayCal.get(Calendar.MONTH),
            dayOfMonth = utcDayCal.get(Calendar.DAY_OF_MONTH),
            timeZone = timeZone,
        )
        val spanHours = ceil((endMillis - start).toDouble() / HOUR_MILLIS.toDouble()).toInt().coerceAtLeast(0)
        return LongArray(spanHours) { index -> start + index * HOUR_MILLIS }
    }

    internal fun startOfLocalDayMillis(
        year: Int,
        month: Int,
        dayOfMonth: Int,
        timeZone: TimeZone,
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month, dayOfMonth, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var candidate = cal.timeInMillis
        val dstStep = timeZone.dstSavings.takeIf { it > 0 }?.toLong() ?: HOUR_MILLIS
        val probe = Calendar.getInstance(timeZone)
        // On fall-back midnight DST transitions where 00:00 occurs twice, Java Calendar may pick
        // the second (standard-time) midnight. Step back if an earlier instant belongs to the same local day.
        val earlier = candidate - dstStep
        probe.timeInMillis = earlier
        if (probe.get(Calendar.YEAR) == year &&
            probe.get(Calendar.MONTH) == month &&
            probe.get(Calendar.DAY_OF_MONTH) == dayOfMonth
        ) {
            candidate = earlier
        }
        return candidate
    }

    private val VALID_TIME_ZONE_IDS: Set<String> by lazy {
        TimeZone.getAvailableIDs().toHashSet()
    }

    private val FIXED_OFFSET_TZ_REGEX = Regex("^(?:UTC|GMT)([+-])(\\d{1,2})(?::?(\\d{2}))?$", RegexOption.IGNORE_CASE)

    /**
     * Parses validated fixed-offset timezone IDs (`UTC+05:30`, `GMT-0400`, `GMT+5`) into a canonical `GMT±HH:MM`
     * ID accepted by `TimeZone.getTimeZone`, rejecting out-of-range offsets (> 14:00 or minutes >= 60).
     */
    internal fun normalizeFixedOffsetTimeZoneId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.equals("UTC", ignoreCase = true) || trimmed.equals("GMT", ignoreCase = true)) {
            return "UTC"
        }
        val match = FIXED_OFFSET_TZ_REGEX.matchEntire(trimmed) ?: return null
        val sign = match.groupValues[1]
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        if (hours > 14 || minutes >= 60) return null
        if (hours == 14 && minutes > 0) return null
        return String.format(java.util.Locale.US, "GMT%s%02d:%02d", sign, hours, minutes)
    }

    /** Returns true for recognized IANA timezone IDs and validated fixed offsets (`UTC±HH:MM` / `GMT±HH:MM`). */
    fun isValidTimeZoneId(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return trimmed in VALID_TIME_ZONE_IDS || normalizeFixedOffsetTimeZoneId(trimmed) != null
    }

    /**
     * Resolves a city's timezone ID cleanly, falling back to UTC if blank or unrecognized.
     */
    fun resolveTimeZone(timeZoneId: String?): TimeZone {
        val raw = timeZoneId?.trim().orEmpty()
        if (raw.isEmpty()) return TimeZone.getTimeZone("UTC")
        normalizeFixedOffsetTimeZoneId(raw)?.let { fixed ->
            return TimeZone.getTimeZone(fixed)
        }
        if (raw in VALID_TIME_ZONE_IDS) {
            return TimeZone.getTimeZone(raw)
        }
        return TimeZone.getTimeZone("UTC")
    }

    /**
     * Aligns [forecast] onto [gridMillis]. Hours outside the model's coverage or across >6 h gaps are null.
     */
    fun align(forecast: ModelForecast, gridMillis: LongArray): Array<ForecastPoint?> {
        return align(forecast.points, gridMillis)
    }

    /**
     * Aligns raw [points] onto [gridMillis]. Zero-copy when [points] is already ordered by epochMillis.
     */
    fun align(points: List<ForecastPoint>, gridMillis: LongArray): Array<ForecastPoint?> {
        val size = gridMillis.size
        if (size == 0) return emptyArray()
        if (points.isEmpty()) return arrayOfNulls(size)

        val ordered = if (isStrictlyIncreasing(points)) points else sortAndDeduplicate(points)
        val pointCount = ordered.size
        val result = arrayOfNulls<ForecastPoint>(size)
        var cursor = -1
        var lastPrecipCursor = -1

        for (i in 0 until size) {
            val time = gridMillis[i]
            while (cursor + 1 < pointCount && ordered[cursor + 1].epochMillis <= time) {
                cursor++
                val candidate = ordered[cursor]
                if (candidate.precipitationMm != null || candidate.precipitationProbabilityPct != null) {
                    lastPrecipCursor = cursor
                }
            }

            val prev = if (cursor >= 0) ordered[cursor] else null
            val next = if (cursor + 1 < pointCount) ordered[cursor + 1] else null

            fun Double?.sanitizedIn(min: Double, max: Double): Double? =
                this?.takeIf { it.isFinite() && it in min..max }
            fun Double?.sanitizedNonNeg(max: Double): Double? =
                this?.takeIf { it.isFinite() && it >= -1e-6 && it <= max }?.coerceAtLeast(0.0)
            fun Double?.sanitizedPct(): Double? =
                this?.takeIf { it.isFinite() && it >= -1e-6 }?.coerceIn(0.0, 100.0)

            val temp = interpolateScalar(
                time, prev, next,
                prev?.temperatureC.sanitizedIn(-100.0, 70.0),
                next?.temperatureC.sanitizedIn(-100.0, 70.0),
            )
            val apparent = interpolateScalar(
                time, prev, next,
                prev?.apparentTemperatureC.sanitizedIn(-120.0, 80.0),
                next?.apparentTemperatureC.sanitizedIn(-120.0, 80.0),
            )
            val dewPoint = interpolateScalar(
                time, prev, next,
                prev?.dewPointC.sanitizedIn(-120.0, 70.0),
                next?.dewPointC.sanitizedIn(-120.0, 70.0),
            )
            val wind = interpolateScalar(
                time, prev, next,
                prev?.windSpeedMs.sanitizedNonNeg(150.0),
                next?.windSpeedMs.sanitizedNonNeg(150.0),
            )?.coerceAtLeast(0.0)
            val gusts = interpolateScalar(
                time, prev, next,
                prev?.windGustsMs.sanitizedNonNeg(150.0),
                next?.windGustsMs.sanitizedNonNeg(150.0),
            )?.coerceAtLeast(0.0)
            val windDir = interpolateDirection(time, prev, next)
            val clouds = interpolateScalar(
                time, prev, next,
                prev?.cloudCoverPct.sanitizedPct(),
                next?.cloudCoverPct.sanitizedPct(),
            )?.coerceIn(0.0, 100.0)
            val humidity = interpolateScalar(
                time, prev, next,
                prev?.humidityPct.sanitizedPct(),
                next?.humidityPct.sanitizedPct(),
            )?.coerceIn(0.0, 100.0)
            val pressure = interpolateScalar(
                time, prev, next,
                prev?.pressureHpa.sanitizedIn(800.0, 1100.0),
                next?.pressureHpa.sanitizedIn(800.0, 1100.0),
            )
            val uv = interpolateScalar(
                time, prev, next,
                prev?.uvIndex.sanitizedNonNeg(30.0),
                next?.uvIndex.sanitizedNonNeg(30.0),
            )?.coerceAtLeast(0.0)

            val hourEnd = time + HOUR_MILLIS
            var precipAccum = 0.0
            var coveredMillis = 0L
            var maxProb: Double? = null
            var bestStepHours = 1
            var bestStepTotal: Double? = null
            var bestStepStart: Long? = null

            fun accumulateIndex(idx: Int) {
                if (idx < 0 || idx >= pointCount) return
                val pt = ordered[idx]
                val nextPt = if (idx + 1 < pointCount) ordered[idx + 1] else null
                val periodEnd = effectivePrecipitationEnd(pt, nextPt)
                if (pt.epochMillis >= hourEnd || periodEnd <= time) return

                val prob = pt.precipitationProbabilityPct
                    ?.takeIf { it.isFinite() && it >= -1e-6 }
                    ?.coerceIn(0.0, 100.0)
                if (prob != null && (maxProb == null || prob > maxProb!!)) {
                    maxProb = prob
                }

                val amount = pt.precipitationMm?.takeIf { it.isFinite() && it >= 0.0 && it <= 1000.0 }
                if (amount != null) {
                    val overlapStart = if (pt.epochMillis > time) pt.epochMillis else time
                    val overlapEnd = if (periodEnd < hourEnd) periodEnd else hourEnd
                    val overlap = overlapEnd - overlapStart
                    val periodDuration = periodEnd - pt.epochMillis
                    if (overlap > 0L && periodDuration > 0L) {
                        val contribution = amount * overlap.toDouble() / periodDuration.toDouble()
                        if (contribution.isFinite()) {
                            precipAccum += contribution
                            coveredMillis += overlap
                        }
                    }

                    val stepHours = pt.precipitationStepHours.coerceIn(1, MAX_PRECIP_STEP_HOURS)
                    val stepTotal = pt.precipitationStepTotalMm?.takeIf { it.isFinite() && it >= 0.0 && it <= 1000.0 }
                        ?: if (stepHours > 1) amount else null
                    if (stepHours > 1 && stepTotal != null) {
                        if (bestStepTotal == null || stepTotal > bestStepTotal!!) {
                            bestStepHours = stepHours
                            bestStepTotal = stepTotal
                            bestStepStart = pt.precipitationStepStartMillis
                        }
                    }
                }
            }

            // At most two non-overlapping precipitation intervals can intersect [time, time + 1h).
            // Also check lastPrecipCursor when an intermediate non-precip point sits inside an active multi-hour step.
            val primaryIdx = if (cursor >= 0 && ordered[cursor].precipitationMm == null && ordered[cursor].precipitationProbabilityPct == null && lastPrecipCursor >= 0) {
                lastPrecipCursor
            } else {
                cursor
            }
            accumulateIndex(primaryIdx)
            if (cursor + 1 != primaryIdx) {
                accumulateIndex(cursor + 1)
            }

            val precip = if (coveredMillis * 2L >= HOUR_MILLIS && precipAccum.isFinite()) precipAccum else null
            val weatherCode = resolveWeatherCode(time, prev, next)

            if (
                temp != null ||
                apparent != null ||
                dewPoint != null ||
                wind != null ||
                gusts != null ||
                windDir != null ||
                precip != null ||
                maxProb != null ||
                clouds != null ||
                humidity != null ||
                pressure != null ||
                uv != null ||
                weatherCode != null
            ) {
                result[i] = ForecastPoint(
                    epochMillis = time,
                    temperatureC = temp,
                    apparentTemperatureC = apparent,
                    dewPointC = dewPoint,
                    windSpeedMs = wind,
                    windGustsMs = gusts,
                    windDirectionDeg = windDir,
                    precipitationMm = precip,
                    precipitationProbabilityPct = maxProb,
                    cloudCoverPct = clouds,
                    humidityPct = humidity,
                    pressureHpa = pressure,
                    uvIndex = uv,
                    weatherCode = weatherCode,
                    precipitationStepHours = if (precip != null) bestStepHours else 1,
                    precipitationStepTotalMm = if (precip != null) bestStepTotal else null,
                    precipitationStepStartMillis = if (precip != null) bestStepStart else null,
                )
            }
        }
        return result
    }

    /**
     * Groups grid indices into local-time blocks of [stepHours] (e.g., 24 for local calendar days,
     * 3 for 00:00/03:00/06:00... matrix columns), safely handling DST transitions.
     */
    fun localBlocks(gridMillis: LongArray, stepHours: Int, timeZone: TimeZone): List<IntRange> {
        require(stepHours > 0) { "stepHours must be positive" }
        val size = gridMillis.size
        if (size == 0) return emptyList()

        val calendar = Calendar.getInstance(timeZone)
        fun blockKey(index: Int): Long {
            calendar.timeInMillis = gridMillis[index]
            val year = calendar.get(Calendar.YEAR).toLong()
            val dayOfYear = calendar.get(Calendar.DAY_OF_YEAR).toLong()
            val bucket = (calendar.get(Calendar.HOUR_OF_DAY) / stepHours).toLong()
            return (year * 400L + dayOfYear) * 32L + bucket
        }

        val blocks = ArrayList<IntRange>((size / stepHours) + 2)
        var blockStart = 0
        var currentKey = blockKey(0)
        for (i in 1 until size) {
            val nextKey = blockKey(i)
            if (stepHours == 1 || nextKey != currentKey) {
                blocks.add(blockStart until i)
                blockStart = i
                currentKey = nextKey
            }
        }
        blocks.add(blockStart until size)
        return blocks
    }

    /**
     * Euclidean modulo for a positive [divisor]: always returns a finite value strictly in `[0.0, divisor)`.
     */
    fun positiveMod(value: Double, divisor: Double): Double {
        if (!value.isFinite() || !divisor.isFinite() || divisor <= 0.0) return 0.0
        val rem = value % divisor
        val shifted = if (rem < 0.0) rem + divisor else rem
        return if (shifted >= divisor || shifted == 0.0) 0.0 else shifted
    }

    private fun isStrictlyIncreasing(points: List<ForecastPoint>): Boolean {
        for (i in 1 until points.size) {
            if (points[i].epochMillis <= points[i - 1].epochMillis) return false
        }
        return true
    }

    private fun sortAndDeduplicate(points: List<ForecastPoint>): List<ForecastPoint> {
        val sorted = points.sortedBy { it.epochMillis }
        val merged = ArrayList<ForecastPoint>(sorted.size)
        for (pt in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.epochMillis == pt.epochMillis) {
                merged[merged.lastIndex] = ForecastPoint(
                    epochMillis = pt.epochMillis,
                    temperatureC = pt.temperatureC ?: prev.temperatureC,
                    apparentTemperatureC = pt.apparentTemperatureC ?: prev.apparentTemperatureC,
                    dewPointC = pt.dewPointC ?: prev.dewPointC,
                    windSpeedMs = pt.windSpeedMs ?: prev.windSpeedMs,
                    windGustsMs = pt.windGustsMs ?: prev.windGustsMs,
                    windDirectionDeg = pt.windDirectionDeg ?: prev.windDirectionDeg,
                    precipitationMm = pt.precipitationMm ?: prev.precipitationMm,
                    precipitationProbabilityPct = pt.precipitationProbabilityPct ?: prev.precipitationProbabilityPct,
                    cloudCoverPct = pt.cloudCoverPct ?: prev.cloudCoverPct,
                    humidityPct = pt.humidityPct ?: prev.humidityPct,
                    pressureHpa = pt.pressureHpa ?: prev.pressureHpa,
                    uvIndex = pt.uvIndex ?: prev.uvIndex,
                    weatherCode = pt.weatherCode ?: prev.weatherCode,
                    precipitationStepHours = if (pt.precipitationMm != null) pt.precipitationStepHours else prev.precipitationStepHours,
                    precipitationStepTotalMm = if (pt.precipitationMm != null) pt.precipitationStepTotalMm else prev.precipitationStepTotalMm,
                    precipitationStepStartMillis = if (pt.precipitationMm != null) pt.precipitationStepStartMillis else prev.precipitationStepStartMillis,
                )
            } else {
                merged.add(pt)
            }
        }
        return merged
    }

    private fun interpolateScalar(
        time: Long,
        prev: ForecastPoint?,
        next: ForecastPoint?,
        from: Double?,
        to: Double?,
    ): Double? {
        if (prev == null || from == null || !from.isFinite()) return null
        if (prev.epochMillis == time) return from
        if (next == null || to == null || !to.isFinite()) return null
        val gap = next.epochMillis - prev.epochMillis
        if (gap <= 0L || gap > MAX_INTERPOLATION_GAP_MILLIS) return null
        val fraction = (time - prev.epochMillis).toDouble() / gap.toDouble()
        val interpolated = from + (to - from) * fraction
        return interpolated.takeIf { it.isFinite() }
    }

    /**
     * Shortest-arc circular interpolation: halfway between 350° and 10° is 0°, not 180°.
     */
    private fun interpolateDirection(
        time: Long,
        prev: ForecastPoint?,
        next: ForecastPoint?,
    ): Double? {
        val from = prev?.windDirectionDeg?.takeIf { it.isFinite() } ?: return null
        if (prev.epochMillis == time) return positiveMod(from, 360.0)
        val to = next?.windDirectionDeg?.takeIf { it.isFinite() } ?: return null
        val gap = next.epochMillis - prev.epochMillis
        if (gap <= 0L || gap > MAX_INTERPOLATION_GAP_MILLIS) return null
        val delta = positiveMod(positiveMod(to - from, 360.0) + 540.0, 360.0) - 180.0
        val fraction = (time - prev.epochMillis).toDouble() / gap.toDouble()
        return positiveMod(from + delta * fraction, 360.0)
    }

    private fun effectivePrecipitationEnd(point: ForecastPoint, nextPoint: ForecastPoint?): Long {
        // Pre-spread Open-Meteo slots carry step metadata (precipitationStepStartMillis) while each point's
        // precipitationMm is already a 1-hour slice; never stretch them across 3h or fabricate tail hours.
        if (point.precipitationStepStartMillis != null) {
            val oneHourEnd = point.epochMillis + HOUR_MILLIS
            return if (nextPoint != null && nextPoint.epochMillis > point.epochMillis && nextPoint.epochMillis < oneHourEnd) {
                nextPoint.epochMillis
            } else {
                oneHourEnd
            }
        }
        val stepHours = point.precipitationStepHours.coerceIn(1, MAX_PRECIP_STEP_HOURS)
        val naturalEnd = point.epochMillis + stepHours * HOUR_MILLIS
        // If points are already pre-spread onto hourly timestamps while carrying stepTotal metadata,
        // clamp to the next point so overlapping hourly points are never double-counted.
        if (
            nextPoint != null &&
            nextPoint.epochMillis > point.epochMillis &&
            nextPoint.epochMillis < naturalEnd &&
            point.precipitationStepTotalMm != null
        ) {
            return nextPoint.epochMillis
        }
        return naturalEnd
    }

    private fun resolveWeatherCode(time: Long, prev: ForecastPoint?, next: ForecastPoint?): Int? {
        fun validCode(code: Int?): Int? = code?.takeIf { it in 0..99 }
        if (prev != null && prev.epochMillis == time) return validCode(prev.weatherCode)
        val prevCode = validCode(prev?.weatherCode)
        if (prev != null && prevCode != null && next != null) {
            val gap = next.epochMillis - prev.epochMillis
            if (gap in 1L..MAX_INTERPOLATION_GAP_MILLIS) {
                val distPrev = time - prev.epochMillis
                val distNext = next.epochMillis - time
                val nextCode = validCode(next.weatherCode)
                return if (distNext < distPrev && nextCode != null) nextCode else prevCode
            }
        }
        if (prev != null && prevCode != null) {
            val durationHours = if (prev.precipitationStepStartMillis != null) {
                1
            } else {
                prev.precipitationStepHours.coerceIn(1, MAX_PRECIP_STEP_HOURS)
            }
            val stepEnd = prev.epochMillis + durationHours * HOUR_MILLIS
            if (time < stepEnd) return prevCode
        }
        return null
    }
}
