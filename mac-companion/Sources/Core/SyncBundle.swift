// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

// MARK: - Bundle

/// What travels between devices. Each section carries when it was last changed, in milliseconds since 1970, and
/// the most recent one wins as a whole. Same JSON as Skysplit for Android.
struct SyncBundle: Codable, Equatable, Sendable {
    static let currentSchemaVersion = 1
    static let maxCities = 50
    static let maxCompareModels = 32
    static let maxAPIKeys = 32

    static func isSupportedSchemaVersion(_ version: Int) -> Bool {
        version >= 1 && version <= currentSchemaVersion
    }

    var schemaVersion = SyncBundle.currentSchemaVersion
    var cities: SyncCities?
    var compareModels: SyncCompareModels?
    var units: SyncUnits?
    var preferences: SyncPreferences?
    /// Only there when both sides chose to sync private API keys.
    var apiKeys: SyncAPIKeys?
    /// Cross-device 30-day forecast accuracy mesh (merged via CRDT union, never LWW).
    var accuracy: SyncAccuracy?

    var hasSupportedSchemaVersion: Bool {
        Self.isSupportedSchemaVersion(schemaVersion)
    }

    init(
        schemaVersion: Int = SyncBundle.currentSchemaVersion,
        cities: SyncCities? = nil,
        compareModels: SyncCompareModels? = nil,
        units: SyncUnits? = nil,
        preferences: SyncPreferences? = nil,
        apiKeys: SyncAPIKeys? = nil,
        accuracy: SyncAccuracy? = nil
    ) {
        self.schemaVersion = schemaVersion
        self.cities = cities
        self.compareModels = compareModels
        self.units = units
        self.preferences = preferences
        self.apiKeys = apiKeys
        self.accuracy = accuracy
    }

    /// A section that can't be read is left out, and the others are still used.
    /// Explicit unsupported `schemaVersion` values (e.g. future major v2 or <= 0) are preserved so callers
    /// reject them cleanly with `SyncCryptoError.unsupportedVersion`.
    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        if container.contains(.schemaVersion) {
            schemaVersion = (try? container.decode(Int.self, forKey: .schemaVersion)) ?? 0
        } else {
            schemaVersion = Self.currentSchemaVersion
        }
        cities = try? container.decodeIfPresent(SyncCities.self, forKey: .cities)
        compareModels = try? container.decodeIfPresent(SyncCompareModels.self, forKey: .compareModels)
        units = try? container.decodeIfPresent(SyncUnits.self, forKey: .units)
        preferences = try? container.decodeIfPresent(SyncPreferences.self, forKey: .preferences)
        apiKeys = try? container.decodeIfPresent(SyncAPIKeys.self, forKey: .apiKeys)
        accuracy = try? container.decodeIfPresent(SyncAccuracy.self, forKey: .accuracy)
    }

    /// Last write wins, section by section, with the rules of Skysplit for Android.
    ///
    /// A section replaces ours when it was changed later, and only then: when both were changed at the same time,
    /// each device keeps its own. Cities and keys can't be found again easily, so nothing never replaces
    /// something: a device without a valid city, or without a valid key, doesn't remove ours, even if that is its
    /// latest state. And something replaces nothing when neither was changed after the other.
    ///
    /// When `now` is provided, remote timestamps far in the future (`> now + 15 min`) cannot overwrite valid local
    /// sections and are clamped to `now` if filling an empty/default local section; epoch-0 / negative timestamps
    /// are treated as `0`.
    ///
    /// Merging the same bundle twice changes nothing.
    static func merge(local: SyncBundle, remote: SyncBundle, now: Int64? = nil) -> SyncBundle {
        let mergedCities = newest(
            local.cities?.sanitized(),
            remote.cities?.sanitized(),
            updatedAt: \.updatedAt,
            withUpdatedAt: { var copy = $0; copy.updatedAt = $1; return copy },
            now: now,
            hasNothingToLose: { !$0.items.contains(where: \.isValid) }
        )
        let mergedModels = newest(
            local.compareModels?.sanitized(),
            remote.compareModels?.sanitized(),
            updatedAt: \.updatedAt,
            withUpdatedAt: { var copy = $0; copy.updatedAt = $1; return copy },
            now: now,
            hasNothingToLose: { !$0.selectedIds.contains { SyncModelID.local(forCanonical: $0) != nil } }
        )
        let mergedUnits = newest(
            local.units,
            remote.units,
            updatedAt: \.updatedAt,
            withUpdatedAt: { var copy = $0; copy.updatedAt = $1; return copy },
            now: now,
            hasNothingToLose: { !$0.hasAnyRecognizedField }
        )
        let mergedPreferences = newest(
            local.preferences?.sanitized(),
            remote.preferences?.sanitized(),
            updatedAt: \.updatedAt,
            withUpdatedAt: { var copy = $0; copy.updatedAt = $1; return copy },
            now: now,
            hasNothingToLose: { _ in false }
        )
        let mergedAPIKeys = newest(
            local.apiKeys?.sanitized(),
            remote.apiKeys?.sanitized(),
            updatedAt: \.updatedAt,
            withUpdatedAt: { var copy = $0; copy.updatedAt = $1; return copy },
            now: now,
            hasNothingToLose: { !$0.hasAnyValidKey }
        )
        let mergedAccuracy = SyncAccuracy.merge(
            local: local.accuracy,
            remote: remote.accuracy,
            now: now
        )
        return SyncBundle(
            cities: mergedCities,
            compareModels: mergedModels,
            units: mergedUnits,
            preferences: mergedPreferences,
            apiKeys: mergedAPIKeys,
            accuracy: mergedAccuracy
        )
    }

    /// - Parameter hasNothingToLose: whether a section holds nothing that would be missed.
    private static func newest<Section>(
        _ local: Section?,
        _ remote: Section?,
        updatedAt: KeyPath<Section, Int64>,
        withUpdatedAt: (Section, Int64) -> Section,
        now: Int64?,
        hasNothingToLose: (Section) -> Bool
    ) -> Section? {
        func normalized(_ section: Section) -> (section: Section, effectiveTime: Int64, isFarFuture: Bool) {
            let raw = section[keyPath: updatedAt]
            let clampedLow = max(raw, 0)
            guard let now else { return (raw < 0 ? withUpdatedAt(section, 0) : section, clampedLow, false) }
            let safeNow = max(now, 0)
            let maxAllowed = safeNow <= Int64.max - SyncReplayGuard.maxClockSkew
                ? safeNow + SyncReplayGuard.maxClockSkew
                : Int64.max
            if clampedLow > maxAllowed {
                return (withUpdatedAt(section, safeNow), safeNow, true)
            }
            if raw < 0 {
                return (withUpdatedAt(section, 0), 0, false)
            }
            return (section, clampedLow, false)
        }

        guard let local else {
            guard let remote else { return nil }
            let (safeRemote, _, _) = normalized(remote)
            return hasNothingToLose(safeRemote) ? nil : safeRemote
        }
        let (safeLocal, localTime, _) = normalized(local)
        guard let remote else { return safeLocal }

        let (safeRemote, remoteTime, remoteIsFarFuture) = normalized(remote)

        // A peer with a wildly future clock (> now + 15 min) cannot overwrite valid local data.
        if remoteIsFarFuture {
            if (localTime <= 0 || hasNothingToLose(safeLocal)) && !hasNothingToLose(safeRemote) {
                return safeRemote
            }
            return safeLocal
        }

        if remoteTime > localTime {
            return !hasNothingToLose(safeRemote) || hasNothingToLose(safeLocal) ? safeRemote : safeLocal
        }
        if remoteTime == localTime {
            return hasNothingToLose(safeLocal) && !hasNothingToLose(safeRemote) ? safeRemote : safeLocal
        }
        return safeLocal
    }

    /// The same bundle without the API keys, for a device that doesn't sync them.
    func withoutAPIKeys() -> SyncBundle {
        var copy = self
        copy.apiKeys = nil
        return copy
    }

    /// The same bundle without accuracy history (used when persisting lightweight config records to UserDefaults).
    func withoutAccuracy() -> SyncBundle {
        var copy = self
        copy.accuracy = nil
        return copy
    }

    /// Deterministically trims `accuracy` against the ACTUAL sealed `SKS1:` frame byte length (`<= 512 KB`)
    /// accounting for the full `SyncEnvelope`, cities, models, units, preferences, API keys, AES-GCM tag/nonce,
    /// and Base64 expansion so `SyncSession.seal` never fails with `malformedFrame`.
    func fittedToWireFrameLimit(
        deviceName: String,
        now: Int64,
        maxFrameBytes: Int = SyncCrypto.maxFrameBytes
    ) -> SyncBundle {
        let nowDate = Date(timeIntervalSince1970: Double(max(now, 0)) / 1000.0)
        var copy = self
        if let acc = copy.accuracy {
            let cappedAcc = acc.capped(now: nowDate)
            copy.accuracy = cappedAcc.isEmpty ? nil : cappedAcc
        }
        let encoder = JSONEncoder()
        // Conservative upper-bound envelope overhead covering both SYNC_EXCHANGE (13-char type)
        // and SYNC_ACK ("re:" + 32 hex char id).
        let probeID = SyncEnvelope.replyPrefix + String(repeating: "0", count: 32)
        func sealedSize(of bundle: SyncBundle) -> Int {
            let env = SyncEnvelope(
                id: probeID,
                ts: now,
                from: deviceName,
                type: SyncEnvelope.exchange,
                bundle: bundle
            )
            guard let data = try? encoder.encode(env) else { return Int.max }
            return SyncCrypto.sealedFrameByteCount(plaintextBytes: data.count)
        }
        while sealedSize(of: copy) > maxFrameBytes, var acc = copy.accuracy, !acc.cities.isEmpty {
            if !acc.trimOneStepForWireBudget() {
                copy.accuracy = nil
                break
            }
            copy.accuracy = acc.isEmpty ? nil : acc
        }
        return copy
    }
}

// MARK: - Sections

private struct LossyDecodableItem<Element: Decodable>: Decodable {
    let value: Element?

    init(from decoder: Decoder) throws {
        value = try? Element(from: decoder)
    }
}

struct SyncCities: Codable, Equatable, Sendable {
    var updatedAt: Int64
    var items: [SyncCity]

    init(updatedAt: Int64, items: [SyncCity]) {
        self.updatedAt = updatedAt
        self.items = items
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        if let lossy = try? container.decodeIfPresent([LossyDecodableItem<SyncCity>].self, forKey: .items) {
            items = lossy.compactMap(\.value)
        } else {
            items = []
        }
    }

    /// Drops invalid coordinates/blank names, deduplicates antimeridian/diacritic matches, and caps to `SyncBundle.maxCities`.
    func sanitized() -> SyncCities {
        var kept: [SyncCity] = []
        kept.reserveCapacity(min(items.count, SyncBundle.maxCities))
        for item in items where item.isValid {
            if !kept.contains(where: { $0.matches(item) }) {
                kept.append(item)
                if kept.count >= SyncBundle.maxCities { break }
            }
        }
        return SyncCities(updatedAt: updatedAt, items: kept)
    }
}

struct SyncCity: Codable, Equatable, Sendable {
    var name: String
    var country: String
    var latitude: Double
    var longitude: Double
    /// Such as "Europe/Lisbon".
    var timeZone: String
    /// The weather source of the city on Android, such as "openmeteo". The Mac keeps it as it is.
    var forecastSource: String

    var isValid: Bool {
        latitude.isFinite && longitude.isFinite
            && abs(latitude) <= 90 && abs(longitude) <= 180
            && !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    func matches(_ other: SyncCity) -> Bool {
        guard isValid, other.isValid else { return false }
        let dLat = abs(latitude - other.latitude)
        let rawDLon = abs(longitude - other.longitude)
        let dLon = min(rawDLon, 360.0 - rawDLon)
        if dLat <= SyncReconciler.sameCityTolerance
            && (dLon <= SyncReconciler.sameCityTolerance || (abs(latitude) >= 89.99 && abs(other.latitude) >= 89.99)) {
            return true
        }
        // Diacritic-folded name + compatible country within ~15 km (e.g. Zurich / Zürich).
        let nameA = City.normalizedText(name)
        let nameB = City.normalizedText(other.name)
        guard !nameA.isEmpty, nameA == nameB else { return false }
        let countryA = City.normalizedText(country)
        let countryB = City.normalizedText(other.country)
        guard countryA.isEmpty || countryB.isEmpty || countryA == countryB else { return false }
        let a = City(id: 0, name: name, region: nil, country: country, countryCode: nil, latitude: latitude, longitude: longitude, timeZoneID: nil)
        let b = City(id: 1, name: other.name, region: nil, country: other.country, countryCode: nil, latitude: other.latitude, longitude: other.longitude, timeZoneID: nil)
        return a.distance(to: b) < 15_000.0
    }

    init(name: String, country: String, latitude: Double, longitude: Double, timeZone: String, forecastSource: String) {
        self.name = name
        self.country = country
        self.latitude = latitude
        self.longitude = longitude
        self.timeZone = timeZone
        self.forecastSource = forecastSource
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        name = try container.decode(String.self, forKey: .name)
        country = (try? container.decodeIfPresent(String.self, forKey: .country)) ?? ""
        latitude = try container.decode(Double.self, forKey: .latitude)
        longitude = try container.decode(Double.self, forKey: .longitude)
        timeZone = (try? container.decodeIfPresent(String.self, forKey: .timeZone)) ?? ""
        forecastSource = (try? container.decodeIfPresent(String.self, forKey: .forecastSource)) ?? ""
    }
}

struct SyncCompareModels: Codable, Equatable, Sendable {
    var updatedAt: Int64
    /// Canonical ids: see `SyncModelID`.
    var selectedIds: [String]

    init(updatedAt: Int64, selectedIds: [String]) {
        self.updatedAt = updatedAt
        self.selectedIds = selectedIds
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        selectedIds = (try container.decodeIfPresent([String].self, forKey: .selectedIds)) ?? []
    }

    func sanitized() -> SyncCompareModels {
        var seen: Set<String> = []
        var kept: [String] = []
        for raw in selectedIds {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, seen.insert(trimmed).inserted else { continue }
            kept.append(trimmed)
            if kept.count >= SyncBundle.maxCompareModels { break }
        }
        return SyncCompareModels(updatedAt: updatedAt, selectedIds: kept)
    }
}

struct SyncUnits: Codable, Equatable, Sendable {
    var updatedAt: Int64
    /// "C" or "F".
    var temperature: String
    /// "km/h", "mph", "kt" or "m/s".
    var speed: String
    /// "mm" or "in". Nil when omitted by an older peer (preserves local unit).
    var precipitation: String?
    /// True for 24h, false for 12h. Nil when omitted by an older peer (preserves local clock format).
    var clock24h: Bool?
    /// "hpa", "inhg", or "mmhg". Nil when omitted by an older peer (preserves local pressure unit).
    var pressure: String?

    var effectivePrecipitation: String { precipitation ?? "mm" }
    var effectiveClock24h: Bool { clock24h ?? true }

    /// True when at least one unit or clock preference is recognized by this build.
    var hasAnyRecognizedField: Bool {
        SyncUnitName.temperatureUnit(temperature) != nil
            || SyncUnitName.windUnit(speed) != nil
            || precipitation.flatMap(SyncUnitName.precipitationUnit) != nil
            || pressure.flatMap(SyncUnitName.pressureUnit) != nil
            || clock24h != nil
    }

    init(
        updatedAt: Int64,
        temperature: String,
        speed: String,
        precipitation: String? = "mm",
        clock24h: Bool? = true,
        pressure: String? = nil
    ) {
        self.updatedAt = updatedAt
        self.temperature = temperature
        self.speed = speed
        self.precipitation = precipitation
        self.clock24h = clock24h
        self.pressure = pressure
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        temperature = (try? container.decodeIfPresent(String.self, forKey: .temperature)) ?? ""
        speed = (try? container.decodeIfPresent(String.self, forKey: .speed)) ?? ""
        precipitation = try? container.decodeIfPresent(String.self, forKey: .precipitation)
        clock24h = try? container.decodeIfPresent(Bool.self, forKey: .clock24h)
        pressure = try? container.decodeIfPresent(String.self, forKey: .pressure)
    }
}

/// Shared preferences synced between Android and macOS (with Android-only fields preserved as passthrough on Mac).
struct SyncPreferences: Codable, Equatable, Sendable {
    var updatedAt: Int64
    /// "GENERAL", "CYCLING", "HIKING" or "WATER_WIND".
    var outdoorPreset: String
    var radarWindOverlay: Bool
    var radarSpeed: Int
    var divergenceAlerts: Bool
    var divergenceStrict: Bool
    /// Optional v2.5.0+ fields: nil preserves exact byte-for-byte v2.4.0 wire compatibility on round-trip.
    var rainStartingAlerts: Bool?
    var alertRainThresholdMm: Double?
    var alertTempSpreadC: Double?
    var quietHoursEnabled: Bool?
    var quietHoursStartHour: Int?
    var quietHoursEndHour: Int?
    var weightConsensusByAccuracy: Bool?
    var showAirQuality: Bool?
    var aqiScale: String?
    var severeWeatherAlerts: Bool?
    var customOutdoorMaxWindKmh: Double?
    var customOutdoorMaxCloudPct: Double?
    var customOutdoorMinTempC: Double?
    var customOutdoorMaxTempC: Double?
    var customOutdoorDaylightMode: String?
    var radarCityPins: Bool?

    var effectiveRainStartingAlerts: Bool { rainStartingAlerts ?? true }
    var effectiveSevereWeatherAlerts: Bool { severeWeatherAlerts ?? true }
    var effectiveAlertRainThresholdMm: Double {
        alertRainThresholdMm.flatMap { $0.isFinite ? $0 : nil } ?? 3.0
    }
    var effectiveAlertTempSpreadC: Double {
        alertTempSpreadC.flatMap { $0.isFinite ? $0 : nil } ?? 5.0
    }
    var effectiveQuietHoursEnabled: Bool { quietHoursEnabled ?? true }
    var effectiveQuietHoursStartHour: Int { quietHoursStartHour ?? 22 }
    var effectiveQuietHoursEndHour: Int { quietHoursEndHour ?? 7 }
    var effectiveWeightConsensusByAccuracy: Bool { weightConsensusByAccuracy ?? false }
    var effectiveShowAirQuality: Bool { showAirQuality ?? true }
    var resolvedAQIScale: AQIScale? { AQIScale.fromWireCode(aqiScale) }
    var resolvedOutdoorPreset: OutdoorPreset { OutdoorPreset.fromWireId(outdoorPreset) }
    var resolvedOutdoorPresetStrict: OutdoorPreset? { OutdoorPreset.fromWireIdStrict(outdoorPreset) }
    var effectiveRadarCityPins: Bool { radarCityPins ?? true }

    func sanitized() -> SyncPreferences {
        var copy = self
        copy.radarSpeed = radarSpeed >= 2 ? 2 : 1
        copy.alertRainThresholdMm = alertRainThresholdMm.flatMap { $0.isFinite ? min(max($0, 0.5), 25.0) : nil }
        copy.alertTempSpreadC = alertTempSpreadC.flatMap { $0.isFinite ? min(max($0, 1.5), 15.0) : nil }
        copy.quietHoursStartHour = quietHoursStartHour.map { (($0 % 24) + 24) % 24 }
        copy.quietHoursEndHour = quietHoursEndHour.map { (($0 % 24) + 24) % 24 }
        copy.customOutdoorMaxWindKmh = customOutdoorMaxWindKmh.flatMap { $0.isFinite ? min(max($0, 10.0), 60.0) : nil }
        copy.customOutdoorMaxCloudPct = customOutdoorMaxCloudPct.flatMap { $0.isFinite ? min(max($0, 10.0), 100.0) : nil }
        let safeMin = customOutdoorMinTempC.flatMap { $0.isFinite ? min(max($0, -20.0), 35.0) : nil }
        let rawMax = customOutdoorMaxTempC.flatMap { $0.isFinite ? min(max($0, -18.0), 45.0) : nil }
        copy.customOutdoorMinTempC = safeMin
        if let lo = safeMin, let hi = rawMax {
            copy.customOutdoorMaxTempC = min(max(hi, lo + 2.0), 45.0)
        } else {
            copy.customOutdoorMaxTempC = rawMax
        }
        return copy
    }

    func resolvedCustomOutdoorThresholds(fallback: CustomOutdoorThresholds = CustomOutdoorThresholds()) -> CustomOutdoorThresholds {
        let safeWind = customOutdoorMaxWindKmh.flatMap { $0.isFinite ? $0 : nil }
        let safeCloud = customOutdoorMaxCloudPct.flatMap { $0.isFinite ? $0 : nil }
        let safeMin = customOutdoorMinTempC.flatMap { $0.isFinite ? $0 : nil }
        let safeMax = customOutdoorMaxTempC.flatMap { $0.isFinite ? $0 : nil }
        let safeMode: OutdoorDaylightMode? = customOutdoorDaylightMode.flatMap { raw in
            switch raw.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
            case "DAY": return .daylight
            case "NIGHT": return .night
            case "ANY": return .any
            default: return nil
            }
        }
        if safeWind == nil,
           safeCloud == nil,
           safeMin == nil,
           safeMax == nil,
           safeMode == nil {
            return fallback
        }
        return CustomOutdoorThresholds(
            maxWindKmh: safeWind ?? fallback.maxWindKmh,
            maxCloudPct: safeCloud ?? fallback.maxCloudPct,
            minTempC: safeMin ?? fallback.minTempC,
            maxTempC: safeMax ?? fallback.maxTempC,
            daylightMode: safeMode ?? fallback.daylightMode
        ).normalized()
    }

    init(
        updatedAt: Int64,
        outdoorPreset: String,
        radarWindOverlay: Bool,
        radarSpeed: Int,
        divergenceAlerts: Bool,
        divergenceStrict: Bool,
        rainStartingAlerts: Bool? = nil,
        alertRainThresholdMm: Double? = nil,
        alertTempSpreadC: Double? = nil,
        quietHoursEnabled: Bool? = nil,
        quietHoursStartHour: Int? = nil,
        quietHoursEndHour: Int? = nil,
        weightConsensusByAccuracy: Bool? = nil,
        showAirQuality: Bool? = nil,
        aqiScale: String? = nil,
        severeWeatherAlerts: Bool? = nil,
        customOutdoorMaxWindKmh: Double? = nil,
        customOutdoorMaxCloudPct: Double? = nil,
        customOutdoorMinTempC: Double? = nil,
        customOutdoorMaxTempC: Double? = nil,
        customOutdoorDaylightMode: String? = nil,
        radarCityPins: Bool? = nil
    ) {
        self.updatedAt = updatedAt
        self.outdoorPreset = outdoorPreset
        self.radarWindOverlay = radarWindOverlay
        self.radarSpeed = radarSpeed
        self.divergenceAlerts = divergenceAlerts
        self.divergenceStrict = divergenceStrict
        self.rainStartingAlerts = rainStartingAlerts
        self.alertRainThresholdMm = alertRainThresholdMm
        self.alertTempSpreadC = alertTempSpreadC
        self.quietHoursEnabled = quietHoursEnabled
        self.quietHoursStartHour = quietHoursStartHour
        self.quietHoursEndHour = quietHoursEndHour
        self.weightConsensusByAccuracy = weightConsensusByAccuracy
        self.showAirQuality = showAirQuality
        self.aqiScale = aqiScale
        self.severeWeatherAlerts = severeWeatherAlerts
        self.customOutdoorMaxWindKmh = customOutdoorMaxWindKmh
        self.customOutdoorMaxCloudPct = customOutdoorMaxCloudPct
        self.customOutdoorMinTempC = customOutdoorMinTempC
        self.customOutdoorMaxTempC = customOutdoorMaxTempC
        self.customOutdoorDaylightMode = customOutdoorDaylightMode
        self.radarCityPins = radarCityPins
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        outdoorPreset = (try? container.decodeIfPresent(String.self, forKey: .outdoorPreset)) ?? "GENERAL"
        radarWindOverlay = (try? container.decodeIfPresent(Bool.self, forKey: .radarWindOverlay)) ?? false
        radarSpeed = (try? container.decodeIfPresent(Int.self, forKey: .radarSpeed)) ?? 1
        divergenceAlerts = (try? container.decodeIfPresent(Bool.self, forKey: .divergenceAlerts)) ?? false
        divergenceStrict = (try? container.decodeIfPresent(Bool.self, forKey: .divergenceStrict)) ?? false
        rainStartingAlerts = try? container.decodeIfPresent(Bool.self, forKey: .rainStartingAlerts)
        alertRainThresholdMm = try? container.decodeIfPresent(Double.self, forKey: .alertRainThresholdMm)
        alertTempSpreadC = try? container.decodeIfPresent(Double.self, forKey: .alertTempSpreadC)
        quietHoursEnabled = try? container.decodeIfPresent(Bool.self, forKey: .quietHoursEnabled)
        quietHoursStartHour = try? container.decodeIfPresent(Int.self, forKey: .quietHoursStartHour)
        quietHoursEndHour = try? container.decodeIfPresent(Int.self, forKey: .quietHoursEndHour)
        weightConsensusByAccuracy = try? container.decodeIfPresent(Bool.self, forKey: .weightConsensusByAccuracy)
        showAirQuality = try? container.decodeIfPresent(Bool.self, forKey: .showAirQuality)
        aqiScale = try? container.decodeIfPresent(String.self, forKey: .aqiScale)
        severeWeatherAlerts = try? container.decodeIfPresent(Bool.self, forKey: .severeWeatherAlerts)
        customOutdoorMaxWindKmh = try? container.decodeIfPresent(Double.self, forKey: .customOutdoorMaxWindKmh)
        customOutdoorMaxCloudPct = try? container.decodeIfPresent(Double.self, forKey: .customOutdoorMaxCloudPct)
        customOutdoorMinTempC = try? container.decodeIfPresent(Double.self, forKey: .customOutdoorMinTempC)
        customOutdoorMaxTempC = try? container.decodeIfPresent(Double.self, forKey: .customOutdoorMaxTempC)
        customOutdoorDaylightMode = try? container.decodeIfPresent(String.self, forKey: .customOutdoorDaylightMode)
        radarCityPins = try? container.decodeIfPresent(Bool.self, forKey: .radarCityPins)
    }
}

/// Private keys of weather services, such as the one of AEMET under "aemet". Never written anywhere but in
/// `FileSecretStore`, and never logged.
struct SyncAPIKeys: Codable, Equatable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    static let aemet = "aemet"
    /// Longer than this, Skysplit for Android doesn't take it for a key.
    static let maxKeyLength = 1024

    var description: String {
        "SyncAPIKeys(count: \(keys.count), updatedAt: \(updatedAt))"
    }

    var debugDescription: String { description }

    /// A key as it was pasted, without the spaces and line breaks that come with it.
    ///
    /// - Returns: nil for what is too long to be a key.
    static func cleaned(_ text: String) -> String? {
        let scalars = text.unicodeScalars.filter {
            !CharacterSet.whitespacesAndNewlines.contains($0) && !CharacterSet.controlCharacters.contains($0)
        }
        let key = String(String.UnicodeScalarView(scalars))
        return key.count <= maxKeyLength ? key : nil
    }

    var updatedAt: Int64
    var keys: [String: String]

    var hasAnyValidKey: Bool {
        keys.contains { name, raw in
            !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                && Self.cleaned(raw).map { !$0.isEmpty } == true
        }
    }

    func sanitized() -> SyncAPIKeys {
        var cleanMap: [String: String] = [:]
        for name in keys.keys.sorted() {
            let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedName.isEmpty,
                  let raw = keys[name],
                  let clean = Self.cleaned(raw),
                  !clean.isEmpty else { continue }
            cleanMap[trimmedName] = clean
            if cleanMap.count >= SyncBundle.maxAPIKeys { break }
        }
        return SyncAPIKeys(updatedAt: updatedAt, keys: cleanMap)
    }

    init(updatedAt: Int64, keys: [String: String]) {
        self.updatedAt = updatedAt
        self.keys = keys
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        keys = (try container.decodeIfPresent([String: String].self, forKey: .keys)) ?? [:]
    }
}

// MARK: - Accuracy Mesh Wire DTOs

/// Wire representation of a pending `ForecastSnapshot` inside `SyncAccuracyCity.pending`.
/// Uses **epoch milliseconds** for `t` and `s` (matching Android and `SyncBundle.updatedAt`) and canonical
/// `SyncModelID` for `m`, while defensively normalizing epoch seconds (`< 100_000_000_000`) on decode.
struct SyncAccuracySnapshot: Codable, Equatable, Hashable, Sendable {
    /// Canonical `SyncModelID` on the wire (e.g. `"ecmwf_ifs"`, `"gfs"`, `"icon"`).
    var modelID: String
    var leadHours: Int
    /// Target UTC hour start in epoch milliseconds.
    var targetTimeMillis: Int64
    var temperature: Double?
    var windSpeed: Double?
    var precipitation: Double?
    /// Precipitation window start in epoch milliseconds.
    var rainStartMillis: Int64
    var rainHours: Int

    private static let secondsThreshold: Int64 = 100_000_000_000
    private static let maxValidEpochMillis: Int64 = 253_402_300_799_000
    private static let maxModelIDLength = 64

    init(
        modelID: String,
        leadHours: Int,
        targetTimeMillis: Int64,
        temperature: Double? = nil,
        windSpeed: Double? = nil,
        precipitation: Double? = nil,
        rainStartMillis: Int64? = nil,
        rainHours: Int = 1
    ) {
        self.modelID = String(Self.canonicalModelID(modelID).prefix(Self.maxModelIDLength))
        self.leadHours = leadHours
        let normTarget = Self.normalizeEpochMillis(targetTimeMillis)
        self.targetTimeMillis = normTarget
        self.temperature = temperature
        self.windSpeed = windSpeed
        self.precipitation = precipitation
        let normStart = rainStartMillis.map(Self.normalizeEpochMillis) ?? normTarget
        self.rainStartMillis = normStart > 0 ? normStart : normTarget
        self.rainHours = min(max(rainHours, 1), AccuracyEngine.maxSnapshotRainHours)
    }

    init(fromLocal snapshot: ForecastSnapshot) {
        let targetMs = AccuracyEngine.safeEpochMillis(snapshot.targetTime) ?? 0
        let rainStartMs = AccuracyEngine.safeEpochMillis(snapshot.rainStart) ?? targetMs
        self.init(
            modelID: Self.canonicalModelID(snapshot.modelID),
            leadHours: snapshot.leadHours,
            targetTimeMillis: targetMs,
            temperature: snapshot.temperature,
            windSpeed: snapshot.windSpeed,
            precipitation: snapshot.precipitation,
            rainStartMillis: rainStartMs,
            rainHours: snapshot.rainHours
        )
    }

    func toLocalSnapshot() -> ForecastSnapshot {
        let localModel = SyncModelID.local(forCanonical: modelID) ?? modelID
        return ForecastSnapshot(
            modelID: localModel,
            leadHours: leadHours,
            targetTime: Date(timeIntervalSince1970: Double(targetTimeMillis) / 1000.0),
            temperature: temperature,
            windSpeed: windSpeed,
            precipitation: precipitation,
            rainStart: Date(timeIntervalSince1970: Double(rainStartMillis) / 1000.0),
            rainHours: rainHours
        )
    }

    /// Converts to a `ForecastSnapshot` while keeping canonical `modelID` for wire-level CRDT merges.
    func toCanonicalSnapshot() -> ForecastSnapshot {
        ForecastSnapshot(
            modelID: Self.canonicalModelID(modelID),
            leadHours: leadHours,
            targetTime: Date(timeIntervalSince1970: Double(targetTimeMillis) / 1000.0),
            temperature: temperature,
            windSpeed: windSpeed,
            precipitation: precipitation,
            rainStart: Date(timeIntervalSince1970: Double(rainStartMillis) / 1000.0),
            rainHours: rainHours
        )
    }

    static func canonicalModelID(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let canonical = SyncModelID.canonical(forLocal: trimmed) {
            return canonical
        }
        if let local = SyncModelID.local(forCanonical: trimmed),
           let canonical = SyncModelID.canonical(forLocal: local) {
            return canonical
        }
        return trimmed
    }

    static func normalizeEpochMillis(_ raw: Int64) -> Int64 {
        guard raw > 0 else { return 0 }
        let normalized: Int64
        if raw < secondsThreshold {
            normalized = raw <= Int64.max / 1000 ? raw * 1000 : Int64.max
        } else {
            normalized = raw
        }
        return normalized <= maxValidEpochMillis ? normalized : 0
    }

    private enum CodingKeys: String, CodingKey {
        case modelID = "m"
        case leadHours = "l"
        case targetTimeMillis = "t"
        case temperature = "c"
        case windSpeed = "w"
        case precipitation = "p"
        case rainStartMillis = "s"
        case rainHours = "h"
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let rawModel = try container.decode(String.self, forKey: .modelID)
        modelID = String(Self.canonicalModelID(rawModel).prefix(Self.maxModelIDLength))
        leadHours = try container.decode(Int.self, forKey: .leadHours)
        if let intTarget = try? container.decode(Int64.self, forKey: .targetTimeMillis) {
            let norm = Self.normalizeEpochMillis(intTarget)
            guard norm > 0 else {
                throw DecodingError.dataCorruptedError(forKey: .targetTimeMillis, in: container, debugDescription: "Out-of-range t")
            }
            targetTimeMillis = norm
        } else {
            let dblTarget = try container.decode(Double.self, forKey: .targetTimeMillis)
            guard dblTarget.isFinite, dblTarget > 0, dblTarget <= Double(Self.maxValidEpochMillis) else {
                throw DecodingError.dataCorruptedError(forKey: .targetTimeMillis, in: container, debugDescription: "Out-of-range t")
            }
            let norm = Self.normalizeEpochMillis(Int64(dblTarget.rounded()))
            guard norm > 0 else {
                throw DecodingError.dataCorruptedError(forKey: .targetTimeMillis, in: container, debugDescription: "Out-of-range t")
            }
            targetTimeMillis = norm
        }
        temperature = try? container.decodeIfPresent(Double.self, forKey: .temperature)
        windSpeed = try? container.decodeIfPresent(Double.self, forKey: .windSpeed)
        precipitation = try? container.decodeIfPresent(Double.self, forKey: .precipitation)
        if let intStart = try? container.decodeIfPresent(Int64.self, forKey: .rainStartMillis) {
            let norm = Self.normalizeEpochMillis(intStart)
            rainStartMillis = norm > 0 ? norm : targetTimeMillis
        } else if let dblStart = try? container.decodeIfPresent(Double.self, forKey: .rainStartMillis),
                  dblStart.isFinite, dblStart > 0, dblStart <= Double(Self.maxValidEpochMillis) {
            let norm = Self.normalizeEpochMillis(Int64(dblStart.rounded()))
            rainStartMillis = norm > 0 ? norm : targetTimeMillis
        } else {
            rainStartMillis = targetTimeMillis
        }
        rainHours = min(max((try? container.decodeIfPresent(Int.self, forKey: .rainHours)) ?? 1, 1), AccuracyEngine.maxSnapshotRainHours)
    }

    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(Self.canonicalModelID(modelID), forKey: .modelID)
        try container.encode(leadHours, forKey: .leadHours)
        try container.encode(targetTimeMillis, forKey: .targetTimeMillis)
        try container.encodeIfPresent(temperature, forKey: .temperature)
        try container.encodeIfPresent(windSpeed, forKey: .windSpeed)
        try container.encodeIfPresent(precipitation, forKey: .precipitation)
        if rainStartMillis != targetTimeMillis {
            try container.encode(rainStartMillis, forKey: .rainStartMillis)
        }
        if rainHours != 1 {
            try container.encode(rainHours, forKey: .rainHours)
        }
    }
}

/// Wire accuracy payload for one tracked place, keyed by canonical `coordKey` (`"%.2f,%.2f"`).
struct SyncAccuracyCity: Codable, Equatable, Sendable {
    var coordKey: String
    var cityName: String
    /// Daily accuracy buckets using canonical `SyncModelID` for `m`.
    var buckets: [AccuracyBucket]
    /// Pending forecast snapshots using canonical `SyncModelID` for `m` and epoch ms for `t`/`s`.
    var pending: [SyncAccuracySnapshot]

    var isEmpty: Bool {
        buckets.isEmpty && pending.isEmpty
    }

    private static let maxCityNameLength = 120

    init(
        coordKey: String,
        cityName: String,
        buckets: [AccuracyBucket] = [],
        pending: [SyncAccuracySnapshot] = []
    ) {
        self.coordKey = coordKey
        self.cityName = String(cityName.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxCityNameLength))
        self.buckets = buckets.map { bucket in
            var copy = bucket
            copy.modelID = String(SyncAccuracySnapshot.canonicalModelID(bucket.modelID).prefix(64))
            copy.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            return copy
        }
        self.pending = pending
    }

    private enum CodingKeys: String, CodingKey {
        case coordKey
        case cityName
        case buckets
        case pending
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        coordKey = try container.decode(String.self, forKey: .coordKey)
        let rawName = (try? container.decodeIfPresent(String.self, forKey: .cityName)) ?? ""
        cityName = String(rawName.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxCityNameLength))
        let decodedBuckets = (try? container.decodeIfPresent(LossyArray<AccuracyBucket>.self, forKey: .buckets))?.elements ?? []
        buckets = decodedBuckets.map { bucket in
            var copy = bucket
            copy.modelID = String(SyncAccuracySnapshot.canonicalModelID(bucket.modelID).prefix(64))
            copy.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            return copy
        }
        pending = (try? container.decodeIfPresent(LossyArray<SyncAccuracySnapshot>.self, forKey: .pending))?.elements ?? []
    }

    /// Converts a local city's `AccuracyHistory` into a wire `SyncAccuracyCity` with canonical model IDs & ms timestamps.
    static func fromLocal(city: City, history: AccuracyHistory, now: Date) -> SyncAccuracyCity? {
        let pruned = AccuracyEngine.prune(history, now: now)
        guard !pruned.buckets.isEmpty || !pruned.pending.isEmpty else { return nil }
        let wireBuckets: [AccuracyBucket] = pruned.buckets.map { bucket in
            var copy = bucket
            copy.modelID = SyncAccuracySnapshot.canonicalModelID(bucket.modelID)
            copy.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            return copy
        }
        let wirePending = pruned.pending.map(SyncAccuracySnapshot.init(fromLocal:))
        return SyncAccuracyCity(
            coordKey: AccuracyStore.canonicalCoordKey(latitude: city.latitude, longitude: city.longitude),
            cityName: city.name,
            buckets: wireBuckets,
            pending: wirePending
        )
    }

    /// Converts wire buckets & pending snapshots into a local `AccuracyHistory` with local macOS model IDs & `Date`s.
    func toLocalHistory() -> AccuracyHistory {
        let localBuckets: [AccuracyBucket] = buckets.map { bucket in
            var copy = bucket
            copy.modelID = SyncModelID.local(forCanonical: bucket.modelID) ?? bucket.modelID
            copy.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            return copy
        }
        let localPending = pending.map { $0.toLocalSnapshot() }
        return AccuracyHistory(pending: localPending, buckets: localBuckets)
    }

    /// Converts wire buckets & pending snapshots into a canonical-model-ID `AccuracyHistory` for wire-level CRDT merges.
    func toCanonicalHistory() -> AccuracyHistory {
        let canonicalBuckets: [AccuracyBucket] = buckets.map { bucket in
            var copy = bucket
            copy.modelID = SyncAccuracySnapshot.canonicalModelID(bucket.modelID)
            copy.verifiedHoursMask = AccuracyBucket.sanitizeHoursMask(bucket.verifiedHoursMask, sampleCount: bucket.sampleCount)
            return copy
        }
        let canonicalPending = pending.map { $0.toCanonicalSnapshot() }
        return AccuracyHistory(pending: canonicalPending, buckets: canonicalBuckets)
    }

    /// Rebuilds a `SyncAccuracyCity` from a canonical-model-ID `AccuracyHistory`.
    static func fromCanonicalHistory(coordKey: String, cityName: String, history: AccuracyHistory) -> SyncAccuracyCity {
        SyncAccuracyCity(
            coordKey: coordKey,
            cityName: cityName,
            buckets: history.buckets,
            pending: history.pending.map(SyncAccuracySnapshot.init(fromLocal:))
        )
    }
}

/// Unified Tailscale Accuracy Mesh payload inside `SyncBundle` (`schemaVersion = 1` preserved).
/// Merged via idempotent, commutative CRDT union across peers (never LWW replacement).
struct SyncAccuracy: Codable, Equatable, Sendable {
    static let maxCities = 16
    static let maxTotalBuckets = 600
    static let maxTotalPending = 180
    /// Plaintext JSON byte ceiling (`320 KB`) ensuring the base64 AES-GCM `SKS1:` frame stays safely under `512 KB`.
    static let maxPlaintextBytes = 320 * 1024

    var updatedAt: Int64
    var cities: [SyncAccuracyCity]

    var isEmpty: Bool {
        cities.allSatisfy(\.isEmpty)
    }

    var totalBucketCount: Int {
        cities.reduce(0) { $0 + $1.buckets.count }
    }

    var totalPendingCount: Int {
        cities.reduce(0) { $0 + $1.pending.count }
    }

    init(updatedAt: Int64, cities: [SyncAccuracyCity]) {
        self.updatedAt = max(updatedAt, 0)
        self.cities = cities
    }

    private enum CodingKeys: String, CodingKey {
        case updatedAt
        case cities
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        updatedAt = max((try? container.decodeIfPresent(Int64.self, forKey: .updatedAt)) ?? 0, 0)
        cities = (try? container.decodeIfPresent(LossyArray<SyncAccuracyCity>.self, forKey: .cities))?.elements ?? []
    }

    /// Idempotent CRDT union of local and remote `SyncAccuracy` payloads, enforcing city/bucket/pending/byte bounds.
    static func merge(local: SyncAccuracy?, remote: SyncAccuracy?, now: Int64? = nil) -> SyncAccuracy? {
        func clampedTime(_ raw: Int64?) -> Int64 {
            guard let raw else { return 0 }
            let nonNeg = max(raw, 0)
            guard let now else { return nonNeg }
            let safeNow = max(now, 0)
            let maxAllowed = safeNow <= Int64.max - SyncReplayGuard.maxClockSkew
                ? safeNow + SyncReplayGuard.maxClockSkew
                : Int64.max
            return min(nonNeg, maxAllowed)
        }

        let localTime = clampedTime(local?.updatedAt)
        let remoteTime = clampedTime(remote?.updatedAt)
        let mergedUpdatedAt = max(localTime, remoteTime)

        let effectiveNowMs: Int64 = {
            if let now, now > 0 { return now }
            if mergedUpdatedAt > 0 { return mergedUpdatedAt }
            return SyncCrypto.milliseconds()
        }()
        let nowDate = Date(timeIntervalSince1970: Double(effectiveNowMs) / 1000.0)

        var mergedCities: [SyncAccuracyCity] = []

        func ingest(_ incoming: [SyncAccuracyCity]) {
            for city in incoming {
                let normKey = Self.normalizedCoordKey(city.coordKey)
                guard !normKey.isEmpty else { continue }
                let incomingHistory = city.toCanonicalHistory()
                if let idx = mergedCities.firstIndex(where: { AccuracyStore.coordKeysMatch($0.coordKey, normKey) }) {
                    let existing = mergedCities[idx]
                    let combined = AccuracyEngine.merge(
                        local: existing.toCanonicalHistory(),
                        remote: incomingHistory,
                        now: nowDate
                    )
                    // Strictly commutative canonical key & cityName choice regardless of merge order.
                    let chosenKey = min(existing.coordKey, normKey)
                    let nameA = existing.cityName.trimmingCharacters(in: .whitespacesAndNewlines)
                    let nameB = city.cityName.trimmingCharacters(in: .whitespacesAndNewlines)
                    let chosenName: String = {
                        if nameA.isEmpty { return nameB }
                        if nameB.isEmpty { return nameA }
                        return min(nameA, nameB)
                    }()
                    mergedCities[idx] = SyncAccuracyCity.fromCanonicalHistory(
                        coordKey: chosenKey,
                        cityName: chosenName,
                        history: combined
                    )
                } else {
                    let cleaned = AccuracyEngine.merge(
                        local: AccuracyHistory(),
                        remote: incomingHistory,
                        now: nowDate
                    )
                    let candidate = SyncAccuracyCity.fromCanonicalHistory(
                        coordKey: normKey,
                        cityName: city.cityName,
                        history: cleaned
                    )
                    if !candidate.isEmpty {
                        mergedCities.append(candidate)
                    }
                }
            }
        }

        if let local { ingest(local.cities) }
        if let remote { ingest(remote.cities) }

        let result = SyncAccuracy(updatedAt: mergedUpdatedAt, cities: mergedCities).capped(now: nowDate)
        return result.isEmpty ? nil : result
    }

    /// Enforces `<= 16` cities, 30-day window, `<= 600` buckets total, `<= 180` pending total,
    /// deterministic canonical ordering, and `<= 320 KB` plaintext JSON budget.
    func capped(now: Date = Date(), maxPlaintextBytes: Int = SyncAccuracy.maxPlaintextBytes) -> SyncAccuracy {
        let today = AccuracyEngine.day(of: now)
        let firstDay = today - AccuracyEngine.windowInDays + 1
        let oldestPendingMs = AccuracyEngine.safeEpochMillis(now.addingTimeInterval(-AccuracyEngine.maxPendingAge)) ?? 0
        let newestPendingMs = AccuracyEngine.safeEpochMillis(
            now.addingTimeInterval(Double((AccuracyEngine.leadHours.max() ?? 0) + 1) * secondsPerHour)
        ) ?? Int64.max

        var activeCities: [SyncAccuracyCity] = cities.compactMap { city in
            let normKey = Self.normalizedCoordKey(city.coordKey)
            guard !normKey.isEmpty else { return nil }
            let filteredBuckets = city.buckets.compactMap { bucket -> AccuracyBucket? in
                guard let clean = AccuracyEngine.sanitizeBucket(bucket),
                      clean.day >= firstDay, clean.day <= today else { return nil }
                return clean
            }
            let filteredPending = city.pending.filter {
                !$0.modelID.isEmpty
                    && AccuracyEngine.leadHours.contains($0.leadHours)
                    && $0.targetTimeMillis > 0
                    && $0.targetTimeMillis >= oldestPendingMs
                    && $0.targetTimeMillis <= newestPendingMs
            }
            guard !filteredBuckets.isEmpty || !filteredPending.isEmpty else { return nil }
            return SyncAccuracyCity(
                coordKey: normKey,
                cityName: city.cityName,
                buckets: filteredBuckets,
                pending: filteredPending
            )
        }

        // 1. Cap cities to <= 16 (keep most recently active cities first), then canonical-sort by coordKey.
        if activeCities.count > Self.maxCities {
            activeCities.sort { lhs, rhs in
                let lDay = lhs.buckets.map(\.day).max() ?? Int.min
                let rDay = rhs.buckets.map(\.day).max() ?? Int.min
                if lDay != rDay { return lDay > rDay }
                let lPending = lhs.pending.map(\.targetTimeMillis).max() ?? Int64.min
                let rPending = rhs.pending.map(\.targetTimeMillis).max() ?? Int64.min
                if lPending != rPending { return lPending > rPending }
                if lhs.buckets.count + lhs.pending.count != rhs.buckets.count + rhs.pending.count {
                    return lhs.buckets.count + lhs.pending.count > rhs.buckets.count + rhs.pending.count
                }
                return lhs.coordKey < rhs.coordKey
            }
            activeCities = Array(activeCities.prefix(Self.maxCities))
        }
        activeCities.sort { $0.coordKey < $1.coordKey }

        // 2. Cap total buckets across all cities to <= 600 (trim oldest days first).
        Self.trimBuckets(&activeCities, maxTotal: Self.maxTotalBuckets)

        // 3. Cap total pending across all cities to <= 180 (trim oldest target times first).
        Self.trimPending(&activeCities, maxTotal: Self.maxTotalPending)

        // Canonicalize internal ordering of buckets & pending within each city.
        Self.canonicalize(&activeCities)

        // 4. Enforce plaintext JSON byte budget (<= 320 KB).
        let encoder = JSONEncoder()
        var result = SyncAccuracy(updatedAt: updatedAt, cities: activeCities)
        while let data = try? encoder.encode(result), data.count > maxPlaintextBytes, !result.cities.isEmpty {
            if !result.trimOneStepForWireBudget() { break }
        }
        return result
    }

    /// Deterministically trims one step of oldest accuracy data (oldest UTC day across cities, then pending,
    /// then oldest city) to satisfy wire-frame byte budgets. Returns `false` if nothing remains to trim.
    mutating func trimOneStepForWireBudget() -> Bool {
        guard !cities.isEmpty else { return false }
        if let oldestDay = cities.flatMap({ $0.buckets.map(\.day) }).min() {
            for idx in cities.indices {
                cities[idx].buckets.removeAll { $0.day == oldestDay }
            }
            Self.canonicalize(&cities)
            return true
        }
        let totalPending = totalPendingCount
        if totalPending > 1 {
            let target = max((totalPending * 3) / 4, 0)
            Self.trimPending(&cities, maxTotal: target)
            Self.canonicalize(&cities)
            return true
        }
        if totalPending == 1 {
            cities = []
            return true
        }
        cities.removeLast()
        return true
    }

    private static func canonicalize(_ cities: inout [SyncAccuracyCity]) {
        cities.removeAll(where: \.isEmpty)
        cities.sort { $0.coordKey < $1.coordKey }
        for idx in cities.indices {
            cities[idx].buckets.sort {
                ($0.day, $0.modelID, $0.leadHours) < ($1.day, $1.modelID, $1.leadHours)
            }
            cities[idx].pending.sort {
                ($0.targetTimeMillis, $0.leadHours, $0.modelID) < ($1.targetTimeMillis, $1.leadHours, $1.modelID)
            }
        }
    }

    private static func trimBuckets(_ cities: inout [SyncAccuracyCity], maxTotal: Int) {
        let total = cities.reduce(0) { $0 + $1.buckets.count }
        guard total > maxTotal else { return }
        struct Entry {
            let cityIndex: Int
            let coordKey: String
            let bucketIndex: Int
            let day: Int
            let sampleCount: Int
            let leadHours: Int
            let modelID: String
        }
        var all: [Entry] = []
        all.reserveCapacity(total)
        for (cIdx, city) in cities.enumerated() {
            for (bIdx, bucket) in city.buckets.enumerated() {
                all.append(Entry(
                    cityIndex: cIdx,
                    coordKey: city.coordKey,
                    bucketIndex: bIdx,
                    day: bucket.day,
                    sampleCount: bucket.sampleCount,
                    leadHours: bucket.leadHours,
                    modelID: bucket.modelID
                ))
            }
        }
        all.sort {
            if $0.day != $1.day { return $0.day > $1.day }
            if $0.sampleCount != $1.sampleCount { return $0.sampleCount > $1.sampleCount }
            if $0.coordKey != $1.coordKey { return $0.coordKey < $1.coordKey }
            if $0.modelID != $1.modelID { return $0.modelID < $1.modelID }
            return $0.leadHours < $1.leadHours
        }
        var keepIndicesByCity: [Int: Set<Int>] = [:]
        for entry in all.prefix(maxTotal) {
            keepIndicesByCity[entry.cityIndex, default: []].insert(entry.bucketIndex)
        }
        for cIdx in cities.indices {
            let keep = keepIndicesByCity[cIdx] ?? []
            cities[cIdx].buckets = cities[cIdx].buckets.enumerated().compactMap { keep.contains($0.offset) ? $0.element : nil }
        }
    }

    private static func trimPending(_ cities: inout [SyncAccuracyCity], maxTotal: Int) {
        let total = cities.reduce(0) { $0 + $1.pending.count }
        guard total > maxTotal else { return }
        struct Entry {
            let cityIndex: Int
            let coordKey: String
            let snapIndex: Int
            let targetMs: Int64
            let leadHours: Int
            let modelID: String
        }
        var all: [Entry] = []
        all.reserveCapacity(total)
        for (cIdx, city) in cities.enumerated() {
            for (sIdx, snap) in city.pending.enumerated() {
                all.append(Entry(
                    cityIndex: cIdx,
                    coordKey: city.coordKey,
                    snapIndex: sIdx,
                    targetMs: snap.targetTimeMillis,
                    leadHours: snap.leadHours,
                    modelID: snap.modelID
                ))
            }
        }
        all.sort {
            if $0.targetMs != $1.targetMs { return $0.targetMs > $1.targetMs }
            if $0.leadHours != $1.leadHours { return $0.leadHours < $1.leadHours }
            if $0.coordKey != $1.coordKey { return $0.coordKey < $1.coordKey }
            return $0.modelID < $1.modelID
        }
        var keepIndicesByCity: [Int: Set<Int>] = [:]
        for entry in all.prefix(maxTotal) {
            keepIndicesByCity[entry.cityIndex, default: []].insert(entry.snapIndex)
        }
        for cIdx in cities.indices {
            let keep = keepIndicesByCity[cIdx] ?? []
            cities[cIdx].pending = cities[cIdx].pending.enumerated().compactMap { keep.contains($0.offset) ? $0.element : nil }
        }
    }

    private static func normalizedCoordKey(_ raw: String) -> String {
        guard let parsed = AccuracyStore.parseCoordKey(raw) else { return "" }
        return AccuracyStore.canonicalCoordKey(latitude: parsed.latitude, longitude: parsed.longitude)
    }
}

// MARK: - Models

/// Names of the models on the wire. They don't depend on which variant of a model each app asks Open-Meteo for.
enum SyncModelID {
    /// Canonical id for each model of the catalog.
    private static let canonicalByLocal: [String: String] = [
        WeatherModel.ecmwf.id: "ecmwf_ifs",
        WeatherModel.gfs.id: "gfs",
        WeatherModel.icon.id: "icon",
        WeatherModel.meteoFrance.id: "meteofrance",
        WeatherModel.metNorway.id: "metno",
        WeatherModel.gem.id: "gem",
        WeatherModel.aemet.id: "aemet",
    ]

    /// Every canonical id, in display order.
    static let canonical: [String] = WeatherModel.catalog.compactMap { canonicalByLocal[$0.id] }

    static func canonical(forLocal id: String) -> String? {
        canonicalByLocal[id]
    }

    /// - Returns: the id of the model in the catalog. Nil for a model the Mac doesn't have.
    static func local(forCanonical id: String) -> String? {
        let wanted = id.lowercased()
        if let match = canonicalByLocal.first(where: { $0.value == wanted }) { return match.key }
        // An id of Open-Meteo, should a device send one.
        return WeatherModel.named(wanted)?.id
    }
}

// MARK: - Units

enum SyncUnitName {
    static func temperature(_ unit: TemperatureUnit) -> String {
        switch unit {
        case .celsius: return "C"
        case .fahrenheit: return "F"
        }
    }

    /// - Returns: nil for a unit the Mac doesn't know, which then keeps its own.
    static func temperatureUnit(_ name: String) -> TemperatureUnit? {
        switch name.trimmingCharacters(in: .whitespaces).uppercased() {
        case "C", "°C", "CELSIUS": return .celsius
        case "F", "°F", "FAHRENHEIT": return .fahrenheit
        default: return nil
        }
    }

    /// "km/h", "mph", "kt" or "m/s": what the Mac shows next to a wind speed.
    static func speed(_ unit: WindUnit) -> String {
        unit.symbol
    }

    static func windUnit(_ name: String) -> WindUnit? {
        switch name.trimmingCharacters(in: .whitespaces).lowercased() {
        case "km/h", "kmh", "kph": return .kmh
        case "mph": return .mph
        case "kt", "kn", "kts", "knots": return .knots
        case "m/s", "ms", "mps": return .metersPerSecond
        default: return nil
        }
    }

    static func precipitation(_ unit: PrecipitationUnit) -> String {
        unit.wireCode
    }

    static func precipitationUnit(_ name: String) -> PrecipitationUnit? {
        switch name.trimmingCharacters(in: .whitespaces).lowercased() {
        case "mm", "millimeters", "millimetres": return .mm
        case "in", "inch", "inches": return .inches
        default: return nil
        }
    }

    static func pressure(_ unit: PressureUnit) -> String {
        unit.wireCode
    }

    static func pressureUnit(_ name: String) -> PressureUnit? {
        switch name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "hpa", "mb", "mbar", "hectopascals": return .hpa
        case "inhg", "in_hg", "in hg", "in.hg": return .inHg
        case "mmhg", "mm_hg", "mm hg", "torr": return .mmHg
        default: return nil
        }
    }
}

// MARK: - Tailscale

/// Another device of the tailnet.
struct TailscalePeer: Equatable, Sendable {
    /// The MagicDNS name, such as "oppo-find-n5".
    var name: String
    /// Its 100.x.y.z address.
    var address: String
    /// "android", "macOS", "iOS", "linux"…
    var os: String
    var isOnline: Bool

    var isAndroid: Bool { os.lowercased() == "android" }
}

/// Tailscale gives each device an IPv4 address in `100.64.0.0/10` (CGNAT) and/or an IPv6 address in `fd7a:115c:a1e0::/48`.
enum TailscaleNetwork {
    /// Strips surrounding brackets and interface scopes (`%utun4`, inside or outside `[...]`).
    private static func cleanHost(_ address: String) -> String {
        var host = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if host.hasPrefix("["), let close = host.firstIndex(of: "]") {
            let after = host[host.index(after: close)...]
            if after.isEmpty || after.hasPrefix("%") {
                host = String(host[host.index(after: host.startIndex)..<close])
            }
        }
        if let scope = host.firstIndex(of: "%") {
            host = String(host[..<scope])
        }
        return host
    }

    /// - Returns: the four bytes of a dotted IPv4 address (including `::ffff:a.b.c.d`, rejecting leading zeros). Nil for anything else.
    static func ipv4Bytes(_ address: String) -> [UInt8]? {
        var host = cleanHost(address)
        if host.lowercased().hasPrefix("::ffff:") {
            host = String(host.dropFirst(7))
        }
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var bytes: [UInt8] = []
        for part in parts {
            guard !part.isEmpty, part.count <= 3,
                  !(part.count > 1 && part.first == "0"),
                  part.allSatisfy(\.isASCII), part.allSatisfy(\.isNumber),
                  let byte = UInt8(part) else { return nil }
            bytes.append(byte)
        }
        return bytes
    }

    /// - Returns: the 16 bytes of a valid IPv6 address, or nil if not a valid IPv6 literal.
    static func ipv6Bytes(_ address: String) -> [UInt8]? {
        let host = cleanHost(address)
        guard host.contains(":") else { return nil }
        var addr = in6_addr()
        let result = host.withCString { cstr in
            inet_pton(AF_INET6, cstr, &addr)
        }
        guard result == 1 else { return nil }
        return withUnsafeBytes(of: &addr) { Array($0) }
    }

    /// 100.64.0.0/10 is 100.64.0.0 to 100.127.255.255 (Tailscale IPv4 CGNAT).
    static func isTailscaleAddress(_ address: String) -> Bool {
        guard let bytes = ipv4Bytes(address) else { return false }
        return bytes[0] == 100 && bytes[1] & 0b1100_0000 == 0b0100_0000
    }

    /// True iff `address` is a valid Tailscale IPv6 address in `fd7a:115c:a1e0::/48` (or IPv4-mapped `::ffff:100.64.0.0/10`).
    static func isTailscaleIPv6(_ address: String) -> Bool {
        guard let v6 = ipv6Bytes(address), v6.count == 16 else { return false }
        let isMappedV4 = v6[0..<10].allSatisfy { $0 == 0 } && v6[10] == 0xFF && v6[11] == 0xFF
        if isMappedV4 {
            return v6[12] == 100 && v6[13] & 0b1100_0000 == 0b0100_0000
        }
        return v6[0] == 0xFD && v6[1] == 0x7A && v6[2] == 0x11
            && v6[3] == 0x5C && v6[4] == 0xA1 && v6[5] == 0xE0
    }

    /// True iff `address` is a valid Tailscale IPv4 (`100.64.0.0/10`) or Tailscale IPv6 (`fd7a:115c:a1e0::/48`) address.
    static func isTailscaleIP(_ address: String) -> Bool {
        isTailscaleAddress(address) || isTailscaleIPv6(address)
    }

    /// The IPv4 address of this device on the tailnet, among those of its network interfaces.
    static func tailscaleAddress(among addresses: [String]) -> String? {
        addresses.first(where: isTailscaleAddress)
    }

    /// Prefers Tailscale IPv4 (`100.64.0.0/10`), falling back to Tailscale IPv6 (`fd7a:115c:a1e0::/48`).
    static func tailscaleIP(among addresses: [String]) -> String? {
        tailscaleAddress(among: addresses) ?? addresses.first(where: isTailscaleIPv6)
    }

    /// The IPv4 addresses of the network interfaces that are up.
    static func interfaceAddresses() -> [String] {
        interfaceAddresses(family: AF_INET)
    }

    /// The IPv6 addresses of the network interfaces that are up.
    static func interfaceAddressesIPv6() -> [String] {
        interfaceAddresses(family: AF_INET6)
    }

    private static func interfaceAddresses(family: Int32) -> [String] {
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0, let first else { return [] }
        defer { freeifaddrs(first) }

        var addresses: [String] = []
        for interface in sequence(first: first, next: { $0.pointee.ifa_next }) {
            guard
                let address = interface.pointee.ifa_addr,
                Int32(address.pointee.sa_family) == family,
                Int32(interface.pointee.ifa_flags) & IFF_UP != 0
            else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            let failed = getnameinfo(
                address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST
            )
            if failed == 0 { addresses.append(cleanHost(String(cString: host))) }
        }
        return addresses
    }

    /// Nil when Tailscale IPv4 is not connected.
    static func localAddress() -> String? {
        tailscaleAddress(among: interfaceAddresses())
    }

    /// Returns this Mac's active Tailscale IPv4 (`100.64.0.0/10`) or IPv6 (`fd7a:115c:a1e0::/48`) address, or nil if Tailscale is down.
    static func localTailscaleIP() -> String? {
        localAddress() ?? interfaceAddressesIPv6().first(where: isTailscaleIPv6)
    }

    /// Reads the answer of `tailscale status --json`.
    ///
    /// - Returns: the other devices of the tailnet that have an IPv4 address, phones first, then by name.
    static func peers(fromStatusJSON data: Data) -> [TailscalePeer] {
        struct Status: Decodable {
            struct Node: Decodable {
                var HostName: String?
                var DNSName: String?
                var OS: String?
                var Online: Bool?
                var TailscaleIPs: [String]?
            }
            var Peer: [String: Node]?
        }
        guard let status = try? JSONDecoder().decode(Status.self, from: data) else { return [] }
        let peers: [TailscalePeer] = (status.Peer ?? [:]).values.compactMap { node in
            guard let address = tailscaleIP(among: node.TailscaleIPs ?? []) else { return nil }
            // Android phones all call themselves "localhost": the MagicDNS name is the one that tells them apart.
            let label = node.DNSName?.split(separator: ".").first.map(String.init) ?? ""
            let name = label.isEmpty ? (node.HostName ?? address) : label
            return TailscalePeer(name: name, address: address, os: node.OS ?? "", isOnline: node.Online ?? false)
        }
        return peers.sorted {
            if $0.isAndroid != $1.isAndroid { return $0.isAndroid }
            return $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending
        }
    }
}
