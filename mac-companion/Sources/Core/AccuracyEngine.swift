// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Compares what models said to what happened. It has no state: it returns an updated history.
/// Same rules and thresholds as Skysplit for Android.
enum AccuracyEngine {
    static let leadHours = [6, 12, 24]

    /// Below this amount in an hour, in mm, nobody would say it rained.
    static let wetThreshold = 0.2
    /// No ranking below that, it would only be luck.
    static let minSamples = 6
    static let windowInDays = 30

    /// A model that is wrong in the same way a few times may only be unlucky.
    static let minBiasSamples = 8
    /// In °C. Below that, the model is about as often too warm as too cold.
    static let minTemperatureBias = 0.5
    /// In m/s.
    static let minWindBias = 1.0
    /// Number of times a model must have been wrong about rain to tell how it is wrong.
    static let minRainErrors = 4
    /// Share of errors about rain that must be of the same kind.
    static let minRainErrorShare = 0.75

    /// From how many verified forecasts, and how many points out of 100 ahead of the next one, a model is really the
    /// best: with fewer forecasts, a difference of 5 points is common between models that are equally good.
    static let clearLeadSamples = 12
    static let clearLeadMargin = 5.0
    /// Scores are made from sums of floating-point numbers.
    static let scorePrecision = 1e-9
    /// Quantized score key (`1e-7` resolution) guaranteeing strictly transitive tie-breaks.
    static func quantizedScore(_ score: Double) -> Int64 {
        guard score.isFinite else { return Int64.min }
        let scaled = min(max(score, -1e6), 1e6) * 1e7
        return Int64(scaled.rounded())
    }

    /// Older forecasts can no longer be verified.
    static let maxPendingAge: TimeInterval = 72 * secondsPerHour
    /// Hard storage bounds preventing unbounded growth on long-running sessions or corrupted files.
    static let maxPendingSnapshots = 1_536
    static let maxBuckets = 1_024
    static let maxSnapshotRainHours = 24
    /// Safe representable epoch-second range (`0001-01-01` .. `9999-12-31`) preventing Swift `Int64(Double)` traps.
    static let minSafeEpochSeconds: Double = -62_135_596_800.0
    static let maxSafeEpochSeconds: Double = 253_402_300_799.0
    /// If we still don't know whether it rained after that time, only verify the rest.
    private static let rainPatience: TimeInterval = 36 * secondsPerHour
    /// An older forecast would be at a disadvantage.
    private static let maxForecastAge: TimeInterval = 3 * secondsPerHour

    private static let secondsPerDay: TimeInterval = 24 * secondsPerHour
    private static let epsilon = 1e-6

    // An average error of 5 °C or 5 m/s is worthless.
    private static let worstTemperatureError = 5.0
    private static let worstWindError = 5.0
    private static let minValidTempC = -95.0
    private static let maxValidTempC = 65.0
    private static let maxValidWindMs = 120.0
    private static let maxValidPrecipMm = 500.0

    private static func isValidTemp(_ value: Double) -> Bool {
        value.isFinite && (minValidTempC...maxValidTempC).contains(value)
    }

    private static func isValidWind(_ value: Double) -> Bool {
        value.isFinite && (0.0...maxValidWindMs).contains(value)
    }

    private static func isValidPrecip(_ value: Double) -> Bool {
        value.isFinite && (0.0...maxValidPrecipMm).contains(value)
    }

    /// Share of the overall score.
    static func weight(of metric: AccuracyMetric) -> Double {
        switch metric {
        case .temperature: return 0.5
        case .rain: return 0.3
        case .wind: return 0.2
        case .overall: return 1
        }
    }

    // Not limited to 0, so that the average of scores is the score of the average error.
    private static func temperatureScore(_ error: Double) -> Double { 100 * (1 - error / worstTemperatureError) }
    private static func windScore(_ error: Double) -> Double { 100 * (1 - error / worstWindError) }

    static func isWet(_ precipitation: Double) -> Bool {
        precipitation >= wetThreshold - epsilon
    }

    // MARK: - Snapshots

    /// Remembers what models currently predict for later. The same forecast can safely be given many times.
    ///
    /// Hours are counted from `now` and not from the time each forecast was fetched, so that all models are asked the
    /// same question.
    static func capture(_ history: AccuracyHistory, forecasts: [ModelForecast], now: Date) -> AccuracyHistory {
        let start = closestHour(now)
        var verifiedMasks: [BucketKey: Int] = [:]
        for bucket in history.buckets {
            let key = BucketKey(bucket)
            let mask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            verifiedMasks[key] = (verifiedMasks[key] ?? 0) | mask
        }
        var added: [ForecastSnapshot] = []
        for forecast in forecasts where abs(now.timeIntervalSince(forecast.fetchedAt)) <= maxForecastAge {
            for lead in leadHours {
                let target = start.addingTimeInterval(Double(lead) * secondsPerHour)
                let targetBucketKey = BucketKey(modelID: forecast.modelID, day: day(of: target), leadHours: lead)
                if let mask = verifiedMasks[targetBucketKey], (mask & hourMask(for: target)) != 0 {
                    continue
                }
                guard let sample = ForecastAligner.align(forecast, to: TimeGrid(start: target, size: 1))[0] else {
                    continue
                }
                let snapshot = ForecastSnapshot(
                    modelID: forecast.modelID,
                    leadHours: lead,
                    targetTime: target,
                    temperature: sample.temperature.flatMap { isValidTemp($0) ? rounded($0) : nil },
                    windSpeed: sample.windSpeed.flatMap { isValidWind($0) ? rounded($0) : nil },
                    precipitation: sample.rainAmount.flatMap { isValidPrecip($0) ? rounded($0) : nil },
                    rainStart: sample.precipitationStep?.start,
                    rainHours: min(max(sample.precipitationStep?.hours ?? 1, 1), maxSnapshotRainHours)
                )
                if snapshot.temperature == nil, snapshot.windSpeed == nil, snapshot.precipitation == nil { continue }
                // Fetching again within the same hour is not a new forecast.
                if history.pending.contains(where: snapshot.isSameTarget) || added.contains(where: snapshot.isSameTarget) {
                    continue
                }
                added.append(snapshot)
            }
        }
        var updated = history
        if !added.isEmpty {
            updated.pending += added
        }
        return prune(updated, now: now)
    }

    /// Models don't know the weather to a thousandth of a degree, and the file is smaller that way.
    private static func rounded(_ value: Double) -> Double? {
        guard value.isFinite else { return nil }
        let out = (value * 100).rounded() / 100
        return out.isFinite ? out : nil
    }

    /// Forecasts for which the hour is over.
    static func matured(_ history: AccuracyHistory, now: Date) -> [ForecastSnapshot] {
        groups(history.pending).filter { isMatured($0, now: now) }.flatMap { $0 }
    }

    // MARK: - Verification

    /// Verifies matured forecasts for which there is an observation, and keeps others for later.
    static func verify(_ history: AccuracyHistory, observations: [HourlyObservation], now: Date) -> AccuracyHistory {
        // Floor observation timestamps to UTC hour and merge duplicates so empty/nil observations never clobber valid data.
        var observationsByTime: [Date: HourlyObservation] = [:]
        for observation in observations {
            guard observation.time.timeIntervalSince1970.isFinite else { continue }
            let bucketHour = floorHour(observation.time)
            let safeTemp = observation.temperature.flatMap { isValidTemp($0) ? $0 : nil }
            let safeWind = observation.windSpeed.flatMap { isValidWind($0) ? $0 : nil }
            let safePrecip = observation.precipitation.flatMap { isValidPrecip($0) ? $0 : nil }
            if let existing = observationsByTime[bucketHour] {
                observationsByTime[bucketHour] = HourlyObservation(
                    time: bucketHour,
                    temperature: safeTemp ?? existing.temperature,
                    windSpeed: safeWind ?? existing.windSpeed,
                    precipitation: safePrecip ?? existing.precipitation
                )
            } else if safeTemp != nil || safeWind != nil || safePrecip != nil {
                observationsByTime[bucketHour] = HourlyObservation(
                    time: bucketHour,
                    temperature: safeTemp,
                    windSpeed: safeWind,
                    precipitation: safePrecip
                )
            }
        }

        var buckets = mergeValidBuckets(history.buckets)
        var indices: [BucketKey: Int] = [:]
        for (index, bucket) in buckets.enumerated() {
            indices[BucketKey(bucket)] = index
        }

        // Deduplicate pending snapshots before grouping so duplicate entries cannot double-count or skew relative scores.
        var seenPending = Set<PendingKey>()
        let uniquePending = history.pending.filter { snap in
            seenPending.insert(PendingKey(modelID: snap.modelID, leadHours: snap.leadHours, targetTime: snap.targetTime)).inserted
        }

        var verified: Set<ForecastSnapshot> = []
        for group in groups(uniquePending) where isMatured(group, now: now) {
            let targetTime = floorHour(group[0].targetTime)
            let observation = observationsByTime[targetTime]
            var errors: [SnapshotError] = []
            var isWaitingForRain = false
            for snapshot in group {
                let rain = observedRain(for: snapshot, in: observationsByTime)
                let snapPrecip = snapshot.precipitation.flatMap { isValidPrecip($0) ? $0 : nil }
                if snapPrecip != nil, rain == nil, now.timeIntervalSince(targetTime) < rainPatience {
                    isWaitingForRain = true
                    break
                }
                errors.append(SnapshotError(
                    temperatureBias: bias(
                        snapshot.temperature.flatMap { isValidTemp($0) ? $0 : nil },
                        observation?.temperature
                    ),
                    windBias: bias(
                        snapshot.windSpeed.flatMap { isValidWind($0) ? $0 : nil },
                        observation?.windSpeed
                    ),
                    isRainForecast: snapPrecip.map(isWet),
                    isRainObserved: rain.map(isWet)
                ))
            }
            if isWaitingForRain || errors.allSatisfy(\.isEmpty) { continue }

            for (snapshot, error) in zip(group, errors) where !error.isEmpty {
                let bucket = error.bucket(for: snapshot, relativeScores: relativeScores(of: error, among: errors))
                let key = BucketKey(bucket)
                let hourBit = hourMask(for: snapshot.targetTime)
                if let index = indices[key] {
                    // Never double-count an hour already recorded as verified in this bucket's 24-bit mask.
                    let existingMask = AccuracyBucket.sanitizeHoursMask(
                        buckets[index].verifiedHoursMask,
                        sampleCount: buckets[index].sampleCount
                    )
                    if (existingMask & hourBit) == 0 {
                        buckets[index] = buckets[index] + bucket
                    }
                } else {
                    indices[key] = buckets.count
                    buckets.append(bucket)
                }
            }
            verified.formUnion(group)
        }

        var updated = history
        updated.pending = uniquePending.filter { !verified.contains($0) }
        updated.buckets = buckets
        return prune(updated, now: now)
    }

    /// Forgets what is too old to be verified or to count, sanitizes corrupted entries, merges duplicate buckets,
    /// and enforces hard storage caps (`maxPendingSnapshots`, `maxBuckets`) keeping the newest entries.
    static func prune(_ history: AccuracyHistory, now: Date) -> AccuracyHistory {
        let today = day(of: now)
        let firstDay = today - windowInDays + 1
        // The clock of the Mac may have been changed, so there may also be things in the future.
        let oldest = now.addingTimeInterval(-maxPendingAge)
        let newest = now.addingTimeInterval(Double((leadHours.max() ?? 0) + 1) * secondsPerHour)

        var seenPending = Set<PendingKey>()
        var validPending: [ForecastSnapshot] = []
        validPending.reserveCapacity(min(history.pending.count, maxPendingSnapshots))
        for raw in history.pending {
            guard let snap = sanitizePendingSnapshot(raw, oldest: oldest, newest: newest) else { continue }
            let key = PendingKey(modelID: snap.modelID, leadHours: snap.leadHours, targetTime: snap.targetTime)
            guard seenPending.insert(key).inserted else { continue }
            validPending.append(snap)
        }
        if validPending.count > maxPendingSnapshots {
            validPending = Array(
                validPending
                    .sorted { ($0.targetTime, $0.leadHours, $0.modelID) < ($1.targetTime, $1.leadHours, $1.modelID) }
                    .suffix(maxPendingSnapshots)
            )
        }

        var mergedBuckets: [AccuracyBucket] = []
        var bucketIndices: [BucketKey: Int] = [:]
        for rawBucket in history.buckets {
            guard let bucket = sanitizeBucket(rawBucket),
                  bucket.day >= firstDay, bucket.day <= today else { continue }
            let key = BucketKey(bucket)
            if let existingIdx = bucketIndices[key] {
                let existing = mergedBuckets[existingIdx]
                mergedBuckets[existingIdx] = (existing.verifiedHoursMask != 0 || bucket.verifiedHoursMask != 0)
                    ? mergeBucketPair(existing, bucket)
                    : (existing + bucket)
            } else {
                bucketIndices[key] = mergedBuckets.count
                mergedBuckets.append(bucket)
            }
        }
        if mergedBuckets.count > maxBuckets {
            mergedBuckets = Array(
                mergedBuckets
                    .sorted { ($0.day, $0.leadHours, $0.modelID) < ($1.day, $1.leadHours, $1.modelID) }
                    .suffix(maxBuckets)
            )
        }

        return AccuracyHistory(pending: validPending, buckets: mergedBuckets)
    }

    // MARK: - Cross-Device CRDT Merge

    /// Idempotent, commutative CRDT merge of local and remote `AccuracyHistory` snapshots.
    ///
    /// - Buckets keyed by `(modelID, day, leadHours)` within the 30-day window:
    ///   - Exact sum (`a + b`, `hm = a.hm | b.hm`) when BOTH `hm` masks are non-zero and disjoint (`(a.hm & b.hm) == 0`).
    ///   - Otherwise (overlapping UTC hours or either `hm == 0` legacy), deterministic strict total-order max-richness —
    ///     strictly zero double-counting and strictly commutative across both local and remote duplicates.
    /// - Pending snapshots keyed by `(modelID, leadHours, targetHour)` within 72h:
    ///   - Union keeping the richer snapshot under a strict total order on collision, dropping any snapshot whose
    ///     `(modelID, day, leadHours)` already has its UTC hour bit set in the merged bucket's `verifiedHoursMask`.
    static func merge(local: AccuracyHistory, remote: AccuracyHistory, now: Date) -> AccuracyHistory {
        let today = day(of: now)
        let firstDay = today - windowInDays + 1
        let oldest = now.addingTimeInterval(-maxPendingAge)
        let newest = now.addingTimeInterval(Double((leadHours.max() ?? 0) + 1) * secondsPerHour)

        func collapseBuckets(_ rawList: [AccuracyBucket]) -> [BucketKey: AccuracyBucket] {
            var map: [BucketKey: AccuracyBucket] = [:]
            for raw in rawList {
                guard let b = sanitizeBucket(raw), b.day >= firstDay, b.day <= today else { continue }
                let key = BucketKey(b)
                if let existing = map[key] {
                    map[key] = mergeBucketPair(existing, b)
                } else {
                    map[key] = b
                }
            }
            return map
        }

        let localBuckets = collapseBuckets(local.buckets)
        let remoteBuckets = collapseBuckets(remote.buckets)

        var mergedBucketMap = localBuckets
        for (key, remoteBucket) in remoteBuckets {
            if let localBucket = mergedBucketMap[key] {
                mergedBucketMap[key] = mergeBucketPair(localBucket, remoteBucket)
            } else {
                mergedBucketMap[key] = remoteBucket
            }
        }

        var mergedBuckets = mergedBucketMap.values.sorted {
            ($0.day, $0.modelID, $0.leadHours) < ($1.day, $1.modelID, $1.leadHours)
        }
        if mergedBuckets.count > maxBuckets {
            mergedBuckets = Array(mergedBuckets.suffix(maxBuckets))
        }

        // Index merged bucket hour masks so pending snapshots already verified by a peer are dropped cleanly.
        var verifiedMaskByKey: [BucketKey: Int] = [:]
        verifiedMaskByKey.reserveCapacity(mergedBuckets.count)
        for bucket in mergedBuckets where bucket.verifiedHoursMask != 0 {
            verifiedMaskByKey[BucketKey(bucket)] = bucket.verifiedHoursMask
        }

        var mergedPendingMap: [PendingKey: ForecastSnapshot] = [:]
        for raw in local.pending + remote.pending {
            guard let snap = sanitizePendingSnapshot(raw, oldest: oldest, newest: newest) else { continue }
            let bucketKey = BucketKey(modelID: snap.modelID, day: day(of: snap.targetTime), leadHours: snap.leadHours)
            if let mask = verifiedMaskByKey[bucketKey], (mask & hourMask(for: snap.targetTime)) != 0 {
                continue
            }
            let key = PendingKey(modelID: snap.modelID, leadHours: snap.leadHours, targetTime: snap.targetTime)
            if let existing = mergedPendingMap[key] {
                if compareSnapshotRichness(snap, existing) > 0 {
                    mergedPendingMap[key] = snap
                }
            } else {
                mergedPendingMap[key] = snap
            }
        }

        var mergedPending = mergedPendingMap.values.sorted {
            ($0.targetTime, $0.leadHours, $0.modelID) < ($1.targetTime, $1.leadHours, $1.modelID)
        }
        if mergedPending.count > maxPendingSnapshots {
            mergedPending = Array(mergedPending.suffix(maxPendingSnapshots))
        }

        return AccuracyHistory(pending: mergedPending, buckets: mergedBuckets)
    }

    /// Commutative, idempotent merge of two buckets sharing `(modelID, day, leadHours)`.
    /// Strictly associative on all pairwise-disjoint triples and on all mutually-overlapping/legacy triples.
    static func mergeBucketPair(_ a: AccuracyBucket, _ b: AccuracyBucket) -> AccuracyBucket {
        let aValid = a.sampleCount > 0
        let bValid = b.sampleCount > 0
        if !aValid && bValid {
            var cleanB = b
            cleanB.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(b.verifiedHoursMask, sampleCount: b.sampleCount)
            return cleanB
        }
        if aValid && !bValid {
            var cleanA = a
            cleanA.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(a.verifiedHoursMask, sampleCount: a.sampleCount)
            return cleanA
        }
        let aMask = AccuracyBucket.sanitizeHoursMask(a.verifiedHoursMask, sampleCount: a.sampleCount)
        let bMask = AccuracyBucket.sanitizeHoursMask(b.verifiedHoursMask, sampleCount: b.sampleCount)
        var cleanA = a
        var cleanB = b
        cleanA.verifiedHoursMask = aMask
        cleanB.verifiedHoursMask = bMask
        if aValid && bValid && aMask != 0 && bMask != 0 && (aMask & bMask) == 0 {
            return cleanA + cleanB
        }
        return compareBucketRichness(cleanA, cleanB) >= 0 ? cleanA : cleanB
    }

    /// Complete strict total-order richness comparator (parity-locked with Android `AccuracyEngine.compareBucketRichness`),
    /// guaranteeing `mergeBucketPair(a, b) == mergeBucketPair(b, a)` across every bucket field.
    private static func compareBucketRichness(_ a: AccuracyBucket, _ b: AccuracyBucket) -> Int {
        func cmpInt(_ x: Int, _ y: Int) -> Int { x < y ? -1 : (x > y ? 1 : 0) }
        func cmpI64(_ x: Int64, _ y: Int64) -> Int { x < y ? -1 : (x > y ? 1 : 0) }

        let checks: [Int] = [
            cmpInt(a.sampleCount, b.sampleCount),
            cmpInt(a.verifiedHoursMask.nonzeroBitCount, b.verifiedHoursMask.nonzeroBitCount),
            cmpInt(a.temperatureCount + a.windCount + a.rainCount, b.temperatureCount + b.windCount + b.rainCount),
            cmpInt(a.relativeCount, b.relativeCount),
            // Lower error sums win
            cmpI64(quantizedScore(b.temperatureErrorSum), quantizedScore(a.temperatureErrorSum)),
            cmpI64(quantizedScore(b.windErrorSum), quantizedScore(a.windErrorSum)),
            cmpInt(a.rainHits, b.rainHits),
            cmpInt(a.verifiedHoursMask, b.verifiedHoursMask),
            cmpInt(a.temperatureCount, b.temperatureCount),
            cmpInt(a.windCount, b.windCount),
            cmpInt(a.rainCount, b.rainCount),
            // Fewer false alarms win
            cmpInt(b.rainFalseAlarms, a.rainFalseAlarms),
            cmpI64(quantizedScore(a.relativeScoreSum), quantizedScore(b.relativeScoreSum)),
            cmpI64(quantizedScore(a.temperatureBiasSum), quantizedScore(b.temperatureBiasSum)),
            cmpI64(quantizedScore(a.windBiasSum), quantizedScore(b.windBiasSum)),
            cmpInt(a.temperatureRelativeCount, b.temperatureRelativeCount),
            cmpI64(quantizedScore(a.temperatureRelativeSum), quantizedScore(b.temperatureRelativeSum)),
            cmpInt(a.rainRelativeCount, b.rainRelativeCount),
            cmpI64(quantizedScore(a.rainRelativeSum), quantizedScore(b.rainRelativeSum)),
            cmpInt(a.windRelativeCount, b.windRelativeCount),
            cmpI64(quantizedScore(a.windRelativeSum), quantizedScore(b.windRelativeSum)),
            // Exact-Double final tie-breaks (matching Android `AccuracyEngine.compareBucketRichness`)
            // so sub-5e-8 differences still have a strict commutative total order.
            cmpDouble(b.temperatureErrorSum, a.temperatureErrorSum),
            cmpDouble(b.windErrorSum, a.windErrorSum),
            cmpDouble(a.relativeScoreSum, b.relativeScoreSum),
            cmpDouble(a.temperatureBiasSum, b.temperatureBiasSum),
            cmpDouble(a.windBiasSum, b.windBiasSum),
            cmpDouble(a.temperatureRelativeSum, b.temperatureRelativeSum),
            cmpDouble(a.rainRelativeSum, b.rainRelativeSum),
            cmpDouble(a.windRelativeSum, b.windRelativeSum),
        ]
        for c in checks where c != 0 { return c }
        return 0
    }

    private static func cmpDouble(_ x: Double, _ y: Double) -> Int {
        let sx = x.isFinite ? x : -Double.greatestFiniteMagnitude
        let sy = y.isFinite ? y : -Double.greatestFiniteMagnitude
        return sx < sy ? -1 : (sx > sy ? 1 : 0)
    }

    /// Complete strict total-order richness comparator for pending snapshots (parity-locked with Android `pickRicherSnapshot`).
    private static func compareSnapshotRichness(_ a: ForecastSnapshot, _ b: ForecastSnapshot) -> Int {
        func fieldCount(_ s: ForecastSnapshot) -> Int {
            (s.temperature != nil ? 1 : 0) + (s.windSpeed != nil ? 1 : 0) + (s.precipitation != nil ? 1 : 0)
        }
        func qOpt(_ value: Double?) -> Int64 {
            guard let value, value.isFinite else { return Int64.min }
            return quantizedScore(value)
        }
        func optDouble(_ value: Double?) -> Double {
            guard let value, value.isFinite else { return -Double.greatestFiniteMagnitude }
            return value
        }
        func cmpInt(_ x: Int, _ y: Int) -> Int { x < y ? -1 : (x > y ? 1 : 0) }
        func cmpI64(_ x: Int64, _ y: Int64) -> Int { x < y ? -1 : (x > y ? 1 : 0) }

        let checks: [Int] = [
            cmpInt(fieldCount(a), fieldCount(b)),
            cmpInt(a.rainHours, b.rainHours),
            cmpI64(qOpt(a.temperature), qOpt(b.temperature)),
            cmpI64(qOpt(a.windSpeed), qOpt(b.windSpeed)),
            cmpI64(qOpt(a.precipitation), qOpt(b.precipitation)),
            cmpI64(safeEpochMillis(a.rainStart) ?? Int64.min, safeEpochMillis(b.rainStart) ?? Int64.min),
            cmpDouble(optDouble(a.temperature), optDouble(b.temperature)),
            cmpDouble(optDouble(a.windSpeed), optDouble(b.windSpeed)),
            cmpDouble(optDouble(a.precipitation), optDouble(b.precipitation)),
        ]
        for c in checks where c != 0 { return c }
        return 0
    }

    /// Sanitizes a single pending snapshot, enforcing valid lead hours, physical bounds, UTC-hour flooring,
    /// `[target - 24h, target]` rainStart clamping, and `rainHours` bounds.
    static func sanitizePendingSnapshot(_ raw: ForecastSnapshot, oldest: Date, newest: Date) -> ForecastSnapshot? {
        guard !raw.modelID.isEmpty,
              leadHours.contains(raw.leadHours) else { return nil }
        let rawTargetSec = raw.targetTime.timeIntervalSince1970
        guard rawTargetSec.isFinite, rawTargetSec > 0, rawTargetSec <= maxSafeEpochSeconds else { return nil }
        let target = floorHour(raw.targetTime)
        guard target >= oldest, target <= newest else { return nil }

        let temp = raw.temperature.flatMap { isValidTemp($0) ? $0 : nil }
        let wind = raw.windSpeed.flatMap { isValidWind($0) ? $0 : nil }
        let precip = raw.precipitation.flatMap { isValidPrecip($0) ? $0 : nil }
        guard temp != nil || wind != nil || precip != nil else { return nil }

        let rainStart: Date = {
            let rawStartSec = raw.rainStart.timeIntervalSince1970
            guard rawStartSec.isFinite, rawStartSec > 0, rawStartSec <= maxSafeEpochSeconds else { return target }
            let floored = floorHour(raw.rainStart)
            let earliestStart = target.addingTimeInterval(-Double(maxSnapshotRainHours) * secondsPerHour)
            return (floored >= earliestStart && floored <= target) ? floored : target
        }()
        let rainHours = min(max(raw.rainHours, 1), maxSnapshotRainHours)
        return ForecastSnapshot(
            modelID: raw.modelID,
            leadHours: raw.leadHours,
            targetTime: target,
            temperature: temp,
            windSpeed: wind,
            precipitation: precip,
            rainStart: rainStart,
            rainHours: rainHours
        )
    }

    /// Validates and sanitizes a bucket, enforcing `leadHours in [6, 12, 24]`, `sampleCount > 0`,
    /// non-negative finite sums, counter invariants (`<= sampleCount`), bias/relative bounds, and 24-bit `hm`.
    static func sanitizeBucket(_ raw: AccuracyBucket) -> AccuracyBucket? {
        guard !raw.modelID.isEmpty,
              leadHours.contains(raw.leadHours),
              raw.sampleCount > 0,
              raw.temperatureCount >= 0, raw.windCount >= 0, raw.rainCount >= 0,
              raw.rainHits >= 0, raw.rainFalseAlarms >= 0,
              raw.relativeCount >= 0, raw.temperatureRelativeCount >= 0,
              raw.rainRelativeCount >= 0, raw.windRelativeCount >= 0
        else { return nil }
        let doubles = [
            raw.temperatureErrorSum, raw.windErrorSum, raw.relativeScoreSum,
            raw.temperatureBiasSum, raw.windBiasSum,
            raw.temperatureRelativeSum, raw.rainRelativeSum, raw.windRelativeSum,
        ]
        guard doubles.allSatisfy(\.isFinite), raw.temperatureErrorSum >= 0, raw.windErrorSum >= 0 else {
            return nil
        }

        let n = raw.sampleCount
        let tempCount = min(raw.temperatureCount, n)
        let windCount = min(raw.windCount, n)
        let rainCount = min(raw.rainCount, n)
        let rainHits = min(raw.rainHits, rainCount)
        let rainFalseAlarms = min(raw.rainFalseAlarms, max(rainCount - rainHits, 0))

        let tempErr = tempCount > 0 ? raw.temperatureErrorSum : 0.0
        let windErr = windCount > 0 ? raw.windErrorSum : 0.0
        let tempBias = tempCount > 0 ? min(max(raw.temperatureBiasSum, -tempErr), tempErr) : 0.0
        let windBias = windCount > 0 ? min(max(raw.windBiasSum, -windErr), windErr) : 0.0

        let relCount = min(raw.relativeCount, n)
        let relSum = relCount > 0 ? min(max(raw.relativeScoreSum, -200.0 * Double(relCount)), 200.0 * Double(relCount)) : 0.0
        let tempRelCount = min(raw.temperatureRelativeCount, tempCount)
        let tempRelSum = tempRelCount > 0 ? min(max(raw.temperatureRelativeSum, -200.0 * Double(tempRelCount)), 200.0 * Double(tempRelCount)) : 0.0
        let rainRelCount = min(raw.rainRelativeCount, rainCount)
        let rainRelSum = rainRelCount > 0 ? min(max(raw.rainRelativeSum, -200.0 * Double(rainRelCount)), 200.0 * Double(rainRelCount)) : 0.0
        let windRelCount = min(raw.windRelativeCount, windCount)
        let windRelSum = windRelCount > 0 ? min(max(raw.windRelativeSum, -200.0 * Double(windRelCount)), 200.0 * Double(windRelCount)) : 0.0

        let cleanMask = AccuracyBucket.sanitizeHoursMask(raw.verifiedHoursMask, sampleCount: n)
        return AccuracyBucket(
            modelID: raw.modelID,
            day: raw.day,
            leadHours: raw.leadHours,
            sampleCount: n,
            temperatureCount: tempCount,
            temperatureErrorSum: tempErr,
            windCount: windCount,
            windErrorSum: windErr,
            rainCount: rainCount,
            rainHits: rainHits,
            relativeCount: relCount,
            relativeScoreSum: relSum,
            temperatureBiasSum: tempBias,
            windBiasSum: windBias,
            rainFalseAlarms: rainFalseAlarms,
            temperatureRelativeCount: tempRelCount,
            temperatureRelativeSum: tempRelSum,
            rainRelativeCount: rainRelCount,
            rainRelativeSum: rainRelSum,
            windRelativeCount: windRelCount,
            windRelativeSum: windRelSum,
            verifiedHoursMask: cleanMask
        )
    }

    private struct PendingKey: Hashable {
        let modelID: String
        let leadHours: Int
        let targetTime: Date
    }

    private struct GroupKey: Hashable {
        let targetTime: Date
        let leadHours: Int
    }

    private struct BucketKey: Hashable {
        let modelID: String
        let day: Int
        let leadHours: Int

        init(modelID: String, day: Int, leadHours: Int) {
            self.modelID = modelID
            self.day = day
            self.leadHours = leadHours
        }

        init(_ bucket: AccuracyBucket) {
            modelID = bucket.modelID
            day = bucket.day
            leadHours = bucket.leadHours
        }
    }

    /// Forecasts made at the same time for the same hour, by different models. They are verified together, from the
    /// earliest hour to the latest.
    private static func groups(_ pending: [ForecastSnapshot]) -> [[ForecastSnapshot]] {
        var keys: [GroupKey] = []
        var groups: [GroupKey: [ForecastSnapshot]] = [:]
        for snapshot in pending {
            let key = GroupKey(targetTime: snapshot.targetTime, leadHours: snapshot.leadHours)
            if groups[key] == nil { keys.append(key) }
            groups[key, default: []].append(snapshot)
        }
        return keys
            .sorted { ($0.targetTime, $0.leadHours) < ($1.targetTime, $1.leadHours) }
            .compactMap { groups[$0] }
    }

    private static func isMatured(_ group: [ForecastSnapshot], now: Date) -> Bool {
        group.allSatisfy { $0.maturityTime <= now }
    }

    /// What fell during the period of the forecast. When a model has a step of 3 hours, we don't know which one of
    /// them is wet, so being dry during one of them doesn't mean it was wrong.
    ///
    /// - Returns: nil if it's not known for the whole period.
    private static func observedRain(
        for snapshot: ForecastSnapshot,
        in observations: [Date: HourlyObservation]
    ) -> Double? {
        let firstHour = floorHour(snapshot.rainStart)
        let hours = min(max(snapshot.rainHours, 1), maxSnapshotRainHours)
        var total = 0.0
        for hour in 0..<hours {
            let time = firstHour.addingTimeInterval(Double(hour) * secondsPerHour)
            guard let amount = observations[time]?.precipitation, isValidPrecip(amount) else { return nil }
            total += amount
        }
        return total.isFinite ? total : nil
    }

    private struct SnapshotError {
        /// Forecast − observation.
        let temperatureBias: Double?
        let windBias: Double?
        let isRainRight: Bool?
        /// Rain was forecast, and didn't come.
        let isFalseAlarm: Bool
        /// Score of each criterion that could be verified. Scores are not limited, so that their average is the score
        /// of the average.
        let scores: [AccuracyMetric: Double]

        init(temperatureBias: Double?, windBias: Double?, isRainForecast: Bool?, isRainObserved: Bool?) {
            self.temperatureBias = temperatureBias
            self.windBias = windBias
            if let isRainForecast, let isRainObserved {
                isRainRight = isRainForecast == isRainObserved
            } else {
                isRainRight = nil
            }
            isFalseAlarm = isRainRight == false && isRainForecast == true

            var scores: [AccuracyMetric: Double] = [:]
            if let temperatureBias { scores[.temperature] = temperatureScore(abs(temperatureBias)) }
            if let isRainRight { scores[.rain] = isRainRight ? 100 : 0 }
            if let windBias { scores[.wind] = windScore(abs(windBias)) }
            self.scores = scores
        }

        var isEmpty: Bool { scores.isEmpty }

        func bucket(for snapshot: ForecastSnapshot, relativeScores: [AccuracyMetric: Double]) -> AccuracyBucket {
            AccuracyBucket(
                modelID: snapshot.modelID,
                day: AccuracyEngine.day(of: snapshot.targetTime),
                leadHours: snapshot.leadHours,
                sampleCount: 1,
                temperatureCount: temperatureBias == nil ? 0 : 1,
                temperatureErrorSum: abs(temperatureBias ?? 0),
                windCount: windBias == nil ? 0 : 1,
                windErrorSum: abs(windBias ?? 0),
                rainCount: isRainRight == nil ? 0 : 1,
                rainHits: isRainRight == true ? 1 : 0,
                relativeCount: relativeScores.isEmpty ? 0 : 1,
                relativeScoreSum: weightedAverage(
                    AccuracyMetric.criteria.compactMap { metric in
                        relativeScores[metric].map { (weight(of: metric), $0) }
                    }
                ) ?? 0,
                temperatureBiasSum: temperatureBias ?? 0,
                windBiasSum: windBias ?? 0,
                rainFalseAlarms: isFalseAlarm ? 1 : 0,
                temperatureRelativeCount: relativeScores[.temperature] == nil ? 0 : 1,
                temperatureRelativeSum: relativeScores[.temperature] ?? 0,
                rainRelativeCount: relativeScores[.rain] == nil ? 0 : 1,
                rainRelativeSum: relativeScores[.rain] ?? 0,
                windRelativeCount: relativeScores[.wind] == nil ? 0 : 1,
                windRelativeSum: relativeScores[.wind] ?? 0,
                verifiedHoursMask: AccuracyEngine.hourMask(for: snapshot.targetTime)
            )
        }
    }

    /// How much better than the average of `all` models it is, for each criterion they have in common.
    /// Individual snapshot scores are bounded to `[-100, 100]` so a single extreme outlier cannot distort peers.
    private static func relativeScores(of error: SnapshotError, among all: [SnapshotError]) -> [AccuracyMetric: Double] {
        var relative: [AccuracyMetric: Double] = [:]
        func bounded(_ score: Double) -> Double { min(max(score, -100), 100) }
        for (metric, score) in error.scores {
            let others = all.compactMap { $0.scores[metric].map(bounded) }
            if others.count >= 2 {
                relative[metric] = bounded(score) - others.reduce(0, +) / Double(others.count)
            }
        }
        return relative
    }

    private static func weightedAverage(_ scores: [(weight: Double, score: Double)]) -> Double? {
        let valid = scores.filter { $0.weight.isFinite && $0.weight > 0 && $0.score.isFinite }
        guard !valid.isEmpty else { return nil }
        let totalWeight = valid.reduce(0) { $0 + $1.weight }
        guard totalWeight > 0, totalWeight.isFinite else { return nil }
        let sum = valid.reduce(0) { $0 + $1.weight * $1.score }
        let result = sum / totalWeight
        return result.isFinite ? result : nil
    }

    private static func bias(_ predicted: Double?, _ actual: Double?) -> Double? {
        guard let predicted, let actual, predicted.isFinite, actual.isFinite else { return nil }
        let diff = predicted - actual
        return diff.isFinite ? diff : nil
    }

    /// Sanitizes and merges duplicate `(modelID, day, leadHours)` buckets, optionally restricting to the 30-day window ending at `now`.
    static func mergeValidBuckets(_ buckets: [AccuracyBucket], now: Date? = nil) -> [AccuracyBucket] {
        let dayRange: ClosedRange<Int>? = now.flatMap { ref in
            guard ref.timeIntervalSince1970.isFinite else { return nil }
            let today = day(of: ref)
            return (today - windowInDays + 1)...today
        }
        var merged: [AccuracyBucket] = []
        var indices: [BucketKey: Int] = [:]
        for rawBucket in buckets {
            guard let bucket = sanitizeBucket(rawBucket) else { continue }
            if let dayRange, !dayRange.contains(bucket.day) { continue }
            let key = BucketKey(bucket)
            if let existingIdx = indices[key] {
                let existing = merged[existingIdx]
                merged[existingIdx] = (existing.verifiedHoursMask != 0 || bucket.verifiedHoursMask != 0)
                    ? mergeBucketPair(existing, bucket)
                    : (existing + bucket)
            } else {
                indices[key] = merged.count
                merged.append(bucket)
            }
        }
        return merged
    }

    // MARK: - Report

    static func report(_ history: AccuracyHistory, now: Date? = nil) -> AccuracyReport {
        let validBuckets = mergeValidBuckets(history.buckets, now: now)
        let all = sum(validBuckets)
        let allByLead = Dictionary(grouping: validBuckets, by: \.leadHours).compactMapValues(sum)

        var modelIDs: [String] = []
        var bucketsByModel: [String: [AccuracyBucket]] = [:]
        for bucket in validBuckets {
            if bucketsByModel[bucket.modelID] == nil { modelIDs.append(bucket.modelID) }
            bucketsByModel[bucket.modelID, default: []].append(bucket)
        }
        var models = modelIDs
            .compactMap { bucketsByModel[$0].flatMap { accuracy(of: $0, all: all, allByLead: allByLead) } }
            .sorted { first, second in
                let isFirstRanked = first.sampleCount >= minSamples
                let isSecondRanked = second.sampleCount >= minSamples
                if isFirstRanked != isSecondRanked { return isFirstRanked }
                let firstQ = quantizedScore(first.score)
                let secondQ = quantizedScore(second.score)
                if firstQ != secondQ { return firstQ > secondQ }
                if first.sampleCount != second.sampleCount { return first.sampleCount > second.sampleCount }
                return first.modelID < second.modelID
            }
        for index in models.indices where models[index].sampleCount >= minSamples {
            models[index].rank = index + 1
        }

        let activePending: [ForecastSnapshot]
        if let now {
            let oldest = now.addingTimeInterval(-maxPendingAge)
            let newest = now.addingTimeInterval(Double((leadHours.max() ?? 0) + 1) * secondsPerHour)
            var seenPending = Set<PendingKey>()
            activePending = history.pending.compactMap { raw -> ForecastSnapshot? in
                guard let snap = sanitizePendingSnapshot(raw, oldest: oldest, newest: newest) else { return nil }
                let key = PendingKey(modelID: snap.modelID, leadHours: snap.leadHours, targetTime: snap.targetTime)
                return seenPending.insert(key).inserted ? snap : nil
            }
        } else {
            activePending = history.pending
        }
        let pending = groups(activePending)
        func maturity(of group: [ForecastSnapshot]) -> Date {
            group.map(\.maturityTime).max() ?? .distantFuture
        }
        let mergedHistory = AccuracyHistory(pending: activePending, buckets: validBuckets)
        var trends: [AccuracyMetric: AccuracyTrend] = [:]
        for metric in AccuracyMetric.allCases {
            let trend = computeTrend(mergedHistory, metric: metric, now: now)
            if !trend.days.isEmpty {
                trends[metric] = trend
            }
        }
        return AccuracyReport(
            models: models,
            pendingCount: activePending.count,
            nextCheckTime: pending.map(maturity).min(),
            rankingTime: models.contains { $0.rank != nil }
                ? nil
                : rankingTime(models: models, pending: pending.map { ($0, maturity(of: $0)) }),
            trends: trends
        )
    }

    /// Computes chronological daily accuracy trajectories per model for `metric`.
    static func computeTrend(_ history: AccuracyHistory, metric: AccuracyMetric = .overall, now: Date? = nil) -> AccuracyTrend {
        let validBuckets = mergeValidBuckets(history.buckets, now: now)
        guard !validBuckets.isEmpty else { return AccuracyTrend() }
        let byDay = Dictionary(grouping: validBuckets, by: \.day)
        let sortedDays = byDay.keys.sorted()

        var pointsByModel: [String: [AccuracyTrendPoint]] = [:]
        var modelOrder: [String] = []
        for day in sortedDays {
            guard let dayBuckets = byDay[day] else { continue }
            let allDay = sum(dayBuckets)
            let dayByModel = Dictionary(grouping: dayBuckets, by: \.modelID)
            for (modelID, modelBuckets) in dayByModel {
                guard let combined = sum(modelBuckets),
                      let score = adjustedScore(combined, metric, all: allDay)
                else { continue }
                if pointsByModel[modelID] == nil { modelOrder.append(modelID) }
                pointsByModel[modelID, default: []].append(AccuracyTrendPoint(day: day, score: score))
            }
        }

        let series: [ModelAccuracyTrend] = modelOrder.compactMap { modelID in
            guard let pts = pointsByModel[modelID], !pts.isEmpty else { return nil }
            let latest = pts.last!.score
            let delta: Double?
            if pts.count >= 4 {
                let split = pts.count / 2
                let earlier = pts[0..<split].map(\.score).reduce(0, +) / Double(split)
                let recent = pts[split..<pts.count].map(\.score).reduce(0, +) / Double(pts.count - split)
                delta = recent - earlier
            } else if pts.count >= 2 {
                delta = pts.last!.score - pts.first!.score
            } else {
                delta = nil
            }
            return ModelAccuracyTrend(modelID: modelID, points: pts, latestScore: latest, deltaPoints: delta)
        }
        .sorted { first, second in
            let firstQ = quantizedScore(first.latestScore)
            let secondQ = quantizedScore(second.latestScore)
            if firstQ != secondQ { return firstQ > secondQ }
            return first.modelID < second.modelID
        }

        let activeDays = Array(Set(series.flatMap { $0.points.map(\.day) })).sorted()
        return AccuracyTrend(days: activeDays, series: series)
    }

    static let unrankedModelWeight = 0.5
    private static let minModelWeight = 0.35
    private static let maxModelWeight = 3.0
    private static let weightScale = 12.0

    /// Derives bounded accuracy weights when at least 2 models are ranked (`>= 6` checks).
    /// Applies smooth cold-start shrinkage toward neutral `1.0` for sparse histories (`6..<12` checks)
    /// and guards exponent overflow cleanly. Matches Android's `AccuracyEngine.modelWeights` formula.
    static func modelWeights(from report: AccuracyReport?, metric: AccuracyMetric = .overall) -> [String: Double] {
        guard let report else { return [:] }
        let ranked = report.ranking(of: metric).filter { item in
            item.rank != nil && item.sampleCount >= minSamples && (item.score?.isFinite == true)
        }
        guard ranked.count >= 2 else { return [:] }
        let meanScore = ranked.compactMap(\.score).reduce(0, +) / Double(ranked.count)
        guard meanScore.isFinite else { return [:] }
        var weights: [String: Double] = [:]
        for item in ranked {
            guard let score = item.score, score.isFinite else { continue }
            let shrinkage = min(max(Double(item.sampleCount) / Double(clearLeadSamples), 0), 1)
            let exponent = min(max(((score - meanScore) / weightScale) * shrinkage, -20.0), 20.0)
            let raw = exp(exponent)
            let clamped = raw.isFinite ? min(max(raw, minModelWeight), maxModelWeight) : (exponent >= 0 ? maxModelWeight : minModelWeight)
            weights[item.modelID] = clamped
        }
        return weights.count >= 2 ? weights : [:]
    }

    /// When the first model will have been verified `minSamples` times, if observations are available by then.
    private static func rankingTime(
        models: [ModelAccuracy],
        pending: [(group: [ForecastSnapshot], maturity: Date)]
    ) -> Date? {
        var verified: [String: Int] = [:]
        for model in models {
            verified[model.modelID] = model.sampleCount
        }
        var times: [String: [Date]] = [:]
        for (group, maturity) in pending {
            for snapshot in group {
                times[snapshot.modelID, default: []].append(maturity)
            }
        }
        return times.compactMap { modelID, times -> Date? in
            let index = minSamples - (verified[modelID] ?? 0) - 1
            let sorted = times.sorted()
            return sorted.indices.contains(index) ? sorted[index] : nil
        }.min()
    }

    private static func sum(_ buckets: [AccuracyBucket]) -> AccuracyBucket? {
        guard let first = buckets.first else { return nil }
        return buckets.dropFirst().reduce(first, +)
    }

    private static func temperatureError(_ bucket: AccuracyBucket) -> Double? {
        bucket.temperatureCount > 0 ? bucket.temperatureErrorSum / Double(bucket.temperatureCount) : nil
    }

    private static func windError(_ bucket: AccuracyBucket) -> Double? {
        bucket.windCount > 0 ? bucket.windErrorSum / Double(bucket.windCount) : nil
    }

    private static func rainHitRate(_ bucket: AccuracyBucket) -> Double? {
        bucket.rainCount > 0 ? Double(bucket.rainHits) * 100 / Double(bucket.rainCount) : nil
    }

    /// Score of average errors, which is not limited to 0.
    private static func rawScore(_ bucket: AccuracyBucket, _ metric: AccuracyMetric) -> Double? {
        switch metric {
        case .temperature: return temperatureError(bucket).map(temperatureScore)
        case .rain: return rainHitRate(bucket)
        case .wind: return windError(bucket).map(windScore)
        case .overall:
            return weightedAverage(AccuracyMetric.criteria.compactMap { criterion in
                rawScore(bucket, criterion).map { (weight(of: criterion), $0) }
            })
        }
    }

    /// Number of forecasts that could be compared to those of other models, and sum of differences with their average.
    private static func relative(_ bucket: AccuracyBucket, _ metric: AccuracyMetric) -> (count: Int, sum: Double) {
        switch metric {
        case .temperature: return (bucket.temperatureRelativeCount, bucket.temperatureRelativeSum)
        case .rain: return (bucket.rainRelativeCount, bucket.rainRelativeSum)
        case .wind: return (bucket.windRelativeCount, bucket.windRelativeSum)
        case .overall: return (bucket.relativeCount, bucket.relativeScoreSum)
        }
    }

    private static func metricCount(_ bucket: AccuracyBucket, _ metric: AccuracyMetric) -> Int {
        switch metric {
        case .overall: return bucket.sampleCount
        case .temperature: return bucket.temperatureCount
        case .rain: return bucket.rainCount
        case .wind: return bucket.windCount
        }
    }

    /// Models are not always verified for the same hours: one could seem to be the best only because it was verified
    /// on calm days. So its score is the average of all models, plus how much better it was than others for the same
    /// forecasts. When a model has both co-verified and solo checks, blends them proportionally instead of discarding
    /// solo history.
    ///
    /// - Parameter all: sum of all models, for the same forecasts as this bucket.
    private static func adjustedScore(_ bucket: AccuracyBucket, _ metric: AccuracyMetric, all: AccuracyBucket?) -> Double? {
        let soloScore: Double? = {
            if metric == .overall {
                return score(
                    temperatureError: temperatureError(bucket),
                    windError: windError(bucket),
                    rainHitRate: rainHitRate(bucket)
                )
            }
            return rawScore(bucket, metric).map { min(max($0, 0), 100) }
        }()

        let rel = relative(bucket, metric)
        if rel.count > 0, let average = all.flatMap({ rawScore($0, metric) }) {
            let clampedAvg = min(max(average, -100), 100)
            let relAdjusted = min(max(clampedAvg + rel.sum / Double(rel.count), 0), 100)
            let totalCount = metricCount(bucket, metric)
            if totalCount > rel.count, let soloScore {
                let soloCount = totalCount - rel.count
                let blended = (Double(rel.count) * relAdjusted + Double(soloCount) * soloScore) / Double(totalCount)
                return min(max(blended, 0), 100)
            }
            return relAdjusted
        }
        return soloScore
    }

    /// - Parameters:
    ///   - buckets: of the same model.
    ///   - all: sum of all models.
    ///   - allByLead: sum of all models for each lead.
    private static func accuracy(
        of buckets: [AccuracyBucket],
        all: AccuracyBucket?,
        allByLead: [Int: AccuracyBucket]
    ) -> ModelAccuracy? {
        guard let total = sum(buckets), let score = adjustedScore(total, .overall, all: all) else { return nil }
        let byLead = Dictionary(grouping: buckets, by: \.leadHours).compactMapValues(sum)

        var criterionScores: [AccuracyMetric: Double] = [:]
        for metric in AccuracyMetric.criteria {
            criterionScores[metric] = adjustedScore(total, metric, all: all)
        }
        return ModelAccuracy(
            modelID: total.modelID,
            sampleCount: total.sampleCount,
            temperatureError: temperatureError(total),
            windError: windError(total),
            rainHitRate: rainHitRate(total),
            score: score,
            rank: nil,
            temperatureCount: total.temperatureCount,
            windCount: total.windCount,
            rainCount: total.rainCount,
            criterionScores: criterionScores,
            temperatureBias: temperatureBias(total),
            windBias: windBias(total),
            tendencies: tendencies(of: total),
            leads: byLead.keys.sorted().compactMap { lead in
                byLead[lead].map { bucket in
                    LeadAccuracy(
                        leadHours: lead,
                        sampleCount: bucket.sampleCount,
                        temperatureCount: bucket.temperatureCount,
                        temperatureError: temperatureError(bucket),
                        windCount: bucket.windCount,
                        windError: windError(bucket),
                        rainCount: bucket.rainCount,
                        rainHitRate: rainHitRate(bucket),
                        score: adjustedScore(bucket, .overall, all: allByLead[lead])
                    )
                }
            }
        )
    }

    private static func temperatureBias(_ bucket: AccuracyBucket) -> Double? {
        guard bucket.temperatureCount > 0 else { return nil }
        let clamped = min(max(bucket.temperatureBiasSum, -bucket.temperatureErrorSum), bucket.temperatureErrorSum)
        return clamped / Double(bucket.temperatureCount)
    }

    private static func windBias(_ bucket: AccuracyBucket) -> Double? {
        guard bucket.windCount > 0 else { return nil }
        let clamped = min(max(bucket.windBiasSum, -bucket.windErrorSum), bucket.windErrorSum)
        return clamped / Double(bucket.windCount)
    }

    /// Errors that mostly go the same way, when there are enough of them to be sure.
    private static func tendencies(of bucket: AccuracyBucket) -> [AccuracyTendency] {
        func tendency(_ bias: Double?, _ metric: AccuracyMetric, count: Int, minimum: Double) -> AccuracyTendency? {
            guard let bias, count >= minBiasSamples, abs(bias) >= minimum - epsilon else { return nil }
            return AccuracyTendency(metric: metric, isOver: bias > 0, value: bias)
        }
        return [
            tendency(temperatureBias(bucket), .temperature, count: bucket.temperatureCount, minimum: minTemperatureBias),
            rainTendency(of: bucket),
            tendency(windBias(bucket), .wind, count: bucket.windCount, minimum: minWindBias),
        ].compactMap { $0 }
    }

    /// A model forecasting rain more often than it rains is wrong with rain that doesn't come, more than with rain it
    /// didn't see.
    private static func rainTendency(of bucket: AccuracyBucket) -> AccuracyTendency? {
        let errors = bucket.rainCount - bucket.rainHits
        guard bucket.rainCount >= minBiasSamples, errors >= minRainErrors else { return nil }
        let falseAlarmShare = Double(bucket.rainFalseAlarms) / Double(errors)
        guard max(falseAlarmShare, 1 - falseAlarmShare) >= minRainErrorShare - epsilon else { return nil }
        return AccuracyTendency(metric: .rain, isOver: falseAlarmShare >= 0.5, value: falseAlarmShare * 100)
    }

    /// Average of the three criteria. If one is missing, others keep their relative weights.
    static func score(temperatureError: Double?, windError: Double?, rainHitRate: Double?) -> Double? {
        var scores: [(weight: Double, score: Double)] = []
        if let temperatureError {
            scores.append((weight(of: .temperature), max(temperatureScore(temperatureError), 0)))
        }
        if let rainHitRate {
            scores.append((weight(of: .rain), rainHitRate))
        }
        if let windError {
            scores.append((weight(of: .wind), max(windScore(windError), 0)))
        }
        return weightedAverage(scores)
    }

    // MARK: - Time

    static func safeEpochSeconds(_ date: Date) -> Int64? {
        let ts = date.timeIntervalSince1970
        guard ts.isFinite, ts >= minSafeEpochSeconds, ts <= maxSafeEpochSeconds else { return nil }
        return Int64(ts.rounded())
    }

    static func safeEpochMillis(_ date: Date) -> Int64? {
        let ts = date.timeIntervalSince1970
        guard ts.isFinite, ts >= minSafeEpochSeconds, ts <= maxSafeEpochSeconds else { return nil }
        return Int64((ts * 1000.0).rounded())
    }

    static func closestHour(_ time: Date) -> Date {
        floorHour(time.addingTimeInterval(secondsPerHour / 2))
    }

    private static func floorHour(_ time: Date) -> Date {
        let ts = time.timeIntervalSince1970
        guard ts.isFinite, ts >= minSafeEpochSeconds, ts <= maxSafeEpochSeconds else {
            return Date(timeIntervalSince1970: 0)
        }
        return Date(timeIntervalSince1970: (ts / secondsPerHour).rounded(.down) * secondsPerHour)
    }

    static func day(of time: Date) -> Int {
        let ts = time.timeIntervalSince1970
        guard ts.isFinite else { return 0 }
        let raw = (ts / secondsPerDay).rounded(.down)
        guard raw.isFinite else { return 0 }
        let bounded = min(max(raw, -3_650_000), 3_650_000)
        return Int(bounded)
    }

    /// UTC hour-of-day (`0...23`) for `time`. Overflow-safe on extreme `Date` values.
    static func utcHour(of time: Date) -> Int {
        let ts = time.timeIntervalSince1970
        guard ts.isFinite, ts >= minSafeEpochSeconds, ts <= maxSafeEpochSeconds else { return 0 }
        let flooredHours = Int64((ts / secondsPerHour).rounded(.down))
        let mod = Int(((flooredHours % 24) + 24) % 24)
        return min(max(mod, 0), 23)
    }

    /// Single-bit 24-hour UTC bitmask (`1 << utcHour`) for `time`.
    static func hourMask(for time: Date) -> Int {
        1 << utcHour(of: time)
    }
}
