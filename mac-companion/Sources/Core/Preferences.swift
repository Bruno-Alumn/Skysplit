// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// What is remembered between launches.
struct Preferences {
    private enum Key {
        static let cities = "cities"
        static let selectedCityID = "selectedCityID"
        static let followsLocation = "followsLocation"
        static let locatedCity = "locatedCity"
        static let temperatureUnit = "temperatureUnit"
        static let windUnit = "windUnit"
        static let precipitationUnit = "precipitationUnit"
        static let pressureUnit = "pressureUnit"
        static let clockFormat = "clockFormat"
        static let disabledModelIDs = "disabledModelIDs"
        static let metric = "metric"
        static let stepHours = "stepHours"
        static let tab = "tab"
        static let menuBarStyle = "menuBarStyle"
        static let showMenuBarSymbol = "showMenuBarSymbol"
        static let weightConsensusByAccuracy = "weightConsensusByAccuracy"
        static let showAirQuality = "showAirQuality"
        static let aqiScale = "aqiScale"
        static let outdoorPreset = "outdoorPreset"
        static let customOutdoorThresholds = "customOutdoorThresholds"
        static let radarCityPins = "radarCityPins"
        static let divergenceAlertsEnabled = "divergenceAlertsEnabled"
        static let divergenceStrictMode = "divergenceStrictMode"
        static let rainStartingAlertsEnabled = "rainStartingAlertsEnabled"
        static let severeWeatherAlertsEnabled = "severeWeatherAlertsEnabled"
        static let alertRainThresholdMm = "alertRainThresholdMm"
        static let alertTempSpreadC = "alertTempSpreadC"
        static let quietHoursEnabled = "quietHoursEnabled"
        static let quietHoursStartHour = "quietHoursStartHour"
        static let quietHoursEndHour = "quietHoursEndHour"
        static let lastAlertFingerprint = "lastAlertFingerprint"
        static let lastAlertAt = "lastAlertAt"
        static let alertCooldowns = "alertCooldowns"
        static let alertCooldownEntries = "alertCooldownEntries"
        static let lastUpdateCheck = "lastUpdateCheck"
        static let latestRelease = "latestRelease"
        static let syncEnabled = "syncEnabled"
        static let syncAPIKeys = "syncAPIKeys"
        static let syncRecord = "syncRecord"
        static let syncManualPeers = "syncManualPeers"
        static let syncLastSynced = "syncLastSynced"
    }

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    /// Favorite cities, in the order they were added (corrupt/invalid entries are salvaged cleanly on read).
    var cities: [City] {
        get {
            guard let rawData = defaults.data(forKey: Key.cities) else { return [] }
            let data = NetworkSecurity.stripUTF8BOM(rawData)
            guard let decoded = try? JSONDecoder().decode(LossyArray<City>.self, from: data) else { return [] }
            let clean = Array(City.deduplicatedSavedCities(decoded.elements).prefix(SyncBundle.maxCities))
            return clean
        }
        nonmutating set {
            let clean = Array(City.deduplicatedSavedCities(newValue).prefix(SyncBundle.maxCities))
            defaults.set(try? JSONEncoder().encode(clean), forKey: Key.cities)
        }
    }

    var selectedCityID: Int? {
        get { defaults.object(forKey: Key.selectedCityID) as? Int }
        nonmutating set { defaults.set(newValue, forKey: Key.selectedCityID) }
    }

    /// Whether the place shown is where the Mac is. Nil until the user was asked.
    var followsLocation: Bool? {
        get { defaults.object(forKey: Key.followsLocation) as? Bool }
        nonmutating set { defaults.set(newValue, forKey: Key.followsLocation) }
    }

    /// Where the Mac was last found, to have something to show right away.
    var locatedCity: City? {
        get {
            guard let city = defaults.data(forKey: Key.locatedCity).flatMap({ try? JSONDecoder().decode(City.self, from: $0) }),
                  city.hasValidCoordinates,
                  !city.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return city
        }
        nonmutating set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: Key.locatedCity) }
    }

    /// Follows the region of the Mac until the user picks one.
    var temperatureUnit: TemperatureUnit {
        get {
            defaults.string(forKey: Key.temperatureUnit).flatMap(TemperatureUnit.init(rawValue:))
                ?? (Self.usesImperialUnits ? .fahrenheit : .celsius)
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.temperatureUnit) }
    }

    var windUnit: WindUnit {
        get {
            defaults.string(forKey: Key.windUnit).flatMap(WindUnit.init(rawValue:))
                ?? (Self.usesMiles ? .mph : .kmh)
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.windUnit) }
    }

    var precipitationUnit: PrecipitationUnit {
        get {
            defaults.string(forKey: Key.precipitationUnit).flatMap(PrecipitationUnit.init(rawValue:))
                ?? (Self.usesImperialUnits ? .inches : .mm)
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.precipitationUnit) }
    }

    var pressureUnit: PressureUnit {
        get {
            defaults.string(forKey: Key.pressureUnit).flatMap(PressureUnit.init(rawValue:))
                ?? (Self.usesImperialUnits ? .inHg : .hpa)
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.pressureUnit) }
    }

    var clockFormat: ClockFormat {
        get {
            defaults.string(forKey: Key.clockFormat).flatMap(ClockFormat.init(rawValue:))
                ?? .system
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.clockFormat) }
    }

    /// Storing the models that are off means a model added later is on by default.
    var disabledModelIDs: Set<String> {
        get { Set(defaults.stringArray(forKey: Key.disabledModelIDs) ?? []) }
        nonmutating set { defaults.set(newValue.sorted(), forKey: Key.disabledModelIDs) }
    }

    var metric: Metric {
        get { defaults.string(forKey: Key.metric).flatMap(Metric.init(rawValue:)) ?? .temperature }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.metric) }
    }

    /// 1 or 3.
    var stepHours: Int {
        get { defaults.integer(forKey: Key.stepHours) == 3 ? 3 : 1 }
        nonmutating set { defaults.set(newValue, forKey: Key.stepHours) }
    }

    var tab: PopoverTab {
        get { defaults.string(forKey: Key.tab).flatMap(PopoverTab.init(rawValue:)) ?? .models }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.tab) }
    }

    /// How much text the menu-bar item shows. Defaults to `.detailed` so upgrades from 2.0.0 stay unchanged.
    var menuBarStyle: MenuBarStyle {
        get { defaults.string(forKey: Key.menuBarStyle).flatMap(MenuBarStyle.init(rawValue:)) ?? .detailed }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.menuBarStyle) }
    }

    /// Whether the weather SF Symbol appears in the menu bar. On by default.
    var showMenuBarSymbol: Bool {
        get { defaults.object(forKey: Key.showMenuBarSymbol) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Key.showMenuBarSymbol) }
    }

    /// Optional toggle weighting multi-model consensus by 30-day verified local accuracy.
    var weightConsensusByAccuracy: Bool {
        get { defaults.object(forKey: Key.weightConsensusByAccuracy) as? Bool ?? false }
        nonmutating set { defaults.set(newValue, forKey: Key.weightConsensusByAccuracy) }
    }

    /// Optional on-demand Open-Meteo Air Quality & Pollen panel inside Atmosphere & Solar.
    var showAirQuality: Bool {
        get { defaults.object(forKey: Key.showAirQuality) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Key.showAirQuality) }
    }

    /// Preferred Air Quality Index scale (defaults to US AQI in US locale, European AQI elsewhere).
    var aqiScale: AQIScale {
        get {
            defaults.string(forKey: Key.aqiScale).flatMap(AQIScale.fromWireCode)
                ?? (Self.usesImperialUnits ? .us : .european)
        }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.aqiScale) }
    }

    /// Selected outdoor-window preset (synced via Tailscale Sync).
    var outdoorPreset: OutdoorPreset {
        get { OutdoorPreset.fromWireId(defaults.string(forKey: Key.outdoorPreset)) }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Key.outdoorPreset) }
    }

    /// Custom outdoor-window thresholds (synced via Tailscale Sync, with per-field salvage on partial corruption).
    var customOutdoorThresholds: CustomOutdoorThresholds {
        get {
            guard let rawData = defaults.data(forKey: Key.customOutdoorThresholds) else {
                return CustomOutdoorThresholds()
            }
            let data = NetworkSecurity.stripUTF8BOM(rawData)
            if let decoded = try? JSONDecoder().decode(CustomOutdoorThresholds.self, from: data) {
                return decoded.normalized()
            }
            guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
                return CustomOutdoorThresholds()
            }
            func number(_ key: String, fallback: Double) -> Double {
                // Use CFBooleanGetTypeID() because in Swift/Foundation `NSNumber(value: 0) is Bool` is true!
                if let n = obj[key] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() {
                    let v = n.doubleValue
                    if v.isFinite { return v }
                }
                return fallback
            }
            let mode = (obj["daylightMode"] as? String).map(OutdoorDaylightMode.fromWireCode) ?? .daylight
            return CustomOutdoorThresholds(
                maxWindKmh: number("maxWindKmh", fallback: CustomOutdoorThresholds.defaultMaxWindKmh),
                maxCloudPct: number("maxCloudPct", fallback: CustomOutdoorThresholds.defaultMaxCloudPct),
                minTempC: number("minTempC", fallback: CustomOutdoorThresholds.defaultMinTempC),
                maxTempC: number("maxTempC", fallback: CustomOutdoorThresholds.defaultMaxTempC),
                daylightMode: mode
            ).normalized()
        }
        nonmutating set {
            defaults.set(try? JSONEncoder().encode(newValue.normalized()), forKey: Key.customOutdoorThresholds)
        }
    }

    /// Whether saved-city temperature pins appear on the Radar map.
    var radarCityPins: Bool {
        get { defaults.object(forKey: Key.radarCityPins) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Key.radarCityPins) }
    }

    var alertSettings: AlertSettings {
        get {
            let rawRain = (defaults.object(forKey: Key.alertRainThresholdMm) as? Double) ?? 3.0
            let safeRain = rawRain.isFinite ? min(max(rawRain, 0.5), 25.0) : 3.0
            let rawSpread = (defaults.object(forKey: Key.alertTempSpreadC) as? Double) ?? 5.0
            let safeSpread = rawSpread.isFinite ? min(max(rawSpread, 1.5), 15.0) : 5.0
            let rawStart = (defaults.object(forKey: Key.quietHoursStartHour) as? Int) ?? 22
            let rawEnd = (defaults.object(forKey: Key.quietHoursEndHour) as? Int) ?? 7
            return AlertSettings(
                divergenceAlertsEnabled: defaults.object(forKey: Key.divergenceAlertsEnabled) as? Bool ?? false,
                divergenceStrictMode: defaults.object(forKey: Key.divergenceStrictMode) as? Bool ?? false,
                rainStartingAlertsEnabled: defaults.object(forKey: Key.rainStartingAlertsEnabled) as? Bool ?? true,
                severeWeatherAlertsEnabled: defaults.object(forKey: Key.severeWeatherAlertsEnabled) as? Bool ?? true,
                rainThresholdMm: safeRain,
                tempSpreadThresholdC: safeSpread,
                quietHoursEnabled: defaults.object(forKey: Key.quietHoursEnabled) as? Bool ?? true,
                quietHoursStartHour: ((rawStart % 24) + 24) % 24,
                quietHoursEndHour: ((rawEnd % 24) + 24) % 24
            )
        }
        nonmutating set {
            let safeRain = newValue.rainThresholdMm.isFinite ? min(max(newValue.rainThresholdMm, 0.5), 25.0) : 3.0
            let safeSpread = newValue.tempSpreadThresholdC.isFinite ? min(max(newValue.tempSpreadThresholdC, 1.5), 15.0) : 5.0
            defaults.set(newValue.divergenceAlertsEnabled, forKey: Key.divergenceAlertsEnabled)
            defaults.set(newValue.divergenceStrictMode, forKey: Key.divergenceStrictMode)
            defaults.set(newValue.rainStartingAlertsEnabled, forKey: Key.rainStartingAlertsEnabled)
            defaults.set(newValue.severeWeatherAlertsEnabled, forKey: Key.severeWeatherAlertsEnabled)
            defaults.set(safeRain, forKey: Key.alertRainThresholdMm)
            defaults.set(safeSpread, forKey: Key.alertTempSpreadC)
            defaults.set(newValue.quietHoursEnabled, forKey: Key.quietHoursEnabled)
            defaults.set(((newValue.quietHoursStartHour % 24) + 24) % 24, forKey: Key.quietHoursStartHour)
            defaults.set(((newValue.quietHoursEndHour % 24) + 24) % 24, forKey: Key.quietHoursEndHour)
        }
    }

    var lastAlertFingerprint: String? {
        get { defaults.string(forKey: Key.lastAlertFingerprint) }
        nonmutating set { defaults.set(newValue, forKey: Key.lastAlertFingerprint) }
    }

    var lastAlertAt: Date? {
        get {
            guard let raw = defaults.object(forKey: Key.lastAlertAt) as? Double, raw.isFinite, raw > 0 else {
                return nil
            }
            return Date(timeIntervalSince1970: raw)
        }
        nonmutating set {
            if let date = newValue, date.timeIntervalSince1970.isFinite, date.timeIntervalSince1970 > 0 {
                defaults.set(date.timeIntervalSince1970, forKey: Key.lastAlertAt)
            } else {
                defaults.removeObject(forKey: Key.lastAlertAt)
            }
        }
    }

    /// Bounded per-key alert cooldown timestamps surviving restarts and city switches (pruned on read and write).
    var alertCooldowns: [String: Date] {
        get {
            var map: [String: Date] = [:]
            for (key, raw) in (defaults.dictionary(forKey: Key.alertCooldowns) as? [String: Double]) ?? [:] {
                guard !key.isEmpty, raw.isFinite, raw > 0 else { continue }
                map[key] = Date(timeIntervalSince1970: raw)
            }
            if map.isEmpty, let legacyKey = lastAlertFingerprint, let legacyAt = lastAlertAt {
                map[legacyKey] = legacyAt
            }
            return AlertEngine.prunedCooldowns(map, now: Date())
        }
        nonmutating set {
            let pruned = AlertEngine.prunedCooldowns(newValue, now: Date())
            defaults.set(pruned.mapValues(\.timeIntervalSince1970), forKey: Key.alertCooldowns)
        }
    }

    /// Bounded, severity-aware cooldown records surviving restarts and city switches (salvages valid entries on partial corruption).
    var alertCooldownEntries: [String: AlertCooldownEntry] {
        get {
            let now = Date()
            if let rawData = defaults.data(forKey: Key.alertCooldownEntries) {
                let data = NetworkSecurity.stripUTF8BOM(rawData)
                if let decoded = try? JSONDecoder().decode([String: AlertCooldownEntry].self, from: data) {
                    return AlertEngine.prunedCooldownEntries(decoded, now: now)
                }
                if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                    var salvaged: [String: AlertCooldownEntry] = [:]
                    let decoder = JSONDecoder()
                    for (key, value) in obj {
                        guard !key.isEmpty,
                              JSONSerialization.isValidJSONObject(value),
                              let entryData = try? JSONSerialization.data(withJSONObject: value),
                              let entry = try? decoder.decode(AlertCooldownEntry.self, from: entryData) else {
                            continue
                        }
                        salvaged[key] = entry
                    }
                    if !salvaged.isEmpty {
                        return AlertEngine.prunedCooldownEntries(salvaged, now: now)
                    }
                }
            }
            // Seamless migration from legacy timestamp-only cooldowns.
            var migrated: [String: AlertCooldownEntry] = [:]
            for (key, sentAt) in alertCooldowns {
                let rank: Int = {
                    guard key.hasPrefix("severe|"), let last = key.split(separator: "|").last, let r = Int(last) else {
                        return 0
                    }
                    return max(r, 0)
                }()
                let normalizedKey: String = {
                    guard key.hasPrefix("severe|") else { return key }
                    let parts = key.split(separator: "|")
                    if parts.count >= 4, Int(parts.last!) != nil {
                        return parts.dropLast().joined(separator: "|")
                    }
                    return key
                }()
                let entry = AlertCooldownEntry(sentAt: sentAt, severityRank: rank, fingerprint: key)
                if let existing = migrated[normalizedKey] {
                    if entry.severityRank > existing.severityRank
                        || (entry.severityRank == existing.severityRank && entry.sentAt > existing.sentAt) {
                        migrated[normalizedKey] = entry
                    }
                } else {
                    migrated[normalizedKey] = entry
                }
            }
            return AlertEngine.prunedCooldownEntries(migrated, now: now)
        }
        nonmutating set {
            let pruned = AlertEngine.prunedCooldownEntries(newValue, now: Date())
            defaults.set(try? JSONEncoder().encode(pruned), forKey: Key.alertCooldownEntries)
        }
    }

    /// When GitHub was last asked for a newer version, whatever the answer was.
    var lastUpdateCheck: Date? {
        get {
            guard let raw = defaults.object(forKey: Key.lastUpdateCheck) as? Double, raw.isFinite, raw > 0 else {
                return nil
            }
            return Date(timeIntervalSince1970: raw)
        }
        nonmutating set {
            if let date = newValue, date.timeIntervalSince1970.isFinite, date.timeIntervalSince1970 > 0 {
                defaults.set(date.timeIntervalSince1970, forKey: Key.lastUpdateCheck)
            } else {
                defaults.removeObject(forKey: Key.lastUpdateCheck)
            }
        }
    }

    /// What GitHub answered, so that a newer version is still offered after the app is opened again.
    var latestRelease: AppRelease? {
        get {
            defaults.data(forKey: Key.latestRelease).flatMap { try? JSONDecoder().decode(AppRelease.self, from: $0) }
        }
        nonmutating set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: Key.latestRelease) }
    }

    // MARK: - Tailscale Sync

    /// On by default so tailnet devices discover and sync automatically without setup.
    var isSyncEnabled: Bool {
        get { defaults.object(forKey: Key.syncEnabled) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Key.syncEnabled) }
    }

    /// Whether private API keys travel too. On until the user turns it off.
    var syncsAPIKeys: Bool {
        get { defaults.object(forKey: Key.syncAPIKeys) as? Bool ?? true }
        nonmutating set { defaults.set(newValue, forKey: Key.syncAPIKeys) }
    }

    /// What was last sent or merged. The passphrase and the API keys are not in it: they are in a file
    /// of their own that only the user can read.
    var syncRecord: SyncRecord {
        get {
            defaults.data(forKey: Key.syncRecord).flatMap { try? JSONDecoder().decode(SyncRecord.self, from: $0) }
                ?? SyncRecord()
        }
        nonmutating set { defaults.set(try? JSONEncoder().encode(newValue), forKey: Key.syncRecord) }
    }

    /// Names and addresses of devices the user added by hand (normalized, deduplicated, bounded).
    var syncManualPeers: [String] {
        get {
            let raw = defaults.stringArray(forKey: Key.syncManualPeers) ?? []
            var seen: Set<String> = []
            var clean: [String] = []
            for entry in raw {
                let norm = SyncPeerList.normalized(entry)
                guard !norm.isEmpty, seen.insert(norm).inserted else { continue }
                clean.append(norm)
                if clean.count >= SyncPeerList.maxManualPeers { break }
            }
            return clean
        }
        nonmutating set {
            var seen: Set<String> = []
            var clean: [String] = []
            for entry in newValue {
                let norm = SyncPeerList.normalized(entry)
                guard !norm.isEmpty, seen.insert(norm).inserted else { continue }
                clean.append(norm)
                if clean.count >= SyncPeerList.maxManualPeers { break }
            }
            defaults.set(clean, forKey: Key.syncManualPeers)
        }
    }

    static let maxSyncLastSyncedEntries = 64
    static let syncLastSyncedMaxAge: TimeInterval = 90 * 24 * 3600

    /// Prunes expired (> 90d), corrupt, or far-future (> now + 15m) peer sync timestamps and caps to `maxEntries`.
    static func prunedSyncLastSynced(
        _ map: [String: Date],
        now: Date = Date(),
        maxAge: TimeInterval = syncLastSyncedMaxAge,
        maxEntries: Int = maxSyncLastSyncedEntries
    ) -> [String: Date] {
        let skewTolerance = Double(SyncReplayGuard.maxClockSkew) / 1000.0
        let valid = map.filter { key, date in
            let ts = date.timeIntervalSince1970
            guard !key.isEmpty, ts.isFinite, ts > 0 else { return false }
            let age = now.timeIntervalSince(date)
            return age >= -skewTolerance && age < maxAge
        }
        guard valid.count > maxEntries else { return valid }
        let kept = valid.sorted { $0.value > $1.value }.prefix(maxEntries)
        return Dictionary(uniqueKeysWithValues: kept.map { ($0.key, $0.value) })
    }

    /// When each peer was last synced with, by the id of the peer (age-pruned & bounded on read and write).
    var syncLastSynced: [String: Date] {
        get {
            var result: [String: Date] = [:]
            for (key, value) in (defaults.dictionary(forKey: Key.syncLastSynced) as? [String: Double]) ?? [:] {
                guard !key.isEmpty, value.isFinite, value > 0 else { continue }
                result[key] = Date(timeIntervalSince1970: value)
            }
            return Self.prunedSyncLastSynced(result, now: Date())
        }
        nonmutating set {
            let pruned = Self.prunedSyncLastSynced(newValue, now: Date())
            var encoded: [String: Double] = [:]
            for (key, date) in pruned {
                encoded[key] = date.timeIntervalSince1970
            }
            defaults.set(encoded, forKey: Key.syncLastSynced)
        }
    }

    /// What the Mac says about the units it has no setting for.
    static var syncUnitDefaults: SyncUnitDefaults {
        SyncUnitDefaults(
            precipitation: usesImperialUnits ? "in" : "mm",
            clock24h: TimeLabels.prefers24Hours(.current)
        )
    }

    private static var usesImperialUnits: Bool {
        Locale.current.measurementSystem == .us
    }

    /// The United Kingdom has °C, but miles.
    private static var usesMiles: Bool {
        usesImperialUnits || Locale.current.measurementSystem == .uk
    }
}

/// Defaults that are forgotten when the process ends, and never reach the disk.
/// For tests and snapshots, which must leave the real preferences alone.
final class MemoryDefaults: UserDefaults {
    private var values: [String: Any] = [:]

    override func object(forKey defaultName: String) -> Any? {
        values[defaultName]
    }

    override func set(_ value: Any?, forKey defaultName: String) {
        values[defaultName] = value
    }

    override func removeObject(forKey defaultName: String) {
        values[defaultName] = nil
    }
}
