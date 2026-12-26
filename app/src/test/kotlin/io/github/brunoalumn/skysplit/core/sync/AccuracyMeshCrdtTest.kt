package io.github.brunoalumn.skysplit.core.sync

import io.github.brunoalumn.skysplit.core.engine.AccuracyBucket
import io.github.brunoalumn.skysplit.core.engine.AccuracyEngine
import io.github.brunoalumn.skysplit.core.engine.AccuracyHistoryFile
import io.github.brunoalumn.skysplit.core.engine.AccuracySnapshot
import io.github.brunoalumn.skysplit.core.engine.ForecastAligner
import io.github.brunoalumn.skysplit.core.engine.HourlyObservation
import io.github.brunoalumn.skysplit.core.model.City
import io.github.brunoalumn.skysplit.core.model.ForecastPoint
import io.github.brunoalumn.skysplit.core.model.ModelForecast
import io.github.brunoalumn.skysplit.core.model.WeatherModel
import io.github.brunoalumn.skysplit.data.store.AppStore
import io.github.brunoalumn.skysplit.data.sync.SyncBundleBridge
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AccuracyMeshCrdtTest {
    private val dayMs = ForecastAligner.DAY_MILLIS
    private val hourMs = ForecastAligner.HOUR_MILLIS
    // 2026-12-22T00:00:00Z
    private val dayStartUtc = 1_797_897_600_000L
    private val utcDay = AccuracyEngine.utcDay(dayStartUtc)

    @Test
    fun `verify populates 24-bit verifiedHoursMask and ORs disjoint hours on same UTC day`() {
        var history = AccuracyHistoryFile(cityId = "madrid")
        val target6h = dayStartUtc + 6 * hourMs // UTC hour 06
        val target14h = dayStartUtc + 14 * hourMs // UTC hour 14

        val forecastA = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = dayStartUtc,
            points = listOf(
                ForecastPoint(epochMillis = target6h, temperatureC = 14.0, windSpeedMs = 3.0, precipitationMm = 0.0),
            ),
        )
        history = AccuracyEngine.capture(history, listOf(forecastA), nowMillis = dayStartUtc)
        history = AccuracyEngine.verify(
            history,
            listOf(HourlyObservation(epochMillis = target6h, temperatureC = 14.5, windSpeedMs = 3.0, precipitationMm = 0.0)),
            nowMillis = target6h + hourMs,
        )

        assertEquals(1, history.buckets.size)
        assertEquals(1 shl 6, history.buckets[0].verifiedHoursMask)

        val captureTime2 = dayStartUtc + 8 * hourMs
        val forecastB = ModelForecast(
            model = WeatherModel.ECMWF,
            fetchedAtMillis = captureTime2,
            points = listOf(
                ForecastPoint(epochMillis = target14h, temperatureC = 16.0, windSpeedMs = 4.0, precipitationMm = 0.0),
            ),
        )
        history = AccuracyEngine.capture(history, listOf(forecastB), nowMillis = captureTime2)
        history = AccuracyEngine.verify(
            history,
            listOf(HourlyObservation(epochMillis = target14h, temperatureC = 16.0, windSpeedMs = 4.0, precipitationMm = 0.0)),
            nowMillis = target14h + hourMs,
        )

        assertEquals(1, history.buckets.size)
        val bucket = history.buckets[0]
        assertEquals(2, bucket.sampleCount)
        assertEquals((1 shl 6) or (1 shl 14), bucket.verifiedHoursMask)
    }

    @Test
    fun `CRDT merge sums disjoint UTC hours exactly and is strictly idempotent with zero double-counting`() {
        val now = dayStartUtc + 20 * hourMs
        val peerABucket = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 2,
            temperatureCount = 2,
            temperatureErrorSum = 1.2,
            windCount = 2,
            windErrorSum = 0.8,
            rainCount = 2,
            rainHits = 2,
            verifiedHoursMask = (1 shl 6) or (1 shl 12),
        )
        val peerBBucket = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            temperatureCount = 1,
            temperatureErrorSum = 0.4,
            windCount = 1,
            windErrorSum = 0.3,
            rainCount = 1,
            rainHits = 1,
            verifiedHoursMask = 1 shl 18,
        )

        val local = AccuracyHistoryFile(cityId = "madrid", buckets = listOf(peerABucket))
        val remote = AccuracyHistoryFile(cityId = "mac-uuid-1", buckets = listOf(peerBBucket))

        val mergedAB = AccuracyEngine.mergeHistories(local, remote, nowMillis = now)
        val mergedBA = AccuracyEngine.mergeHistories(remote, local, nowMillis = now)

        assertEquals(1, mergedAB.buckets.size)
        val b = mergedAB.buckets[0]
        assertEquals(3, b.sampleCount)
        assertEquals(3, b.temperatureCount)
        assertEquals(1.6, b.temperatureErrorSum, 1e-6)
        assertEquals(1.1, b.windErrorSum, 1e-6)
        assertEquals(3, b.rainHits)
        assertEquals((1 shl 6) or (1 shl 12) or (1 shl 18), b.verifiedHoursMask)

        // Commutative across peer order
        assertEquals(mergedAB.buckets, mergedBA.buckets)

        // Strictly idempotent: re-merging remote or local or self MUST NOT double-count!
        val mergedAgainWithRemote = AccuracyEngine.mergeHistories(mergedAB, remote, nowMillis = now)
        val mergedAgainWithLocal = AccuracyEngine.mergeHistories(mergedAB, local, nowMillis = now)
        val mergedSelf = AccuracyEngine.mergeHistories(mergedAB, mergedAB, nowMillis = now)
        assertEquals(mergedAB.buckets, mergedAgainWithRemote.buckets)
        assertEquals(mergedAB.buckets, mergedAgainWithLocal.buckets)
        assertEquals(mergedAB.buckets, mergedSelf.buckets)
    }

    @Test
    fun `CRDT merge resolves overlapping hours and legacy hm=0 buckets deterministically without double-counting`() {
        val now = dayStartUtc + 20 * hourMs

        // Overlapping mask (both verified hour 12): richer sampleCount wins
        val overlapSmall = AccuracyBucket(
            modelWireId = WeatherModel.GFS.wireId,
            utcDay = utcDay,
            leadHours = 12,
            sampleCount = 2,
            temperatureCount = 2,
            temperatureErrorSum = 1.0,
            verifiedHoursMask = (1 shl 6) or (1 shl 12),
        )
        val overlapRich = AccuracyBucket(
            modelWireId = WeatherModel.GFS.wireId,
            utcDay = utcDay,
            leadHours = 12,
            sampleCount = 3,
            temperatureCount = 3,
            temperatureErrorSum = 1.8,
            verifiedHoursMask = (1 shl 12) or (1 shl 15) or (1 shl 18),
        )

        val overlapMerged1 = AccuracyEngine.mergeBucket(overlapSmall, overlapRich)
        val overlapMerged2 = AccuracyEngine.mergeBucket(overlapRich, overlapSmall)
        assertEquals(overlapRich, overlapMerged1)
        assertEquals(overlapRich, overlapMerged2)

        // Legacy hm=0 bucket merged with masked bucket: never summed, richer wins deterministically
        val legacy = AccuracyBucket(
            modelWireId = WeatherModel.ICON.wireId,
            utcDay = utcDay,
            leadHours = 24,
            sampleCount = 4,
            temperatureCount = 4,
            temperatureErrorSum = 2.0,
            verifiedHoursMask = 0,
        )
        val maskedSameSamples = AccuracyBucket(
            modelWireId = WeatherModel.ICON.wireId,
            utcDay = utcDay,
            leadHours = 24,
            sampleCount = 4,
            temperatureCount = 4,
            temperatureErrorSum = 2.0,
            verifiedHoursMask = (1 shl 1) or (1 shl 2),
        )
        val legacyMerged1 = AccuracyEngine.mergeHistories(
            AccuracyHistoryFile(cityId = "a", buckets = listOf(legacy)),
            AccuracyHistoryFile(cityId = "b", buckets = listOf(maskedSameSamples)),
            nowMillis = now,
        )
        val legacyMerged2 = AccuracyEngine.mergeHistories(
            AccuracyHistoryFile(cityId = "b", buckets = listOf(maskedSameSamples)),
            AccuracyHistoryFile(cityId = "a", buckets = listOf(legacy)),
            nowMillis = now,
        )
        // Same sampleCount -> higher popcount(hm) wins, zero double-count (sampleCount stays 4, NOT 8)
        assertEquals(4, legacyMerged1.buckets[0].sampleCount)
        assertEquals(maskedSameSamples.verifiedHoursMask, legacyMerged1.buckets[0].verifiedHoursMask)
        assertEquals(legacyMerged1.buckets, legacyMerged2.buckets)
    }

    @Test
    fun `pending snapshot handoff transfers unverified snapshots and drops them once verified by a peer`() {
        val targetHour10 = dayStartUtc + 10 * hourMs
        val snapFromSleepingPhone = AccuracySnapshot(
            modelWireId = WeatherModel.ECMWF.wireId,
            leadHours = 6,
            targetEpochMillis = targetHour10,
            temperatureC = 18.2,
            windSpeedMs = 3.5,
            precipitationMm = 0.0,
        )
        val phoneHistory = AccuracyHistoryFile(cityId = "phone-madrid", pending = listOf(snapFromSleepingPhone))
        val macEmptyHistory = AccuracyHistoryFile(cityId = "mac-madrid")

        // Step 1: Phone hands off pending snapshot to awake Mac
        val macReceived = AccuracyEngine.mergeHistories(macEmptyHistory, phoneHistory, nowMillis = dayStartUtc + 5 * hourMs)
        assertEquals(1, macReceived.pending.size)
        assertEquals(targetHour10, macReceived.pending[0].targetEpochMillis)

        // Step 2: Mac verifies the matured snapshot at hour 11 while phone is asleep
        val macVerified = AccuracyEngine.verify(
            macReceived,
            listOf(HourlyObservation(epochMillis = targetHour10, temperatureC = 18.0, windSpeedMs = 3.0, precipitationMm = 0.0)),
            nowMillis = targetHour10 + hourMs,
        )
        assertTrue(macVerified.pending.isEmpty())
        assertEquals(1, macVerified.buckets.size)
        assertEquals(1 shl 10, macVerified.buckets[0].verifiedHoursMask)

        // Step 3: Phone wakes up and merges Mac's history -> verified bucket adopted, duplicate pending dropped!
        val phoneMerged = AccuracyEngine.mergeHistories(phoneHistory, macVerified, nowMillis = targetHour10 + 2 * hourMs)
        assertEquals(1, phoneMerged.buckets.size)
        assertEquals(1, phoneMerged.buckets[0].sampleCount)
        assertTrue(phoneMerged.pending.isEmpty(), "Pending snapshot already verified in hm must be dropped")
    }

    @Test
    fun `SyncBundle keeps schemaVersion 1, merges accuracy via CRDT union, and handles cross-platform wire formats`() {
        val now = dayStartUtc + 20 * hourMs
        val targetHour18Sec = (dayStartUtc + 18 * hourMs) / 1000L

        // Simulated macOS/peer JSON with Open-Meteo model IDs and epoch-seconds pending timestamp
        val remoteJson = """
            {
              "schemaVersion": 1,
              "accuracy": {
                "updatedAt": 1000,
                "cities": [
                  {
                    "coordKey": "40.42,-3.70",
                    "cityName": "Madrid",
                    "buckets": [
                      {"m":"ecmwf_ifs025","d":$utcDay,"l":6,"n":1,"cn":1,"ce":0.5,"hm":${1 shl 14}}
                    ],
                    "pending": [
                      {"m":"gfs_seamless","l":6,"t":$targetHour18Sec,"c":15.5,"w":2.2,"p":0.0}
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val decodedRemote = SyncBundle.decodeFromJson(remoteJson)
        assertEquals(1, decodedRemote.schemaVersion)
        val remoteAcc = decodedRemote.accuracy
        assertNotNull(remoteAcc)
        assertEquals(1, remoteAcc!!.cities.size)
        assertEquals(WeatherModel.ECMWF.wireId, remoteAcc.cities[0].buckets[0].modelWireId)
        assertEquals(WeatherModel.GFS.wireId, remoteAcc.cities[0].pending[0].modelWireId)
        assertEquals(dayStartUtc + 18 * hourMs, remoteAcc.cities[0].pending[0].targetEpochMillis)

        // Local has a NEWER updatedAt (5000 > 1000) and disjoint hour 06 bucket:
        // CRDT union MUST still merge remote's hour 14 bucket & pending snapshot (NOT LWW-discard!)
        val localBundle = SyncBundle(
            schemaVersion = 1,
            accuracy = SyncAccuracy(
                updatedAt = 5000L,
                cities = listOf(
                    SyncAccuracyCity(
                        coordKey = "40.42,-3.70",
                        cityName = "Madrid",
                        buckets = listOf(
                            AccuracyBucket(
                                modelWireId = WeatherModel.ECMWF.wireId,
                                utcDay = utcDay,
                                leadHours = 6,
                                sampleCount = 1,
                                temperatureCount = 1,
                                temperatureErrorSum = 0.3,
                                verifiedHoursMask = 1 shl 6,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val merged = SyncBundle.merge(localBundle, decodedRemote, nowMillis = now)
        assertTrue(SyncSection.ACCURACY in merged.adopted)
        val mergedCity = merged.bundle.accuracy!!.cities.single()
        assertEquals(1, mergedCity.buckets.size)
        assertEquals(2, mergedCity.buckets[0].sampleCount)
        assertEquals(0.8, mergedCity.buckets[0].temperatureErrorSum, 1e-6)
        assertEquals((1 shl 6) or (1 shl 14), mergedCity.buckets[0].verifiedHoursMask)
        assertEquals(1, mergedCity.pending.size)

        // Second merge of the exact same remote bundle must be a no-op (idempotent, not re-adopted)
        val secondMerge = SyncBundle.merge(merged.bundle, decodedRemote, nowMillis = now)
        assertFalse(SyncSection.ACCURACY in secondMerge.adopted)
        assertEquals(merged.bundle.accuracy, secondMerge.bundle.accuracy)
    }

    @Test
    fun `canonical coordKey matching handles differing UUIDs, proximity, poles, and antimeridian`() {
        assertEquals("0.00,0.00", SyncAccuracyCity.canonicalCoordKey(-0.001, -0.002))
        assertEquals("90.00,0.00", SyncAccuracyCity.canonicalCoordKey(90.0, 123.45))
        assertEquals("16.80,180.00", SyncAccuracyCity.canonicalCoordKey(16.80, -179.999))
        assertEquals("40.42,-3.70", SyncAccuracyCity.normalizeCoordKey("40.42_-3.70"))

        val madridAndroid = City(
            id = "android-uuid-999",
            name = "Madrid",
            country = "Spain",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )
        assertTrue(SyncAccuracyCity.matchesCity("40.42,-3.70", madridAndroid))
        assertTrue(SyncAccuracyCity.matchesCity("40.44,-3.72", madridAndroid)) // within 0.05°
        assertFalse(SyncAccuracyCity.matchesCity("41.39,2.17", madridAndroid)) // Barcelona

        // Antimeridian wrap matching
        val fijiCity = City(id = "fiji", name = "Taveuni", latitude = -16.80, longitude = -179.98)
        assertTrue(SyncAccuracyCity.matchesCity("-16.80,179.99", fijiCity))
    }

    @Test
    fun `caps enforce max 16 cities, 600 buckets, 180 pending, and stay strictly under 512 KB SKS1 frame`() {
        val now = dayStartUtc + 20 * hourMs
        val oversizedCities = (0 until 24).map { cityIdx ->
            val lat = 10.0 + cityIdx * 2.0
            val lon = -10.0 + cityIdx * 2.0
            val coordKey = SyncAccuracyCity.canonicalCoordKey(lat, lon)
            val buckets = (0 until 20).flatMap { dayOffset ->
                listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON).map { model ->
                    AccuracyBucket(
                        modelWireId = model.wireId,
                        utcDay = utcDay - dayOffset,
                        leadHours = 6,
                        sampleCount = 3,
                        temperatureCount = 3,
                        temperatureErrorSum = 1.5,
                        windCount = 3,
                        windErrorSum = 2.0,
                        rainCount = 3,
                        rainHits = 2,
                        verifiedHoursMask = (1 shl 6) or (1 shl 12) or (1 shl 18),
                    )
                }
            }
            val pending = (0 until 15).map { idx ->
                AccuracySnapshot(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    leadHours = 6,
                    targetEpochMillis = now + (idx + 1) * hourMs,
                    temperatureC = 15.0 + idx * 0.1,
                    windSpeedMs = 3.0,
                    precipitationMm = 0.1,
                )
            }
            SyncAccuracyCity(
                coordKey = coordKey,
                cityName = "City $cityIdx",
                buckets = buckets,
                pending = pending,
            )
        }

        val sanitized = SyncAccuracy(updatedAt = now, cities = oversizedCities).sanitized(nowMillis = now)
        assertTrue(sanitized.cities.size <= SyncAccuracy.MAX_ACCURACY_CITIES)
        assertTrue(sanitized.cities.sumOf { it.buckets.size } <= SyncAccuracy.MAX_ACCURACY_BUCKETS)
        assertTrue(sanitized.cities.sumOf { it.pending.size } <= SyncAccuracy.MAX_ACCURACY_PENDING)

        val bundle = SyncBundle(schemaVersion = 1, accuracy = sanitized)
        val session = SyncSession(passphrase = "mesh-cap-test", deviceName = "pixel")
        val (frame, _) = session.createRequest(SyncEnvelope.TYPE_SYNC_EXCHANGE, bundle = bundle, nowMillis = now)
        assertTrue(
            frame.toByteArray(Charsets.UTF_8).size < TailscaleSyncCrypto.MAX_FRAME_BYTES,
            "Sealed SKS1 frame must remain safely below 512 KB (was ${frame.length} bytes)",
        )
    }

    @Test
    fun `corrupt SyncAccuracy JSON salvages valid entries without crashing or wiping other SyncBundle sections`() {
        val corruptJson = """
            {
              "schemaVersion": 1,
              "units": {"updatedAt": 1797940800000, "temperature": "C", "speed": "km/h"},
              "accuracy": {
                "updatedAt": 1797940800000,
                "cities": [
                  "not-an-object",
                  {"coordKey": "invalid-coords", "cityName": "Broken", "buckets": []},
                  {
                    "coordKey": "40.42,-3.70",
                    "cityName": "Madrid",
                    "buckets": [
                      {"m": "unknown_model", "d": $utcDay, "l": 6, "n": 1},
                      {"m": "ecmwf_ifs", "d": $utcDay, "l": 99, "n": 1},
                      {"m": "ecmwf_ifs", "d": $utcDay, "l": 6, "n": 2, "cn": 2, "ce": 1.0, "hm": 64}
                    ],
                    "pending": [
                      {"m": "gfs", "l": 6, "t": "bad-timestamp"},
                      {"m": "gfs", "l": 6, "t": ${dayStartUtc + 12 * hourMs}, "c": 14.0}
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val decoded = SyncBundle.decodeFromJson(corruptJson)
        assertEquals("C", decoded.units?.temperature)
        val decodedAccuracy = decoded.accuracy
        assertNotNull(decodedAccuracy)
        assertEquals(1, decodedAccuracy!!.cities.size)
        assertEquals("40.42,-3.70", decodedAccuracy.cities[0].coordKey)
        assertEquals(1, decodedAccuracy.cities[0].buckets.size)
        assertEquals(1, decodedAccuracy.cities[0].pending.size)

        // Completely wrong type for accuracy returns null accuracy while keeping units intact
        val nonObjectAccuracy = """
            {"schemaVersion": 1, "units": {"updatedAt": 100, "temperature": "F", "speed": "mph"}, "accuracy": "corrupted"}
        """.trimIndent()
        val decoded2 = SyncBundle.decodeFromJson(nonObjectAccuracy)
        assertEquals("F", decoded2.units?.temperature)
        assertEquals(null, decoded2.accuracy)
    }

    @Test
    fun `end-to-end SyncBundleBridge pools peer accuracy into AppStore across differing local city UUIDs`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val store = AppStore(tempDir)
        val now = dayStartUtc + 20 * hourMs
        val localCity = City(
            id = "android-local-madrid",
            name = "Madrid",
            country = "Spain",
            latitude = 40.4168,
            longitude = -3.7038,
            timeZoneId = "Europe/Madrid",
        )
        val localHistory = AccuracyHistoryFile(
            cityId = localCity.id,
            buckets = listOf(
                AccuracyBucket(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    utcDay = utcDay,
                    leadHours = 6,
                    sampleCount = 1,
                    temperatureCount = 1,
                    temperatureErrorSum = 0.5,
                    verifiedHoursMask = 1 shl 6,
                ),
            ),
        )
        store.writeAccuracyHistory(localHistory)

        val outgoing = SyncBundleBridge.buildOutgoingAccuracy(
            cities = listOf(localCity),
            historiesByCityId = store.readAccuracyHistories(listOf(localCity)),
            nowMillis = now,
        )
        assertNotNull(outgoing)

        val peerBundle = SyncBundle(
            schemaVersion = 1,
            accuracy = SyncAccuracy(
                updatedAt = now,
                cities = listOf(
                    SyncAccuracyCity(
                        coordKey = "40.42,-3.70",
                        cityName = "Madrid",
                        buckets = listOf(
                            AccuracyBucket(
                                modelWireId = WeatherModel.ECMWF.wireId,
                                utcDay = utcDay,
                                leadHours = 6,
                                sampleCount = 1,
                                temperatureCount = 1,
                                temperatureErrorSum = 0.7,
                                verifiedHoursMask = 1 shl 12,
                            ),
                        ),
                    ),
                ),
            ),
        )

        val merged = SyncBundle.merge(
            local = SyncBundle(schemaVersion = 1, accuracy = outgoing),
            remote = peerBundle,
            nowMillis = now,
        )
        val mergedAccuracy = merged.bundle.accuracy!!
        val matchedCity = SyncBundleBridge.matchLocalCitiesForAccuracy(
            mergedAccuracy.cities.single(),
            listOf(localCity),
        ).single()

        store.updateAccuracyHistory(matchedCity.id) { existing ->
            AccuracyEngine.mergeHistories(
                local = existing,
                remote = mergedAccuracy.cities.single().toHistoryFile(matchedCity.id),
                nowMillis = now,
            )
        }

        val reloaded = store.readAccuracyHistory(localCity.id)
        assertEquals(1, reloaded.buckets.size)
        assertEquals(2, reloaded.buckets[0].sampleCount)
        assertEquals(1.2, reloaded.buckets[0].temperatureErrorSum, 1e-6)
        assertEquals((1 shl 6) or (1 shl 12), reloaded.buckets[0].verifiedHoursMask)
    }
}
