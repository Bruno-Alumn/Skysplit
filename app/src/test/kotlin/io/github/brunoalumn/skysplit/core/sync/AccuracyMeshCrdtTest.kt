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

    @Test
    fun `corrupt hm masks (negative, high bits, popcount greater than sampleCount, zero sampleCount) are sanitized safely`() {
        val now = dayStartUtc + 20 * hourMs
        val negativeHm = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            temperatureCount = 5, // exceeds sampleCount!
            temperatureErrorSum = 0.5,
            windCount = 3,
            windErrorSum = 0.4,
            rainCount = 4,
            rainHits = 3,
            verifiedHoursMask = -1, // MUST NOT become 0x00FF_FFFF!
        )
        val highBitsHm = AccuracyBucket(
            modelWireId = WeatherModel.GFS.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            temperatureCount = 1,
            temperatureErrorSum = 0.5,
            verifiedHoursMask = 0x0100_0040, // bit 24 set (> 0xFFFFFF)
        )
        val popcountTooHigh = AccuracyBucket(
            modelWireId = WeatherModel.ICON.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 2,
            temperatureCount = 2,
            temperatureErrorSum = 1.0,
            verifiedHoursMask = 0x0000_001F, // 5 bits > sampleCount 2
        )
        val zeroSamplesWithMask = AccuracyBucket(
            modelWireId = WeatherModel.MET_NORWAY.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 0,
            verifiedHoursMask = 1 shl 6,
        )
        val pendingHour6 = AccuracySnapshot(
            modelWireId = WeatherModel.ECMWF.wireId,
            leadHours = 6,
            targetEpochMillis = dayStartUtc + 6 * hourMs,
            temperatureC = 14.0,
        )

        val merged = AccuracyEngine.mergeHistories(
            local = AccuracyHistoryFile(cityId = "madrid", pending = listOf(pendingHour6)),
            remote = AccuracyHistoryFile(
                cityId = "peer",
                buckets = listOf(negativeHm, highBitsHm, popcountTooHigh, zeroSamplesWithMask),
            ),
            nowMillis = now,
        )

        // zeroSamplesWithMask must be dropped completely
        assertEquals(3, merged.buckets.size)
        assertTrue(merged.buckets.none { it.modelWireId == WeatherModel.MET_NORWAY.wireId })

        val ecmwf = merged.buckets.first { it.modelWireId == WeatherModel.ECMWF.wireId }
        assertEquals(0, ecmwf.verifiedHoursMask, "Negative hm=-1 must reset to 0, never 0xFFFFFF")
        assertEquals(1, ecmwf.temperatureCount, "temperatureCount must clamp to sampleCount")
        assertEquals(1, ecmwf.windCount, "windCount must clamp to sampleCount")
        assertEquals(1, ecmwf.rainCount, "rainCount must clamp to sampleCount")
        // Pending snapshot at hour 6 must NOT be falsely dropped by corrupted hm=-1!
        assertEquals(1, merged.pending.size)

        val gfs = merged.buckets.first { it.modelWireId == WeatherModel.GFS.wireId }
        assertEquals(0, gfs.verifiedHoursMask, "hm with bits above bit 23 must reset to 0")

        val icon = merged.buckets.first { it.modelWireId == WeatherModel.ICON.wireId }
        assertEquals(0, icon.verifiedHoursMask, "hm with popcount > sampleCount must reset to 0")

        // Wire JSON decoding of hm=-1 and hm=0x01000040 also zeroes them
        val wireJson = """
            {
              "schemaVersion": 1,
              "accuracy": {
                "updatedAt": $now,
                "cities": [{
                  "coordKey": "40.42,-3.70",
                  "cityName": "Madrid",
                  "buckets": [
                    {"m":"ecmwf_ifs","d":$utcDay,"l":6,"n":1,"cn":1,"ce":0.5,"hm":-1},
                    {"m":"gfs","d":$utcDay,"l":6,"n":1,"cn":1,"ce":0.5,"hm":16777280},
                    {"m":"icon","d":$utcDay,"l":6,"n":0,"hm":64}
                  ]
                }]
              }
            }
        """.trimIndent()
        val decoded = SyncBundle.decodeFromJson(wireJson)
        val buckets = decoded.accuracy!!.cities.single().buckets
        assertEquals(2, buckets.size)
        assertTrue(buckets.all { it.verifiedHoursMask == 0 })
    }

    @Test
    fun `duplicate buckets in single peer payload never double-count and tie-breakers are strictly commutative`() {
        val now = dayStartUtc + 20 * hourMs
        val dupBucket = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 2,
            temperatureCount = 2,
            temperatureErrorSum = 1.0,
            verifiedHoursMask = (1 shl 6) or (1 shl 12),
        )
        val mergedDup = AccuracyEngine.mergeHistories(
            local = AccuracyHistoryFile(cityId = "madrid"),
            remote = AccuracyHistoryFile(cityId = "peer", buckets = listOf(dupBucket, dupBucket)),
            nowMillis = now,
        )
        assertEquals(1, mergedDup.buckets.size)
        assertEquals(2, mergedDup.buckets[0].sampleCount, "Duplicate bucket in peer payload must not double-count")

        // Tie-break commutativity when sampleCount, hm, metricSum, relativeCount, errors, rainHits are equal
        // but temperatureBiasSum differs (+1.0 vs -1.0)
        val warmBias = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            temperatureCount = 1,
            temperatureErrorSum = 1.0,
            temperatureBiasSum = 1.0,
            verifiedHoursMask = 1 shl 6,
        )
        val coolBias = warmBias.copy(temperatureBiasSum = -1.0)
        assertEquals(
            AccuracyEngine.mergeBucket(warmBias, coolBias),
            AccuracyEngine.mergeBucket(coolBias, warmBias),
            "mergeBucket must be commutative on bias tie-break",
        )

        // Tie-break commutativity when temp-only vs wind-only (same metric sum = 1)
        val tempOnly = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            temperatureCount = 1,
            temperatureErrorSum = 0.0,
            verifiedHoursMask = 1 shl 6,
        )
        val windOnly = AccuracyBucket(
            modelWireId = WeatherModel.ECMWF.wireId,
            utcDay = utcDay,
            leadHours = 6,
            sampleCount = 1,
            windCount = 1,
            windErrorSum = 0.0,
            verifiedHoursMask = 1 shl 6,
        )
        assertEquals(
            AccuracyEngine.mergeBucket(tempOnly, windOnly),
            AccuracyEngine.mergeBucket(windOnly, tempOnly),
            "mergeBucket must be commutative on metric-count tie-break",
        )

        // Pending snapshot tie-break commutativity on rainStartEpochMillis & disjoint optional fields
        val snapA = AccuracySnapshot(
            modelWireId = WeatherModel.ECMWF.wireId,
            leadHours = 6,
            targetEpochMillis = dayStartUtc + 12 * hourMs,
            temperatureC = 14.0,
            rainStartEpochMillis = dayStartUtc + 10 * hourMs,
            rainHours = 3,
        )
        val snapB = snapA.copy(rainStartEpochMillis = dayStartUtc + 11 * hourMs)
        val hAB = AccuracyEngine.mergeHistories(
            AccuracyHistoryFile(cityId = "m", pending = listOf(snapA)),
            AccuracyHistoryFile(cityId = "m", pending = listOf(snapB)),
            nowMillis = dayStartUtc + 10 * hourMs,
        )
        val hBA = AccuracyEngine.mergeHistories(
            AccuracyHistoryFile(cityId = "m", pending = listOf(snapB)),
            AccuracyHistoryFile(cityId = "m", pending = listOf(snapA)),
            nowMillis = dayStartUtc + 10 * hourMs,
        )
        assertEquals(hAB.pending, hBA.pending, "Pending snapshot merge must be commutative on rainStart tie-break")
    }

    @Test
    fun `UTC midnight, DST transitions, and leap-day 2024-02-29 and 2028-02-29 rollovers prune 30-day window cleanly`() {
        // 2024-02-29T23:00:00Z (leap day!) -> 2024-03-01T00:00:00Z
        val leap2024Start = 1_709_164_800_000L // 2024-02-29T00:00:00Z
        val leap2024Day = AccuracyEngine.utcDay(leap2024Start)
        val mar1Day2024 = AccuracyEngine.utcDay(leap2024Start + dayMs)
        assertEquals(leap2024Day + 1, mar1Day2024)
        assertEquals(1 shl 23, AccuracyEngine.utcHourBit(leap2024Start + 23 * hourMs))
        assertEquals(1 shl 0, AccuracyEngine.utcHourBit(leap2024Start + 24 * hourMs))

        // 2028-02-29T00:00:00Z (next leap day!)
        val leap2028Start = 1_835_395_200_000L // 2028-02-29T00:00:00Z
        val leap2028Day = AccuracyEngine.utcDay(leap2028Start)
        // Exactly 30 days inclusive: [today - 29 .. today]
        val nowAfterLeap2028 = leap2028Start + 29L * dayMs + 12 * hourMs // 2028-03-29T12:00:00Z
        val historyLeap = AccuracyHistoryFile(
            cityId = "madrid",
            buckets = listOf(
                AccuracyBucket(WeatherModel.ECMWF.wireId, leap2028Day - 1, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1),
                AccuracyBucket(WeatherModel.ECMWF.wireId, leap2028Day, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1),
                AccuracyBucket(WeatherModel.ECMWF.wireId, leap2028Day + 29, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1),
                AccuracyBucket(WeatherModel.ECMWF.wireId, leap2028Day + 30, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1), // future day
            ),
        )
        val prunedLeap = AccuracyEngine.prune(historyLeap, nowMillis = nowAfterLeap2028)
        assertEquals(listOf(leap2028Day, leap2028Day + 29), prunedLeap.buckets.map { it.utcDay }.sorted())

        // DST spring-forward (2026-03-29 Europe/Madrid) & fall-back (2026-10-25 Europe/Madrid):
        // UTC hours 0..23 remain contiguous 24-bit masks with zero gap or overlap.
        val dstFallBackUtc = 1_792_886_400_000L // 2026-10-25T00:00:00Z
        val dstHistory = AccuracyHistoryFile(
            cityId = "madrid",
            pending = (0 until 24).map { h ->
                AccuracySnapshot(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    leadHours = 6,
                    targetEpochMillis = dstFallBackUtc + h * hourMs,
                    temperatureC = 12.0,
                )
            },
        )
        val observations = (0 until 24).map { h ->
            HourlyObservation(epochMillis = dstFallBackUtc + h * hourMs, temperatureC = 12.5)
        }
        val verifiedDst = AccuracyEngine.verify(dstHistory, observations, nowMillis = dstFallBackUtc + 25 * hourMs)
        assertEquals(1, verifiedDst.buckets.size)
        assertEquals(24, verifiedDst.buckets[0].sampleCount)
        assertEquals(AccuracyEngine.VALID_HOURS_MASK, verifiedDst.buckets[0].verifiedHoursMask)

        // Re-verifying the same already-verified UTC hour must NOT double-count!
        val duplicatePending = AccuracySnapshot(
            modelWireId = WeatherModel.ECMWF.wireId,
            leadHours = 6,
            targetEpochMillis = dstFallBackUtc + 6 * hourMs,
            temperatureC = 12.0,
        )
        val reVerified = AccuracyEngine.verify(
            verifiedDst.copy(pending = listOf(duplicatePending)),
            observations,
            nowMillis = dstFallBackUtc + 25 * hourMs,
        )
        assertEquals(24, reVerified.buckets[0].sampleCount)
        assertTrue(reVerified.pending.isEmpty())

        // Extreme Long timestamp must not overflow utcDay into the 30-day window
        val extremeDay = AccuracyEngine.utcDay(Long.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, extremeDay)
        val minDay = AccuracyEngine.utcDay(Long.MIN_VALUE)
        assertEquals(Int.MIN_VALUE, minDay)
    }

    @Test
    fun `canonicalCoordKey handles signed-zero, half-centidegree, polar, antimeridian, and commutative proximity merge`() {
        assertEquals("0.00,0.00", SyncAccuracyCity.canonicalCoordKey(-0.0, -0.0))
        assertEquals("0.00,0.00", SyncAccuracyCity.canonicalCoordKey(-0.0049, -0.0049))
        assertEquals("-0.01,0.01", SyncAccuracyCity.canonicalCoordKey(-0.005, 0.005))
        assertEquals("0.13,-0.13", SyncAccuracyCity.canonicalCoordKey(0.125, -0.125)) // exact binary half-centidegree (half-away-from-zero)
        assertEquals("40.13,-3.63", SyncAccuracyCity.canonicalCoordKey(40.125, -3.625))
        assertEquals("90.00,0.00", SyncAccuracyCity.canonicalCoordKey(89.995, 123.45))
        assertEquals("-90.00,0.00", SyncAccuracyCity.canonicalCoordKey(-89.995, -179.99))
        assertEquals("16.80,180.00", SyncAccuracyCity.canonicalCoordKey(16.80, -179.995))
        assertEquals("16.80,180.00", SyncAccuracyCity.canonicalCoordKey(16.80, 179.995))

        // City.coordKey matches SyncAccuracyCity.canonicalCoordKey exactly
        val testCity = City(id = "half", name = "Half", latitude = 0.125, longitude = -179.995)
        assertEquals("0.13,180.00", testCity.coordKey)
        assertEquals(SyncAccuracyCity.canonicalCoordKey(testCity.latitude, testCity.longitude), testCity.coordKey)

        // Proximity-matched SyncAccuracy.merge(A, B) MUST equal SyncAccuracy.merge(B, A)
        val now = dayStartUtc + 20 * hourMs
        val accA = SyncAccuracy(
            updatedAt = now,
            cities = listOf(
                SyncAccuracyCity(
                    coordKey = "40.42,-3.70",
                    cityName = "Madrid",
                    buckets = listOf(
                        AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.4, verifiedHoursMask = 1 shl 6),
                    ),
                ),
            ),
        )
        val accB = SyncAccuracy(
            updatedAt = now,
            cities = listOf(
                SyncAccuracyCity(
                    coordKey = "40.44,-3.72",
                    cityName = "Madrid Centro",
                    buckets = listOf(
                        AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.6, verifiedHoursMask = 1 shl 12),
                    ),
                ),
            ),
        )
        val (mergedAB, _) = SyncAccuracy.merge(accA, accB, nowMillis = now)
        val (mergedBA, _) = SyncAccuracy.merge(accB, accA, nowMillis = now)
        assertEquals(mergedAB, mergedBA, "Proximity-matched SyncAccuracy.merge must be commutative")
        assertEquals("40.42,-3.70", mergedAB!!.cities.single().coordKey)
    }

    @Test
    fun `actual sealed SKS1 encrypted frame stays at or under 512 KB even with 50 UTF-8 cities, 32 max API keys, and full accuracy`() {
        val now = dayStartUtc + 20 * hourMs
        val heavyCities = (0 until SyncBundle.MAX_SYNC_CITIES).map { idx ->
            SyncCity(
                name = "Zürich-São-Paulo-東京-City-$idx-" + "é".repeat(40),
                country = "España-Deutschland-" + "ü".repeat(30),
                latitude = -40.0 + idx * 1.5,
                longitude = -100.0 + idx * 3.0,
                timeZone = "Europe/Madrid",
            )
        }
        val heavyApiKeys = (0 until SyncBundle.MAX_SYNC_API_KEYS).associate { idx ->
            "provider_key_$idx" to "k".repeat(SyncApiKeys.MAX_KEY_LENGTH)
        }
        val heavyAccuracyCities = (0 until SyncAccuracy.MAX_ACCURACY_CITIES).map { cityIdx ->
            val coordKey = SyncAccuracyCity.canonicalCoordKey(10.0 + cityIdx * 2.0, -10.0 + cityIdx * 2.0)
            val buckets = (0 until 20).flatMap { dayOffset ->
                listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON).map { model ->
                    AccuracyBucket(
                        modelWireId = model.wireId,
                        utcDay = utcDay - dayOffset,
                        leadHours = 6,
                        sampleCount = 4,
                        temperatureCount = 4,
                        temperatureErrorSum = 3.123456,
                        windCount = 4,
                        windErrorSum = 4.654321,
                        rainCount = 4,
                        rainHits = 3,
                        relativeCount = 4,
                        relativeScoreSum = 12.345678,
                        temperatureBiasSum = 1.234567,
                        windBiasSum = -1.111111,
                        rainFalseAlarms = 1,
                        temperatureRelativeCount = 4,
                        temperatureRelativeSum = 8.765432,
                        rainRelativeCount = 4,
                        rainRelativeSum = 4.321098,
                        windRelativeCount = 4,
                        windRelativeSum = -2.345678,
                        verifiedHoursMask = 0x0F,
                    )
                }
            }
            val pending = (0 until 12).map { idx ->
                AccuracySnapshot(
                    modelWireId = WeatherModel.ECMWF.wireId,
                    leadHours = 6,
                    targetEpochMillis = now + (idx + 1) * hourMs,
                    temperatureC = 15.25 + idx,
                    windSpeedMs = 4.75,
                    precipitationMm = 1.25,
                    rainStartEpochMillis = now + idx * hourMs,
                    rainHours = 3,
                )
            }
            SyncAccuracyCity(
                coordKey = coordKey,
                cityName = "A".repeat(120),
                buckets = buckets,
                pending = pending,
            )
        }

        val fullBundle = SyncBundle(
            schemaVersion = 1,
            cities = SyncCities(updatedAt = now, items = heavyCities),
            compareModels = SyncCompareModels(updatedAt = now, selectedIds = WeatherModel.entries.map { it.wireId }),
            units = SyncUnits(updatedAt = now, temperature = "C", speed = "km/h", precipitation = "mm", clock24h = true, pressure = "hpa"),
            preferences = SyncPreferences(updatedAt = now, outdoorPreset = "CYCLING"),
            apiKeys = SyncApiKeys(updatedAt = now, keys = heavyApiKeys),
            accuracy = SyncAccuracy(updatedAt = now, cities = heavyAccuracyCities).sanitized(nowMillis = now),
        )

        val session = SyncSession(passphrase = "heavy-frame-cap-pass", deviceName = "Pixel 9 Pro Max Ultra")
        val (frame, sentEnvelope) = session.createRequest(
            type = SyncEnvelope.TYPE_SYNC_EXCHANGE,
            bundle = fullBundle,
            nowMillis = now,
        )
        val actualFrameBytes = frame.toByteArray(Charsets.UTF_8).size
        val encodedEnvBytes = SyncBundle.JSON.encodeToString(SyncEnvelope.serializer(), sentEnvelope).toByteArray(Charsets.UTF_8).size
        assertEquals(
            TailscaleSyncCrypto.sealedFrameByteLength(encodedEnvBytes),
            actualFrameBytes,
            "sealedFrameByteLength must match actual sealed SKS1 frame byte length exactly",
        )
        assertTrue(
            actualFrameBytes <= TailscaleSyncCrypto.MAX_FRAME_BYTES,
            "Actual sealed SKS1 frame must fit <= 512 KB (was $actualFrameBytes bytes)",
        )

        // Round-trip open succeeds and preserves all non-accuracy sections intact
        val opened = session.open(frame)
        assertEquals(SyncBundle.MAX_SYNC_CITIES, opened.bundle?.cities?.items?.size)
        assertEquals(SyncBundle.MAX_SYNC_API_KEYS, opened.bundle?.apiKeys?.keys?.size)
        assertNotNull(opened.bundle?.accuracy)
    }

    @Test
    fun `pending snapshot sanitization handles expiry, future skew, sub-hour flooring, invalid leads, huge rainHours, and poisoned rainStart`() {
        val now = dayStartUtc + 12 * hourMs
        val validTarget = dayStartUtc + 18 * hourMs
        val snapshots = listOf(
            // Expired (> 72h old)
            AccuracySnapshot(WeatherModel.ECMWF.wireId, 6, now - 73 * hourMs, temperatureC = 10.0),
            // Far future (> now + 25h)
            AccuracySnapshot(WeatherModel.ECMWF.wireId, 6, now + 30 * hourMs, temperatureC = 10.0),
            // Non-positive timestamp
            AccuracySnapshot(WeatherModel.ECMWF.wireId, 6, 0L, temperatureC = 10.0),
            // Invalid leadHours
            AccuracySnapshot(WeatherModel.ECMWF.wireId, 99, validTarget, temperatureC = 10.0),
            AccuracySnapshot(WeatherModel.ECMWF.wireId, 0, validTarget, temperatureC = 10.0),
            // Sub-hour jitter on same target + huge rainHours + poisoned rainStart = Long.MAX_VALUE
            AccuracySnapshot(
                modelWireId = WeatherModel.GFS.wireId,
                leadHours = 6,
                targetEpochMillis = validTarget + 1_234L,
                temperatureC = 15.0,
                rainStartEpochMillis = Long.MAX_VALUE - 500L,
                rainHours = 1_000_000,
            ),
            // Exact hour duplicate of the jittered snapshot (richer with windSpeedMs)
            AccuracySnapshot(
                modelWireId = WeatherModel.GFS.wireId,
                leadHours = 6,
                targetEpochMillis = validTarget,
                temperatureC = 15.0,
                windSpeedMs = 4.0,
                rainHours = 3,
            ),
        )

        val merged = AccuracyEngine.mergeHistories(
            local = AccuracyHistoryFile(cityId = "madrid", pending = snapshots),
            remote = AccuracyHistoryFile(cityId = "peer"),
            nowMillis = now,
        )
        assertEquals(1, merged.pending.size, "Jittered & exact hour snapshots must dedup to 1")
        val kept = merged.pending.single()
        assertEquals(validTarget, kept.targetEpochMillis, "targetEpochMillis must floor to UTC hour")
        assertEquals(4.0, kept.windSpeedMs)
        assertTrue(kept.rainHours in 1..AccuracyEngine.MAX_SNAPSHOT_RAIN_HOURS)
        assertTrue(kept.maturityEpochMillis > kept.targetEpochMillis)

        // Legacy peer omitting accuracy and hm still merges cleanly
        val legacyJson = """
            {"schemaVersion": 1, "units": {"updatedAt": $now, "temperature": "C", "speed": "km/h"}}
        """.trimIndent()
        val legacyBundle = SyncBundle.decodeFromJson(legacyJson)
        val localWithAcc = SyncBundle(
            schemaVersion = 1,
            accuracy = SyncAccuracy(
                updatedAt = now,
                cities = listOf(
                    SyncAccuracyCity(
                        coordKey = "40.42,-3.70",
                        cityName = "Madrid",
                        buckets = listOf(
                            AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 2, temperatureCount = 2, temperatureErrorSum = 1.0, verifiedHoursMask = 3),
                        ),
                    ),
                ),
            ),
        )
        val mergedLegacy = SyncBundle.merge(localWithAcc, legacyBundle, nowMillis = now)
        assertEquals(localWithAcc.accuracy, mergedLegacy.bundle.accuracy)
    }

    @Test
    fun `deterministic 3-peer CRDT fuzz test guarantees idempotency, commutativity, disjoint associativity, and zero double-counting`() {
        val now = dayStartUtc + 20 * hourMs
        val rng = java.util.Random(20261226L)
        val models = listOf(WeatherModel.ECMWF, WeatherModel.GFS, WeatherModel.ICON)

        fun randomHistory(cityId: String, hourSubset: Int? = null): AccuracyHistoryFile {
            val buckets = ArrayList<AccuracyBucket>()
            val pending = ArrayList<AccuracySnapshot>()
            repeat(rng.nextInt(5) + 1) {
                val model = models[rng.nextInt(models.size)]
                val day = utcDay - rng.nextInt(4)
                val lead = AccuracyEngine.LEAD_HOURS[rng.nextInt(AccuracyEngine.LEAD_HOURS.size)]
                val rawMask = hourSubset ?: when (rng.nextInt(6)) {
                    0 -> 0 // legacy
                    1 -> -1 // corrupt negative
                    2 -> 0x0100_0000 or (1 shl rng.nextInt(24)) // corrupt high bit
                    else -> {
                        var m = 0
                        repeat(rng.nextInt(4) + 1) { m = m or (1 shl rng.nextInt(24)) }
                        m
                    }
                }
                val bits = if (rawMask in 1..AccuracyEngine.VALID_HOURS_MASK) Integer.bitCount(rawMask) else 0
                val n = maxOf(bits, rng.nextInt(5) + 1)
                val tempCount = rng.nextInt(n + 1)
                val tempErr = tempCount * (rng.nextInt(30) / 10.0)
                val tempBias = if (rng.nextBoolean()) tempErr * 0.5 else -tempErr * 0.5
                val windCount = rng.nextInt(n + 1)
                val windErr = windCount * (rng.nextInt(25) / 10.0)
                val rainCount = rng.nextInt(n + 1)
                val rainHits = rng.nextInt(rainCount + 1)
                buckets.add(
                    AccuracyBucket(
                        modelWireId = model.wireId,
                        utcDay = day,
                        leadHours = lead,
                        sampleCount = n,
                        temperatureCount = tempCount,
                        temperatureErrorSum = tempErr,
                        temperatureBiasSum = tempBias,
                        windCount = windCount,
                        windErrorSum = windErr,
                        rainCount = rainCount,
                        rainHits = rainHits,
                        verifiedHoursMask = rawMask,
                    ),
                )
            }
            repeat(rng.nextInt(4)) {
                val model = models[rng.nextInt(models.size)]
                val lead = AccuracyEngine.LEAD_HOURS[rng.nextInt(AccuracyEngine.LEAD_HOURS.size)]
                val target = dayStartUtc + rng.nextInt(24) * hourMs + rng.nextInt(60) * 60_000L
                pending.add(
                    AccuracySnapshot(
                        modelWireId = model.wireId,
                        leadHours = lead,
                        targetEpochMillis = target,
                        temperatureC = if (rng.nextBoolean()) 10.0 + rng.nextInt(15) else null,
                        windSpeedMs = if (rng.nextBoolean()) 1.0 + rng.nextInt(10) else null,
                        precipitationMm = if (rng.nextBoolean()) rng.nextInt(5) * 0.5 else 0.0,
                        rainHours = rng.nextInt(6) + 1,
                    ),
                )
            }
            return AccuracyHistoryFile(cityId = cityId, pending = pending, buckets = buckets)
        }

        // 200 deterministic fuzz trials for arbitrary 2-peer commutativity & idempotency + 3-peer disjoint associativity
        repeat(200) { seed ->
            val a = randomHistory("peer-a")
            val b = randomHistory("peer-b")

            val ab = AccuracyEngine.mergeHistories(a, b, nowMillis = now)
            val ba = AccuracyEngine.mergeHistories(b, a, nowMillis = now)

            // Commutativity (ignoring cityId which prefers local)
            assertEquals(ab.buckets.sortedBy { "${it.utcDay}|${it.modelWireId}|${it.leadHours}" },
                ba.buckets.sortedBy { "${it.utcDay}|${it.modelWireId}|${it.leadHours}" },
                "Fuzz trial $seed: buckets not commutative")
            assertEquals(ab.pending.sortedBy { "${it.targetEpochMillis}|${it.leadHours}|${it.modelWireId}" },
                ba.pending.sortedBy { "${it.targetEpochMillis}|${it.leadHours}|${it.modelWireId}" },
                "Fuzz trial $seed: pending not commutative")

            // Strict idempotency
            val abb = AccuracyEngine.mergeHistories(ab, b, nowMillis = now)
            val aba = AccuracyEngine.mergeHistories(ab, a, nowMillis = now)
            val abab = AccuracyEngine.mergeHistories(ab, ab, nowMillis = now)
            assertEquals(ab.buckets, abb.buckets, "Fuzz trial $seed: merge(merge(a,b),b) not idempotent")
            assertEquals(ab.buckets, aba.buckets, "Fuzz trial $seed: merge(merge(a,b),a) not idempotent")
            assertEquals(ab.buckets, abab.buckets, "Fuzz trial $seed: merge(ab,ab) not idempotent")
            assertEquals(ab.pending, abb.pending)

            // Invariants on every merged bucket
            for (bucket in ab.buckets) {
                assertTrue(bucket.sampleCount > 0)
                assertTrue(bucket.verifiedHoursMask in 0..AccuracyEngine.VALID_HOURS_MASK)
                assertTrue(Integer.bitCount(bucket.verifiedHoursMask) <= bucket.sampleCount)
                assertTrue(bucket.temperatureCount <= bucket.sampleCount)
                assertTrue(bucket.windCount <= bucket.sampleCount)
                assertTrue(bucket.rainCount <= bucket.sampleCount)
            }

            // Disjoint 3-peer associativity: hours {0..7}, {8..15}, {16..23}
            val p1 = randomHistory("p1", hourSubset = (1 shl rng.nextInt(8)))
            val p2 = randomHistory("p2", hourSubset = (1 shl (8 + rng.nextInt(8))))
            val p3 = randomHistory("p3", hourSubset = (1 shl (16 + rng.nextInt(8))))
            val leftAssoc = AccuracyEngine.mergeHistories(
                AccuracyEngine.mergeHistories(p1, p2, nowMillis = now),
                p3,
                nowMillis = now,
            )
            val rightAssoc = AccuracyEngine.mergeHistories(
                p1,
                AccuracyEngine.mergeHistories(p2, p3, nowMillis = now),
                nowMillis = now,
            )
            val sortKey: (AccuracyBucket) -> String = { "${it.utcDay}|${it.modelWireId}|${it.leadHours}" }
            val leftSorted = leftAssoc.buckets.sortedBy(sortKey)
            val rightSorted = rightAssoc.buckets.sortedBy(sortKey)
            assertEquals(leftSorted.size, rightSorted.size)
            for (i in leftSorted.indices) {
                assertEquals(leftSorted[i].sampleCount, rightSorted[i].sampleCount, "Fuzz trial $seed: 3-peer disjoint sampleCount drift")
                assertEquals(leftSorted[i].verifiedHoursMask, rightSorted[i].verifiedHoursMask, "Fuzz trial $seed: 3-peer disjoint hm drift")
                assertEquals(leftSorted[i].temperatureErrorSum, rightSorted[i].temperatureErrorSum, 1e-9)
                assertEquals(leftSorted[i].windErrorSum, rightSorted[i].windErrorSum, 1e-9)
            }
        }

        // Partial-overlap 3-peer scenario A={0}, B={1}, C={1,2}: verify zero double-counting & gossip convergence
        val bA = AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1 shl 0)
        val bB = AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 1, temperatureCount = 1, temperatureErrorSum = 0.5, verifiedHoursMask = 1 shl 1)
        val bC = AccuracyBucket(WeatherModel.ECMWF.wireId, utcDay, 6, sampleCount = 2, temperatureCount = 2, temperatureErrorSum = 1.0, verifiedHoursMask = (1 shl 1) or (1 shl 2))
        val hA = AccuracyHistoryFile(cityId = "a", buckets = listOf(bA))
        val hB = AccuracyHistoryFile(cityId = "b", buckets = listOf(bB))
        val hC = AccuracyHistoryFile(cityId = "c", buckets = listOf(bC))

        // Once Peer 1 ({A,B,C}) and Peer 3 ({C,A}) gossip, both converge idempotently to {0,1,2} (n=3) with zero double-counting
        val abThenC = AccuracyEngine.mergeHistories(AccuracyEngine.mergeHistories(hA, hB, now), hC, now)
        val bcThenA = AccuracyEngine.mergeHistories(hA, AccuracyEngine.mergeHistories(hB, hC, now), now)
        val gossipConverged = AccuracyEngine.mergeHistories(abThenC, bcThenA, now)
        assertEquals(3, gossipConverged.buckets.single().sampleCount)
        assertEquals((1 shl 0) or (1 shl 1) or (1 shl 2), gossipConverged.buckets.single().verifiedHoursMask)
        assertEquals(gossipConverged.buckets, AccuracyEngine.mergeHistories(gossipConverged, hA, now).buckets)
        assertEquals(gossipConverged.buckets, AccuracyEngine.mergeHistories(gossipConverged, hB, now).buckets)
        assertEquals(gossipConverged.buckets, AccuracyEngine.mergeHistories(gossipConverged, hC, now).buckets)
    }
}
