package io.github.brunoalumn.skysplit.core.engine

import io.github.brunoalumn.skysplit.core.model.AccuracyMetric
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.TempUnit
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.core.model.WindUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class AccuracyEngineTest {
    private val baseUtc = 1_797_940_800_000L // 2026-12-22T12:00:00Z
    private val hourMs = ForecastAligner.HOUR_MILLIS

    @Test
    fun `captures 6h 12h 24h snapshots without duplicates and ignores stale forecasts`() {
        val fresh = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = baseUtc,
            points = (0..30).map { h ->
                ForecastPoint(
                    epochMillis = baseUtc + h * hourMs,
                    temperatureC = 15.0 + h * 0.1,
                    windSpeedMs = 4.0,
                    precipitationMm = 0.0,
                )
            },
        )
        val stale = fresh.copy(
            model = WeatherModel.GFS,
            fetchedAtMillis = baseUtc - 4 * hourMs,
        )

        var history = AccuracyHistoryFile(cityId = "lisbon")
        history = AccuracyEngine.capture(history, listOf(fresh, stale), nowMillis = baseUtc)
        assertEquals(3, history.pending.size)
        assertEquals(listOf(6, 12, 24), history.pending.map { it.leadHours })

        // Re-capturing within the same hour must not create duplicate snapshots
        history = AccuracyEngine.capture(history, listOf(fresh), nowMillis = baseUtc + 15 * 60_000L)
        assertEquals(3, history.pending.size)
    }

    @Test
    fun `verifies snapshots, enforces 6-check rank minimum and 12-check 5pt leader rule`() {
        var history = AccuracyHistoryFile(cityId = "lisbon")
        val totalHours = 20

        // Simulate hourly captures & verifications: ECMWF is spot-on, GFS is 2°C too warm and 2 m/s too windy
        for (step in 0 until totalHours) {
            val now = baseUtc + step * hourMs
            val ecmwf = ModelForecast(
                model = WeatherModel.ECMWF,
                fetchedAtMillis = now,
                points = (0..(totalHours + 30)).map { h ->
                    ForecastPoint(
                        epochMillis = baseUtc + h * hourMs,
                        temperatureC = 15.0,
                        windSpeedMs = 3.0,
                        precipitationMm = if (h % 3 == 0) 1.0 else 0.0,
                    )
                },
            )
            val gfs = ModelForecast(
                model = WeatherModel.GFS,
                fetchedAtMillis = now,
                points = (0..(totalHours + 30)).map { h ->
                    ForecastPoint(
                        epochMillis = baseUtc + h * hourMs,
                        temperatureC = 17.0,
                        windSpeedMs = 5.0,
                        precipitationMm = 0.0, // misses every rain event
                    )
                },
            )
            history = AccuracyEngine.capture(history, listOf(ecmwf, gfs), nowMillis = now)
            val observations = (0..step).map { h ->
                HourlyObservation(
                    epochMillis = baseUtc + h * hourMs,
                    temperatureC = 15.0,
                    windSpeedMs = 3.0,
                    precipitationMm = if (h % 3 == 0) 1.0 else 0.0,
                )
            }
            history = AccuracyEngine.verify(history, observations, nowMillis = now)
        }

        // Verify enough checks accumulated (>= 12) for ECMWF and GFS
        val summary = AccuracyEngine.summarize(history, cityName = "Lisbon", locale = Locale.US)
        assertEquals(2, summary.scores.size)
        val first = summary.scores[0]
        val second = summary.scores[1]

        assertEquals(WeatherModel.ECMWF, first.model)
        assertEquals(1, first.rank)
        assertEquals(100.0, first.overallScore, 1e-6)
        assertTrue(first.sampleCount >= AccuracyEngine.CLEAR_LEAD_SAMPLES)

        assertEquals(WeatherModel.GFS, second.model)
        assertEquals(2, second.rank)
        assertEquals(2.0, second.temperatureMaeC!!, 1e-6)
        assertEquals(2.0, second.windMaeMs!!, 1e-6)
        assertTrue(second.overallScore < 75.0)

        val leader = AccuracyEngine.findLeader(summary)
        assertNotNull(leader)
        assertEquals(WeatherModel.ECMWF, leader!!.leader)
        assertEquals(WeatherModel.GFS, leader.runnerUp)
        assertTrue(leader.marginPoints >= 5.0)
        assertTrue(summary.headline.contains("ECMWF IFS leads by"))

        // GFS tendency note should describe warm bias, missed rain, and wind too strong
        val note = second.tendencyLabel.orEmpty()
        assertTrue(note.contains("Runs warm by 2.0°"), "Expected warm bias in '$note'")
        assertTrue(note.contains("Often misses rain"), "Expected missed rain in '$note'")
        assertTrue(note.contains("Wind 7.2 km/h too strong"), "Expected wind bias in '$note'")
    }

    @Test
    fun `models below 6 checks remain unranked and leader requires 12 checks and 5pt margin`() {
        val today = AccuracyEngine.utcDay(baseUtc)
        val fiveChecks = AccuracyHistoryFile(
            cityId = "lisbon",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 5,
                    temperatureCount = 5,
                    temperatureErrorSum = 0.0,
                ),
            ),
        )
        val warming = AccuracyEngine.summarize(fiveChecks, "Lisbon")
        assertNull(warming.scores[0].rank)
        assertEquals("Learning accuracy · 5/6 checks", warming.headline)

        // 10 checks (>=6 ranked, <12 not clear leader)
        val tenChecks = AccuracyHistoryFile(
            cityId = "lisbon",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 10,
                    temperatureCount = 10,
                    temperatureErrorSum = 0.0,
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 10,
                    temperatureCount = 10,
                    temperatureErrorSum = 20.0,
                ),
            ),
        )
        val tenSummary = AccuracyEngine.summarize(tenChecks, "Lisbon")
        assertEquals(1, tenSummary.scores[0].rank)
        assertEquals(2, tenSummary.scores[1].rank)
        assertNull(AccuracyEngine.findLeader(tenSummary))
    }

    @Test
    fun `tendencyNote covers cool bias, over-predicts rain, and weak wind`() {
        val bucket = AccuracyBucket(
            modelWireId = WeatherModel.ICON.wireId,
            utcDay = AccuracyEngine.utcDay(baseUtc),
            leadHours = 6,
            sampleCount = 10,
            temperatureCount = 10,
            temperatureErrorSum = 8.0,
            temperatureBiasSum = -8.0, // -0.8°C cool bias
            rainCount = 10,
            rainHits = 5,
            rainFalseAlarms = 4, // 4/5 = 80% false alarms -> Over-predicts rain
            windCount = 10,
            windErrorSum = 15.0,
            windBiasSum = -15.0, // -1.5 m/s -> too weak
        )

        val note = AccuracyEngine.tendencyNote(
            bucket = bucket,
            metric = AccuracyMetric.OVERALL,
            tempUnit = TempUnit.CELSIUS,
            windUnit = WindUnit.MS,
            locale = Locale.US,
        )
        assertEquals("Runs cool by 0.8° · Over-predicts rain · Wind 1.5 m/s too weak", note)
    }

    @Test
    fun `prunes buckets older than 30 days and round-trips history JSON`() {
        val today = AccuracyEngine.utcDay(baseUtc)
        val history = AccuracyHistoryFile(
            cityId = "oslo",
            pending = listOf(
                AccuracySnapshot(
                    modelWireId = WeatherModel.MET_NORWAY.wireId,
                    leadHours = 6,
                    targetEpochMillis = baseUtc + 6 * hourMs,
                    temperatureC = 4.2,
                ),
            ),
            buckets = listOf(
                AccuracyBucket(modelWireId = WeatherModel.MET_NORWAY.wireId, utcDay = today - 31, leadHours = 6, sampleCount = 5),
                AccuracyBucket(modelWireId = WeatherModel.MET_NORWAY.wireId, utcDay = today - 29, leadHours = 6, sampleCount = 7),
            ),
        )

        val pruned = AccuracyEngine.prune(history, baseUtc)
        assertEquals(1, pruned.buckets.size)
        assertEquals(today - 29, pruned.buckets[0].utcDay)

        val encoded = AccuracyEngine.encodeHistory(pruned)
        val decoded = AccuracyEngine.decodeHistory(encoded)
        assertEquals(pruned, decoded)
    }

    @Test
    fun `computeTrend builds chronological daily trajectories and modelWeights ranks higher accuracy models heavier`() {
        val today = AccuracyEngine.utcDay(baseUtc)
        // 6 days of history: ECMWF improving from 76 -> 92, GFS declining from 80 -> 60
        val buckets = ArrayList<AccuracyBucket>()
        for (d in 0 until 6) {
            val utcDay = today - (5 - d)
            val ecmwfErr = (1.2 - d * 0.16).coerceAtLeast(0.2) // improving
            val gfsErr = 1.0 + d * 0.25 // worsening
            buckets.add(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = utcDay,
                    leadHours = 6,
                    sampleCount = 2,
                    temperatureCount = 2,
                    temperatureErrorSum = ecmwfErr * 2.0,
                ),
            )
            buckets.add(
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = utcDay,
                    leadHours = 6,
                    sampleCount = 2,
                    temperatureCount = 2,
                    temperatureErrorSum = gfsErr * 2.0,
                ),
            )
        }

        val history = AccuracyHistoryFile(cityId = "lisbon", buckets = buckets)
        val summary = AccuracyEngine.summarize(history, cityName = "Lisbon", metric = AccuracyMetric.OVERALL)

        assertEquals(6, summary.trend.days.size)
        assertEquals(2, summary.trend.series.size)
        val ecmwfTrend = summary.trend.series.first { it.model == WeatherModel.ECMWF }
        val gfsTrend = summary.trend.series.first { it.model == WeatherModel.GFS }
        assertEquals(6, ecmwfTrend.points.size)
        assertTrue((ecmwfTrend.deltaPoints ?: 0.0) > 0.0, "Expected ECMWF positive trend delta")
        assertTrue((gfsTrend.deltaPoints ?: 0.0) < 0.0, "Expected GFS negative trend delta")

        // Model weights: both models have 12 checks (>= 6), ECMWF > GFS
        val weights = AccuracyEngine.modelWeights(summary)
        assertEquals(2, weights.size)
        assertTrue(weights.getValue(WeatherModel.ECMWF) > weights.getValue(WeatherModel.GFS))
        assertTrue(weights.getValue(WeatherModel.ECMWF) <= 3.0)
        assertTrue(weights.getValue(WeatherModel.GFS) >= 0.35)

        // Fewer than 2 ranked models -> empty weights
        val singleModel = AccuracyHistoryFile(cityId = "lisbon", buckets = buckets.filter { it.modelWireId == WeatherModel.ECMWF.wireId })
        val singleSummary = AccuracyEngine.summarize(singleModel, cityName = "Lisbon")
        assertTrue(AccuracyEngine.modelWeights(singleSummary).isEmpty())
    }

    @Test
    fun `AccuracyExporter produces RFC-4180 CSV and valid structured JSON`() {
        val baseDay = AccuracyEngine.utcDay(baseUtc)
        val history = AccuracyHistoryFile(
            cityId = "zurich",
            pending = listOf(
                AccuracySnapshot(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    leadHours = 6,
                    targetEpochMillis = baseUtc + 6 * hourMs,
                    temperatureC = 14.0,
                ),
            ),
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = baseDay,
                    leadHours = 6,
                    sampleCount = 8,
                    temperatureCount = 8,
                    temperatureErrorSum = 4.0,
                    temperatureBiasSum = 4.8,
                    windCount = 8,
                    windErrorSum = 6.4,
                    windBiasSum = 1.6,
                    rainCount = 8,
                    rainHits = 7,
                    rainFalseAlarms = 1,
                ),
            ),
        )
        val city = io.github.brunoalumn.skysplit.core.model.City(
            id = "zurich",
            name = "Zürich, \"Center\"",
            latitude = 47.3769,
            longitude = 8.5417,
            timeZoneId = "Europe/Zurich",
        )
        val summary = AccuracyEngine.summarize(history, cityName = city.name, metric = AccuracyMetric.OVERALL)

        val csv = AccuracyExporter.exportCsv(city = city, summary = summary, history = history)
        val lines = csv.trim().split("\r\n")
        assertTrue(lines.first().startsWith("record_type,city,window_days,model_id,"))
        assertTrue(lines.any { it.startsWith("model_summary,") && it.contains("\"Zürich, \"\"Center\"\"\"") })
        assertTrue(lines.any { it.startsWith("lead_summary,") && it.contains(",6,") })
        assertTrue(lines.any { it.startsWith("daily_bucket,") && it.contains("ecmwf_ifs") })

        val json = AccuracyExporter.exportJson(
            city = city,
            summary = summary,
            history = history,
            selectedMetric = AccuracyMetric.TEMPERATURE,
            exportedAtMillis = baseUtc,
        )
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"selectedMetric\": \"temperature\""))
        assertTrue(json.contains("\"pendingSnapshots\": 1"))
        assertTrue(json.contains("\"modelId\": \"ecmwf_ifs\""))
        assertTrue(json.contains("\"dailyBuckets\""))

        val fileCsv = AccuracyExporter.suggestedFilename("New York City", AccuracyExportFormat.CSV, baseUtc)
        assertTrue(fileCsv.startsWith("skysplit-accuracy-new-york-city-"))
        assertTrue(fileCsv.endsWith(".csv"))
    }

    @Test
    fun `AccuracyEngine enforces storage growth caps, deduplicates buckets, and resists corrupt JSON or outliers`() {
        val today = AccuracyEngine.utcDay(baseUtc)

        // 1. Cap pending snapshots to MAX_PENDING_SNAPSHOTS keeping newest, and cap huge rainHours
        val hugePending = (0 until 2_000).map { i ->
            AccuracySnapshot(
                modelWireId = WeatherModel.entries[i % WeatherModel.entries.size].wireId,
                leadHours = AccuracyEngine.LEAD_HOURS[i % AccuracyEngine.LEAD_HOURS.size],
                targetEpochMillis = baseUtc - 10 * hourMs + (i % 60) * hourMs + (i / 60) * 60_000L,
                temperatureC = 15.0,
                rainHours = 1_000_000, // malicious huge rainHours must be clamped to 24
            )
        }
        // Duplicate bucket keys + corrupt negative counts + NaN sums
        val corruptBuckets = (0 until 1_400).map { i ->
            AccuracyBucket(
                modelWireId = WeatherModel.entries[i % WeatherModel.entries.size].wireId,
                utcDay = today - (i % 25),
                leadHours = AccuracyEngine.LEAD_HOURS[i % AccuracyEngine.LEAD_HOURS.size],
                sampleCount = 1,
                temperatureCount = 1,
                temperatureErrorSum = 1.0,
                rainCount = 1,
                rainHits = 5, // corrupt hits > count
                rainFalseAlarms = 9, // corrupt false alarms > errors
            )
        } + AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = today,
            leadHours = 6,
            sampleCount = 4,
            temperatureCount = 4,
            temperatureErrorSum = Double.NaN,
            temperatureBiasSum = Double.POSITIVE_INFINITY,
        )

        val pruned = AccuracyEngine.prune(
            AccuracyHistoryFile(cityId = "stress", pending = hugePending, buckets = corruptBuckets),
            nowMillis = baseUtc,
        )
        assertTrue(pruned.pending.size <= AccuracyEngine.MAX_PENDING_SNAPSHOTS)
        assertTrue(pruned.pending.all { it.rainHours in 1..AccuracyEngine.MAX_SNAPSHOT_RAIN_HOURS })
        assertTrue(pruned.buckets.size <= AccuracyEngine.MAX_BUCKETS)
        // Duplicate (model, day, lead) buckets are merged cleanly, and hits/falseAlarms are clamped
        val distinctKeys = pruned.buckets.map { Triple(it.modelWireId, it.utcDay, it.leadHours) }.toSet()
        assertEquals(pruned.buckets.size, distinctKeys.size)
        assertTrue(pruned.buckets.all { it.rainHits <= it.rainCount && it.rainFalseAlarms <= (it.rainCount - it.rainHits) })
        assertTrue(pruned.buckets.all { it.temperatureErrorSum.isFinite() && it.temperatureBiasSum.isFinite() })

        // Encoding & decoding never throw even when given raw NaN snapshots/buckets
        val encoded = AccuracyEngine.encodeHistory(
            AccuracyHistoryFile(cityId = "stress", pending = pruned.pending, buckets = corruptBuckets),
        )
        val decoded = AccuracyEngine.decodeHistory(encoded, fallbackCityId = "stress")
        assertTrue(decoded.pending.size <= AccuracyEngine.MAX_PENDING_SNAPSHOTS)
        assertTrue(decoded.buckets.all { it.temperatureErrorSum.isFinite() })

        // Extreme outlier observation (999°C) does not poison verified score
        val pendingOne = AccuracySnapshot(
            modelWireId = WeatherModel.ECMWF.wireId,
            leadHours = 6,
            targetEpochMillis = baseUtc - 2 * hourMs,
            temperatureC = 15.0,
            windSpeedMs = 4.0,
            precipitationMm = 0.0,
        )
        val verified = AccuracyEngine.verify(
            history = AccuracyHistoryFile(cityId = "stress", pending = listOf(pendingOne)),
            observations = listOf(
                HourlyObservation(
                    epochMillis = baseUtc - 2 * hourMs,
                    temperatureC = 999.0, // corrupt sensor outlier
                    windSpeedMs = 4.0,
                    precipitationMm = 0.0,
                ),
            ),
            nowMillis = baseUtc,
        )
        assertEquals(1, verified.buckets.size)
        assertEquals(0, verified.buckets[0].temperatureCount) // outlier temp ignored
        assertEquals(1, verified.buckets[0].windCount) // valid wind still verified
    }

    @Test
    fun `findLeader enforces per-metric 12-check threshold and modelWeights guards NaN scores`() {
        val today = AccuracyEngine.utcDay(baseUtc)
        // Models have 14 overall/temp checks, but only 8 rain checks (< 12 required for RAIN leader!)
        val history = AccuracyHistoryFile(
            cityId = "lisbon",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 14,
                    temperatureCount = 14,
                    temperatureErrorSum = 2.8,
                    rainCount = 8,
                    rainHits = 8,
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 14,
                    temperatureCount = 14,
                    temperatureErrorSum = 28.0,
                    rainCount = 8,
                    rainHits = 2,
                ),
            ),
        )
        val tempSummary = AccuracyEngine.summarize(history, "Lisbon", metric = AccuracyMetric.TEMPERATURE)
        assertNotNull(AccuracyEngine.findLeader(tempSummary, AccuracyMetric.TEMPERATURE))

        val rainSummary = AccuracyEngine.summarize(history, "Lisbon", metric = AccuracyMetric.RAIN)
        // Only 8 rain checks < 12 -> no clear leader on RAIN despite 14 overall checks
        assertNull(AccuracyEngine.findLeader(rainSummary, AccuracyMetric.RAIN))

        // modelWeights ignores NaN scores instead of producing NaN weights
        val nanSummary = tempSummary.copy(
            scores = tempSummary.scores.mapIndexed { idx, s ->
                if (idx == 0) s.copy(overallScore = Double.NaN) else s
            },
        )
        assertTrue(AccuracyEngine.modelWeights(nanSummary).isEmpty())
    }

    @Test
    fun `AccuracyExporter neutralizes CSV formula injection while preserving negative numeric bias and valid JSON`() {
        val baseDay = AccuracyEngine.utcDay(baseUtc)
        val history = AccuracyHistoryFile(
            cityId = "evil",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = baseDay,
                    leadHours = 6,
                    sampleCount = 8,
                    temperatureCount = 8,
                    temperatureErrorSum = 6.4,
                    temperatureBiasSum = -6.4, // -0.800°C negative numeric bias!
                    windCount = 8,
                    windErrorSum = 12.0,
                    windBiasSum = -12.0, // -1.500 m/s negative numeric bias!
                ),
            ),
        )
        val maliciousCity = io.github.brunoalumn.skysplit.core.model.City(
            id = "evil",
            name = "=CMD|' /C calc'!A0",
            latitude = Double.NaN,
            longitude = Double.POSITIVE_INFINITY,
            timeZoneId = "UTC",
        )
        val summary = AccuracyEngine.summarize(history, cityName = maliciousCity.name, locale = Locale.US)

        val csv = AccuracyExporter.exportCsv(city = maliciousCity, summary = summary, history = history)
        val dataLines = csv.trim().split("\r\n").drop(1)
        assertTrue(dataLines.isNotEmpty())
        // Malicious city name is neutralized with leading single quote
        assertTrue(dataLines.all { it.contains("'=CMD|' /C calc'!A0") })
        // Negative numeric bias columns remain pure numbers (NOT prefixed with ')
        val modelRow = dataLines.first { it.startsWith("model_summary,") }
        assertTrue(modelRow.contains(",-0.800,"), "Expected unquoted negative temp_bias_c in: $modelRow")
        assertTrue(modelRow.contains(",-1.500,"), "Expected unquoted negative wind_bias_ms in: $modelRow")

        // Direct formula-injection unit cases
        assertEquals("'=SUM(A1)", AccuracyExporter.escapeCsvField("=SUM(A1)"))
        assertEquals("'+1+1", AccuracyExporter.escapeCsvField("+1+1"))
        assertEquals("'-2+3", AccuracyExporter.escapeCsvField("-2+3"))
        assertEquals("'@SUM(1)", AccuracyExporter.escapeCsvField("@SUM(1)"))
        assertEquals("'\t=1+1", AccuracyExporter.escapeCsvField("\t=1+1"))
        assertEquals("' =1+1", AccuracyExporter.escapeCsvField(" =1+1"))
        assertEquals("-0.850", AccuracyExporter.escapeCsvField("-0.850", allowSignedNumber = true))
        assertEquals("'-1+1", AccuracyExporter.escapeCsvField("-1+1", allowSignedNumber = true))

        // JSON export handles NaN/Inf without throwing
        val nanSummary = summary.copy(
            scores = summary.scores.map { it.copy(overallScore = Double.NaN, temperatureMaeC = Double.POSITIVE_INFINITY) },
        )
        val json = AccuracyExporter.exportJson(city = maliciousCity, summary = nanSummary, history = history, exportedAtMillis = baseUtc)
        assertTrue(json.contains("\"overallScore\": 0.0"))
        assertTrue(json.contains("\"temperatureMaeC\": null"))
        assertTrue(json.contains("\"latitude\": 0.0"))
    }

    @Test
    fun `cold-start 0 checks, 1 check, single verified model, sparse horizons, and all-dry rain behave deterministically`() {
        val today = AccuracyEngine.utcDay(baseUtc)

        // 1. 0 checks (empty history)
        val empty = AccuracyHistoryFile(cityId = "empty")
        val emptySummary = AccuracyEngine.summarize(empty, "Empty")
        assertTrue(emptySummary.scores.isEmpty())
        assertEquals("Learning accuracy · 0/6 checks", emptySummary.headline)
        assertNull(AccuracyEngine.findLeader(emptySummary))
        assertTrue(AccuracyEngine.modelWeights(emptySummary).isEmpty())
        val emptyCsv = AccuracyExporter.exportCsv(null, emptySummary, empty)
        assertEquals(1, emptyCsv.trim().split("\r\n").size) // header only
        val emptyJson = AccuracyExporter.exportJson(null, emptySummary, empty, exportedAtMillis = baseUtc)
        assertTrue(emptyJson.contains("\"models\": []"))

        // 2. 1 check, single model, +6h horizon only
        val oneCheck = AccuracyHistoryFile(
            cityId = "one",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 1,
                    temperatureCount = 1,
                    temperatureErrorSum = 0.5,
                    temperatureBiasSum = 0.5,
                ),
            ),
        )
        val oneSummary = AccuracyEngine.summarize(oneCheck, "One")
        assertEquals(1, oneSummary.scores.size)
        assertNull(oneSummary.scores[0].rank)
        assertEquals(listOf(6), oneSummary.scores[0].leadScores.map { it.leadHours })
        assertEquals("Learning accuracy · 1/6 checks", oneSummary.headline)
        assertNull(oneSummary.trend.series[0].deltaPoints)
        assertNull(AccuracyEngine.findLeader(oneSummary))
        assertTrue(AccuracyEngine.modelWeights(oneSummary).isEmpty())

        // 3. Single verified model with 12 checks (>= CLEAR_LEAD_SAMPLES) -> ranked #1, no leader, no weights
        val singleModel = AccuracyHistoryFile(
            cityId = "solo",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.AEMET.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 12,
                    temperatureCount = 12,
                    temperatureErrorSum = 6.0,
                    rainCount = 12,
                    rainHits = 12, // all-dry rain: 100% hit rate, 0 errors
                ),
            ),
        )
        val soloSummary = AccuracyEngine.summarize(singleModel, "Madrid")
        assertEquals(1, soloSummary.scores[0].rank)
        assertEquals(100.0, soloSummary.scores[0].rainHitRatePct!!, 1e-6)
        assertNull(soloSummary.scores[0].tendencyLabel) // all-dry rain -> no rain tendency
        assertTrue(soloSummary.headline.contains("waiting for more models"))
        assertNull(AccuracyEngine.findLeader(soloSummary))
        assertTrue(AccuracyEngine.modelWeights(soloSummary).isEmpty())
    }

    @Test
    fun `tie-breaking absorbs float jitter, solo checks blend proportionally, outlier relative scores clamp, and sparse weights shrink`() {
        val today = AccuracyEngine.utcDay(baseUtc)

        // 1. Deterministic tie-breaking under 1e-12 float jitter: higher sampleCount wins, then alphabetical wireId
        val tieHistory = AccuracyHistoryFile(
            cityId = "tie",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 10,
                    temperatureCount = 10,
                    temperatureErrorSum = 10.0 - 1e-12, // tiny float jitter favoring GFS
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 12,
                    temperatureCount = 12,
                    temperatureErrorSum = 12.0, // identical 1.0°C MAE, more samples -> must rank #1
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.AEMET.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 10,
                    temperatureCount = 10,
                    temperatureErrorSum = 10.0 + 1e-12, // identical 1.0°C MAE & 10 samples, wireId "aemet" < "gfs" -> #2
                ),
            ),
        )
        val tieSummary = AccuracyEngine.summarize(tieHistory, "Tie")
        assertEquals(
            listOf(WeatherModel.ECMWF, WeatherModel.AEMET, WeatherModel.GFS),
            tieSummary.scores.map { it.model },
        )

        // 2. Proportional blending of co-verified + solo checks: 1 lucky co-verified check must NOT discard 10 poor solo checks
        val mixedSoloHistory = AccuracyHistoryFile(
            cityId = "mixed",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 11,
                    temperatureCount = 11,
                    temperatureErrorSum = 45.0, // 4.09°C MAE -> ~18.2 raw score
                    relativeCount = 1,
                    relativeScoreSum = 30.0,
                    temperatureRelativeCount = 1,
                    temperatureRelativeSum = 30.0,
                ),
                AccuracyBucket(
                    modelWireId = WeatherModel.GFS.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 1,
                    temperatureCount = 1,
                    temperatureErrorSum = 1.0,
                    relativeCount = 1,
                    relativeScoreSum = -30.0,
                    temperatureRelativeCount = 1,
                    temperatureRelativeSum = -30.0,
                ),
            ),
        )
        val mixedSummary = AccuracyEngine.summarize(mixedSoloHistory, "Mixed", metric = AccuracyMetric.TEMPERATURE)
        val ecmwfScore = mixedSummary.scores.first { it.model == WeatherModel.ECMWF }.temperatureScore!!
        // Without blending, 1 relative check gave ~55+ pts; with 1/11 rel + 10/11 solo (~18.2), score stays < 25 pts!
        assertTrue(ecmwfScore < 25.0, "Expected solo checks to dominate blended score, got $ecmwfScore")

        // 3. Outlier model (30°C error) in co-verified verification has per-snapshot score clamped to -100 so peers aren't distorted
        val snapTime = baseUtc - 2 * hourMs
        val outlierHistory = AccuracyHistoryFile(
            cityId = "outlier",
            pending = listOf(
                AccuracySnapshot(WeatherModel.ECMWF.wireId, 6, snapTime, temperatureC = 19.0), // 4°C err -> +20
                AccuracySnapshot(WeatherModel.GFS.wireId, 6, snapTime, temperatureC = 19.0),   // 4°C err -> +20
                AccuracySnapshot(WeatherModel.ICON.wireId, 6, snapTime, temperatureC = 45.0),  // 30°C err -> clamped -100 (not -500!)
            ),
        )
        val verifiedOutlier = AccuracyEngine.verify(
            history = outlierHistory,
            observations = listOf(HourlyObservation(snapTime, temperatureC = 15.0)),
            nowMillis = baseUtc,
        )
        val ecmwfRel = verifiedOutlier.buckets.first { it.modelWireId == WeatherModel.ECMWF.wireId }.temperatureRelativeSum
        // With clamping at -100: mean = (20 + 20 - 100) / 3 = -20, rel = 20 - (-20) = +40 (without clamp it was +173.3!)
        assertEquals(40.0, ecmwfRel, 1e-6)

        // 4. Cold-start sample-size shrinkage in modelWeights: 6 checks shrinks toward 1.0 vs full strength at 12 checks
        fun twoModelHistory(samples: Int): AccuracyHistoryFile = AccuracyHistoryFile(
            cityId = "shrink",
            buckets = listOf(
                AccuracyBucket(WeatherModel.ECMWF.wireId, today, 6, sampleCount = samples, temperatureCount = samples, temperatureErrorSum = 0.5 * samples),
                AccuracyBucket(WeatherModel.GFS.wireId, today, 6, sampleCount = samples, temperatureCount = samples, temperatureErrorSum = 2.0 * samples),
            ),
        )
        val w6 = AccuracyEngine.modelWeights(AccuracyEngine.summarize(twoModelHistory(6), "Shrink"))
        val w12 = AccuracyEngine.modelWeights(AccuracyEngine.summarize(twoModelHistory(12), "Shrink"))
        assertEquals(2, w6.size)
        assertEquals(2, w12.size)
        assertTrue(w6.getValue(WeatherModel.ECMWF) > 1.0 && w6.getValue(WeatherModel.ECMWF) < w12.getValue(WeatherModel.ECMWF))
        assertTrue(w6.getValue(WeatherModel.GFS) < 1.0 && w6.getValue(WeatherModel.GFS) > w12.getValue(WeatherModel.GFS))

        // 5. sanitizeBucket enforces triangle inequality |biasSum| <= errorSum
        val corruptBiasHistory = AccuracyHistoryFile(
            cityId = "bias",
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = today,
                    leadHours = 6,
                    sampleCount = 8,
                    temperatureCount = 8,
                    temperatureErrorSum = 4.0,
                    temperatureBiasSum = -20.0, // impossible: |bias| > MAE
                ),
            ),
        )
        val prunedBias = AccuracyEngine.prune(corruptBiasHistory, baseUtc)
        assertEquals(-4.0, prunedBias.buckets[0].temperatureBiasSum, 1e-6)

        // 6. decodeHistory strips UTF-8 BOM cleanly without dropping verified history
        val encoded = AccuracyEngine.encodeHistory(prunedBias)
        val decodedBom = AccuracyEngine.decodeHistory("\uFEFF$encoded", fallbackCityId = "fallback")
        assertEquals("bias", decodedBom.cityId)
        assertEquals(1, decodedBom.buckets.size)
    }
}
