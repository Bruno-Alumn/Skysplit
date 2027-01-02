// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

// MARK: - What the Mac has

/// The settings of the Mac that travel.
struct SyncLocalSettings: Equatable, Sendable {
    var cities: [City]
    var disabledModelIDs: Set<String>
    var temperatureUnit: TemperatureUnit
    var windUnit: WindUnit
    var precipitationUnit: PrecipitationUnit? = nil
    var pressureUnit: PressureUnit? = nil
    var clockFormat: ClockFormat? = nil
    var alertSettings: AlertSettings? = nil
    var weightConsensusByAccuracy: Bool? = nil
    var showAirQuality: Bool? = nil
    var aqiScale: AQIScale? = nil
    var outdoorPreset: OutdoorPreset? = nil
    var customOutdoorThresholds: CustomOutdoorThresholds? = nil
    var radarCityPins: Bool? = nil
}

/// What the Mac says about units it has no setting for, until a phone says otherwise.
struct SyncUnitDefaults: Equatable, Sendable {
    var precipitation = "mm"
    var clock24h = true
}

/// What is remembered of the last sync. It never holds API keys: those are in `FileSecretStore`.
struct SyncRecord: Codable, Equatable, Sendable {
    /// The bundle as it was last sent or merged, without its API keys.
    var bundle = SyncBundle()
    /// When the API keys were last changed, on whichever device.
    var apiKeysUpdatedAt: Int64 = 0
    /// What the settings of the Mac were when each section was written. A section is only stamped again when
    /// they are no longer the same, so receiving a section never counts as a change made here.
    var cityFingerprint: String?
    var modelFingerprint: String?
    var unitFingerprint: String?
    var preferencesFingerprint: String?
}

// MARK: - Reconciling

/// Turns the settings of the Mac into a bundle, and a merged bundle back into settings.
enum SyncReconciler {
    /// Cities closer than this, in degrees, are the same place: two geocoders never agree to the meter.
    static let sameCityTolerance = 0.01
    /// The source of a city that was added on the Mac. On Android, it stands for whichever source is preferred
    /// there for that place.
    static let defaultForecastSource = "openmeteo"

    // MARK: Outgoing

    /// The bundle to send. Sections whose settings changed on the Mac since they were written are stamped `now`.
    ///
    /// What the Mac had before its first sync is stamped 0: whatever another device says is more recent, and a
    /// Mac that joins never replaces what phones already share.
    ///
    /// - Parameter apiKeys: nil when API keys are not synced, and then the bundle has none.
    static func outgoing(
        record: inout SyncRecord,
        local: SyncLocalSettings,
        apiKeys: [String: String]?,
        defaults: SyncUnitDefaults = SyncUnitDefaults(),
        now: Int64
    ) -> SyncBundle {
        var bundle = record.bundle.withoutAPIKeys().withoutAccuracy()

        let cityFingerprint = fingerprint(of: local.cities)
        if let section = bundle.cities {
            if record.cityFingerprint != cityFingerprint {
                bundle.cities = SyncCities(
                    updatedAt: stamp(now, after: section.updatedAt),
                    items: wireCities(local.cities, previous: section.items)
                )
            }
        } else {
            bundle.cities = SyncCities(updatedAt: 0, items: wireCities(local.cities, previous: []))
        }
        record.cityFingerprint = cityFingerprint

        let modelFingerprint = fingerprint(of: local.disabledModelIDs)
        if let section = bundle.compareModels {
            if record.modelFingerprint != modelFingerprint {
                bundle.compareModels = SyncCompareModels(
                    updatedAt: stamp(now, after: section.updatedAt),
                    selectedIds: selectedIDs(disabled: local.disabledModelIDs, previous: section.selectedIds)
                )
            }
        } else {
            bundle.compareModels = SyncCompareModels(
                updatedAt: 0, selectedIds: selectedIDs(disabled: local.disabledModelIDs, previous: [])
            )
        }
        record.modelFingerprint = modelFingerprint

        let unitFingerprint = fingerprint(
            of: local.temperatureUnit,
            local.windUnit,
            precipitation: local.precipitationUnit,
            pressure: local.pressureUnit,
            clockFormat: local.clockFormat
        )
        if let section = bundle.units {
            if record.unitFingerprint != unitFingerprint {
                bundle.units = SyncUnits(
                    updatedAt: stamp(now, after: section.updatedAt),
                    temperature: SyncUnitName.temperature(local.temperatureUnit),
                    speed: SyncUnitName.speed(local.windUnit),
                    precipitation: local.precipitationUnit.map(SyncUnitName.precipitation) ?? section.precipitation ?? defaults.precipitation,
                    clock24h: local.clockFormat?.resolved24Hours() ?? section.clock24h ?? defaults.clock24h,
                    pressure: local.pressureUnit.map(SyncUnitName.pressure) ?? section.pressure
                )
            }
        } else {
            bundle.units = SyncUnits(
                updatedAt: 0,
                temperature: SyncUnitName.temperature(local.temperatureUnit),
                speed: SyncUnitName.speed(local.windUnit),
                precipitation: local.precipitationUnit.map(SyncUnitName.precipitation) ?? defaults.precipitation,
                clock24h: local.clockFormat?.resolved24Hours() ?? defaults.clock24h,
                pressure: local.pressureUnit.map(SyncUnitName.pressure)
            )
        }
        record.unitFingerprint = unitFingerprint

        if let alerts = local.alertSettings, let weightByAcc = local.weightConsensusByAccuracy {
            let prefsFp = fingerprint(
                of: alerts,
                weightByAccuracy: weightByAcc,
                showAirQuality: local.showAirQuality,
                aqiScale: local.aqiScale,
                outdoorPreset: local.outdoorPreset,
                customOutdoorThresholds: local.customOutdoorThresholds,
                radarCityPins: local.radarCityPins
            )
            let custom = local.customOutdoorThresholds?.normalized()
            if let section = bundle.preferences {
                if record.preferencesFingerprint != prefsFp {
                    bundle.preferences = SyncPreferences(
                        updatedAt: stamp(now, after: section.updatedAt),
                        outdoorPreset: local.outdoorPreset?.rawValue ?? section.outdoorPreset,
                        radarWindOverlay: section.radarWindOverlay,
                        radarSpeed: section.radarSpeed,
                        divergenceAlerts: alerts.divergenceAlertsEnabled,
                        divergenceStrict: alerts.divergenceStrictMode,
                        rainStartingAlerts: alerts.rainStartingAlertsEnabled,
                        alertRainThresholdMm: alerts.rainThresholdMm,
                        alertTempSpreadC: alerts.tempSpreadThresholdC,
                        quietHoursEnabled: alerts.quietHoursEnabled,
                        quietHoursStartHour: alerts.quietHoursStartHour,
                        quietHoursEndHour: alerts.quietHoursEndHour,
                        weightConsensusByAccuracy: weightByAcc,
                        showAirQuality: local.showAirQuality ?? section.showAirQuality,
                        aqiScale: local.aqiScale?.rawValue ?? section.aqiScale,
                        severeWeatherAlerts: alerts.severeWeatherAlertsEnabled,
                        customOutdoorMaxWindKmh: custom?.maxWindKmh ?? section.customOutdoorMaxWindKmh,
                        customOutdoorMaxCloudPct: custom?.maxCloudPct ?? section.customOutdoorMaxCloudPct,
                        customOutdoorMinTempC: custom?.minTempC ?? section.customOutdoorMinTempC,
                        customOutdoorMaxTempC: custom?.maxTempC ?? section.customOutdoorMaxTempC,
                        customOutdoorDaylightMode: custom?.daylightMode.rawValue ?? section.customOutdoorDaylightMode,
                        radarCityPins: local.radarCityPins ?? section.radarCityPins
                    )
                }
            } else {
                bundle.preferences = SyncPreferences(
                    updatedAt: 0,
                    outdoorPreset: local.outdoorPreset?.rawValue ?? "GENERAL",
                    radarWindOverlay: false,
                    radarSpeed: 1,
                    divergenceAlerts: alerts.divergenceAlertsEnabled,
                    divergenceStrict: alerts.divergenceStrictMode,
                    rainStartingAlerts: alerts.rainStartingAlertsEnabled,
                    alertRainThresholdMm: alerts.rainThresholdMm,
                    alertTempSpreadC: alerts.tempSpreadThresholdC,
                    quietHoursEnabled: alerts.quietHoursEnabled,
                    quietHoursStartHour: alerts.quietHoursStartHour,
                    quietHoursEndHour: alerts.quietHoursEndHour,
                    weightConsensusByAccuracy: weightByAcc,
                    showAirQuality: local.showAirQuality,
                    aqiScale: local.aqiScale?.rawValue,
                    severeWeatherAlerts: alerts.severeWeatherAlertsEnabled,
                    customOutdoorMaxWindKmh: custom?.maxWindKmh,
                    customOutdoorMaxCloudPct: custom?.maxCloudPct,
                    customOutdoorMinTempC: custom?.minTempC,
                    customOutdoorMaxTempC: custom?.maxTempC,
                    customOutdoorDaylightMode: custom?.daylightMode.rawValue,
                    radarCityPins: local.radarCityPins
                )
            }
            record.preferencesFingerprint = prefsFp
        }

        record.bundle = bundle.withoutAccuracy()
        if let apiKeys {
            bundle.apiKeys = SyncAPIKeys(updatedAt: record.apiKeysUpdatedAt, keys: apiKeys)
        }
        return bundle
    }

    /// A change made here is always more recent than what it replaces, even if a clock is wrong somewhere.
    /// Overflow-safe when `previous == Int64.max`.
    static func stamp(_ now: Int64, after previous: Int64) -> Int64 {
        let next = previous < Int64.max ? previous + 1 : Int64.max
        return max(now, next)
    }

    /// Self-heals any locally stored section timestamps that were poisoned far into the future (`> now + 15 min`)
    /// by a prior system clock jump so peers never reject future edits as clock skew.
    @discardableResult
    static func healPoisonedTimestamps(in record: inout SyncRecord, now: Int64) -> Bool {
        let safeNow = max(now, 0)
        let maxAllowed = safeNow <= Int64.max - SyncReplayGuard.maxClockSkew
            ? safeNow + SyncReplayGuard.maxClockSkew
            : Int64.max
        var changed = false
        if var c = record.bundle.cities, c.updatedAt > maxAllowed {
            c.updatedAt = safeNow
            record.bundle.cities = c
            changed = true
        }
        if var m = record.bundle.compareModels, m.updatedAt > maxAllowed {
            m.updatedAt = safeNow
            record.bundle.compareModels = m
            changed = true
        }
        if var u = record.bundle.units, u.updatedAt > maxAllowed {
            u.updatedAt = safeNow
            record.bundle.units = u
            changed = true
        }
        if var p = record.bundle.preferences, p.updatedAt > maxAllowed {
            p.updatedAt = safeNow
            record.bundle.preferences = p
            changed = true
        }
        if record.apiKeysUpdatedAt > maxAllowed {
            record.apiKeysUpdatedAt = safeNow
            changed = true
        }
        return changed
    }

    // MARK: Incoming

    struct Outcome: Equatable {
        /// The settings the Mac must now have.
        var settings: SyncLocalSettings
        /// The API keys to keep. Nil when those the Mac has are still the most recent.
        var apiKeys: [String: String]?
    }

    /// Takes in a bundle that was merged with the one of another device.
    ///
    /// - Parameters:
    ///   - merged: without API keys when those are not synced.
    ///   - existingAPIKeys: keys currently stored locally (allows adopting a remote key when `updatedAt` ties and local is empty).
    static func incorporate(
        _ merged: SyncBundle,
        record: inout SyncRecord,
        local: SyncLocalSettings,
        existingAPIKeys: [String: String]? = nil
    ) -> Outcome {
        var settings = local
        if let cities = merged.cities, cities != record.bundle.cities {
            settings.cities = localCities(cities.items, known: local.cities)
        }
        if let models = merged.compareModels, models != record.bundle.compareModels {
            settings.disabledModelIDs = disabledModelIDs(selected: models.selectedIds, current: local.disabledModelIDs)
        }
        if let units = merged.units, units != record.bundle.units {
            settings.temperatureUnit = SyncUnitName.temperatureUnit(units.temperature) ?? local.temperatureUnit
            settings.windUnit = SyncUnitName.windUnit(units.speed) ?? local.windUnit
            if local.precipitationUnit != nil,
               let rawPrecip = units.precipitation,
               let syncedPrecip = SyncUnitName.precipitationUnit(rawPrecip) {
                settings.precipitationUnit = syncedPrecip
            }
            if local.pressureUnit != nil,
               let rawPressure = units.pressure,
               let syncedPressure = SyncUnitName.pressureUnit(rawPressure) {
                settings.pressureUnit = syncedPressure
            }
            if local.clockFormat != nil, let syncedClock24h = units.clock24h {
                settings.clockFormat = syncedClock24h ? .h24 : .h12
            }
        }
        if let prefs = merged.preferences, prefs != record.bundle.preferences,
           local.alertSettings != nil, local.weightConsensusByAccuracy != nil {
            let rawRain = prefs.effectiveAlertRainThresholdMm
            let safeRain = rawRain.isFinite ? min(max(rawRain, 0.5), 25.0) : 3.0
            let rawSpread = prefs.effectiveAlertTempSpreadC
            let safeSpread = rawSpread.isFinite ? min(max(rawSpread, 1.5), 15.0) : 5.0
            settings.alertSettings = AlertSettings(
                divergenceAlertsEnabled: prefs.divergenceAlerts,
                divergenceStrictMode: prefs.divergenceStrict,
                rainStartingAlertsEnabled: prefs.effectiveRainStartingAlerts,
                severeWeatherAlertsEnabled: prefs.effectiveSevereWeatherAlerts,
                rainThresholdMm: safeRain,
                tempSpreadThresholdC: safeSpread,
                quietHoursEnabled: prefs.effectiveQuietHoursEnabled,
                quietHoursStartHour: ((prefs.effectiveQuietHoursStartHour % 24) + 24) % 24,
                quietHoursEndHour: ((prefs.effectiveQuietHoursEndHour % 24) + 24) % 24
            )
            settings.weightConsensusByAccuracy = prefs.effectiveWeightConsensusByAccuracy
            if local.showAirQuality != nil, let syncedShowAQ = prefs.showAirQuality {
                settings.showAirQuality = syncedShowAQ
            }
            if local.aqiScale != nil, let syncedScale = prefs.resolvedAQIScale {
                settings.aqiScale = syncedScale
            }
            if local.outdoorPreset != nil, let syncedPreset = prefs.resolvedOutdoorPresetStrict {
                settings.outdoorPreset = syncedPreset
            }
            if let currentCustom = local.customOutdoorThresholds {
                settings.customOutdoorThresholds = prefs.resolvedCustomOutdoorThresholds(fallback: currentCustom)
            }
            if local.radarCityPins != nil, let syncedPins = prefs.radarCityPins {
                settings.radarCityPins = syncedPins
            }
        }

        // A bundle without a section says nothing about it.
        record.bundle = SyncBundle(
            cities: merged.cities ?? record.bundle.cities,
            compareModels: merged.compareModels ?? record.bundle.compareModels,
            units: merged.units ?? record.bundle.units,
            preferences: merged.preferences ?? record.bundle.preferences
        )
        adopt(settings, in: &record)

        var apiKeys: [String: String]?
        if let section = merged.apiKeys {
            let sanitized = section.sanitized().keys
            let isNewer = section.updatedAt > record.apiKeysUpdatedAt
            let fillsEmptyOnTie = section.updatedAt == record.apiKeysUpdatedAt
                && existingAPIKeys?.isEmpty == true
                && !sanitized.isEmpty
            if isNewer || fillsEmptyOnTie {
                // Never overwrite non-empty local keys with an empty sanitized map.
                if !sanitized.isEmpty || existingAPIKeys?.isEmpty != false {
                    apiKeys = sanitized
                    record.apiKeysUpdatedAt = section.updatedAt
                }
            }
        }
        return Outcome(settings: settings, apiKeys: apiKeys)
    }

    /// Notes that the sections of the record say what these settings are.
    static func adopt(_ settings: SyncLocalSettings, in record: inout SyncRecord) {
        record.cityFingerprint = fingerprint(of: settings.cities)
        record.modelFingerprint = fingerprint(of: settings.disabledModelIDs)
        record.unitFingerprint = fingerprint(
            of: settings.temperatureUnit,
            settings.windUnit,
            precipitation: settings.precipitationUnit,
            pressure: settings.pressureUnit,
            clockFormat: settings.clockFormat
        )
        if let alerts = settings.alertSettings, let weightByAcc = settings.weightConsensusByAccuracy {
            record.preferencesFingerprint = fingerprint(
                of: alerts,
                weightByAccuracy: weightByAcc,
                showAirQuality: settings.showAirQuality,
                aqiScale: settings.aqiScale,
                outdoorPreset: settings.outdoorPreset,
                customOutdoorThresholds: settings.customOutdoorThresholds,
                radarCityPins: settings.radarCityPins
            )
        }
    }

    /// Whether something that travels was changed on the Mac since the record was written.
    static func hasLocalChanges(_ settings: SyncLocalSettings, since record: SyncRecord) -> Bool {
        let prefsChanged: Bool
        if let alerts = settings.alertSettings, let weightByAcc = settings.weightConsensusByAccuracy {
            prefsChanged = record.preferencesFingerprint != fingerprint(
                of: alerts,
                weightByAccuracy: weightByAcc,
                showAirQuality: settings.showAirQuality,
                aqiScale: settings.aqiScale,
                outdoorPreset: settings.outdoorPreset,
                customOutdoorThresholds: settings.customOutdoorThresholds,
                radarCityPins: settings.radarCityPins
            )
        } else {
            prefsChanged = false
        }
        return record.cityFingerprint != fingerprint(of: settings.cities)
            || record.modelFingerprint != fingerprint(of: settings.disabledModelIDs)
            || record.unitFingerprint != fingerprint(
                of: settings.temperatureUnit,
                settings.windUnit,
                precipitation: settings.precipitationUnit,
                pressure: settings.pressureUnit,
                clockFormat: settings.clockFormat
            )
            || prefsChanged
    }

    // MARK: Fingerprints

    static func fingerprint(
        of alerts: AlertSettings,
        weightByAccuracy: Bool,
        showAirQuality: Bool? = nil,
        aqiScale: AQIScale? = nil,
        outdoorPreset: OutdoorPreset? = nil,
        customOutdoorThresholds: CustomOutdoorThresholds? = nil,
        radarCityPins: Bool? = nil
    ) -> String {
        let aqPart = (showAirQuality != nil || aqiScale != nil)
            ? "|\(showAirQuality ?? true)|\(aqiScale?.rawValue ?? "")"
            : ""
        let outdoorPart: String
        if outdoorPreset != nil || customOutdoorThresholds != nil || radarCityPins != nil {
            let c = customOutdoorThresholds?.normalized()
            outdoorPart = "|\(outdoorPreset?.rawValue ?? "")|\(c?.maxWindKmh ?? 25.0)|\(c?.maxCloudPct ?? 80.0)|\(c?.minTempC ?? 5.0)|\(c?.maxTempC ?? 30.0)|\(c?.daylightMode.rawValue ?? "DAY")|\(radarCityPins ?? true)"
        } else {
            outdoorPart = ""
        }
        return "\(alerts.divergenceAlertsEnabled)|\(alerts.divergenceStrictMode)|\(alerts.rainStartingAlertsEnabled)|\(alerts.severeWeatherAlertsEnabled)|\(alerts.rainThresholdMm)|\(alerts.tempSpreadThresholdC)|\(alerts.quietHoursEnabled)|\(alerts.quietHoursStartHour)|\(alerts.quietHoursEndHour)|\(weightByAccuracy)\(aqPart)\(outdoorPart)"
    }

    static func fingerprint(of cities: [City]) -> String {
        cities.map { String($0.id) }.joined(separator: ",")
    }

    static func fingerprint(of disabledModelIDs: Set<String>) -> String {
        disabledModelIDs.sorted().joined(separator: ",")
    }

    static func fingerprint(
        of temperature: TemperatureUnit,
        _ wind: WindUnit,
        precipitation: PrecipitationUnit? = nil,
        pressure: PressureUnit? = nil,
        clockFormat: ClockFormat? = nil
    ) -> String {
        let base = temperature.rawValue + "|" + wind.rawValue
        if precipitation == nil && pressure == nil && clockFormat == nil {
            return base
        }
        let precipPart = precipitation?.rawValue ?? ""
        let clockPart = clockFormat.map { $0.resolved24Hours() ? "24h" : "12h" } ?? ""
        if let pressure {
            return "\(base)|\(precipPart)|\(clockPart)|\(pressure.rawValue)"
        }
        return "\(base)|\(precipPart)|\(clockPart)"
    }

    // MARK: Cities

    static func isSamePlace(_ city: SyncCity, _ other: City) -> Bool {
        guard city.latitude.isFinite, city.longitude.isFinite,
              other.latitude.isFinite, other.longitude.isFinite else { return false }
        let dLat = abs(city.latitude - other.latitude)
        let rawDLon = abs(city.longitude - other.longitude)
        let dLon = min(rawDLon, 360.0 - rawDLon)
        return dLat <= sameCityTolerance
            && (dLon <= sameCityTolerance || (abs(city.latitude) >= 89.99 && abs(other.latitude) >= 89.99))
    }

    /// - Parameter previous: the cities of the section that is replaced. Those that stay are sent as they came,
    ///   with their source and their exact coordinates: Skysplit for Android only takes a city for one it has when
    ///   it is within about 10 m of it, and would otherwise replace its own with a new one.
    static func wireCities(_ cities: [City], previous: [SyncCity]) -> [SyncCity] {
        cities.map { city in
            if let known = previous.first(where: { isSamePlace($0, city) }) { return known }
            return SyncCity(
                name: city.name,
                country: city.country ?? "",
                latitude: city.latitude,
                longitude: city.longitude,
                timeZone: city.timeZoneID ?? "",
                forecastSource: defaultForecastSource
            )
        }
    }

    /// - Parameter known: the cities of the Mac. Those that are in the section too stay as they are, with their
    ///   region and their GeoNames id.
    /// - Returns: `known` when the section has no city that can be shown: the Mac always keeps one.
    static func localCities(_ items: [SyncCity], known: [City]) -> [City] {
        var cities: [City] = []
        for item in items {
            guard item.isValid else { continue }
            let trimmedName = item.name.trimmingCharacters(in: .whitespacesAndNewlines)
            let trimmedCountry = item.country.trimmingCharacters(in: .whitespacesAndNewlines)
            let candidate = City(
                id: syntheticID(latitude: item.latitude, longitude: item.longitude),
                name: trimmedName,
                region: nil,
                country: trimmedCountry.isEmpty ? nil : trimmedCountry,
                countryCode: nil,
                latitude: item.latitude,
                longitude: item.longitude,
                timeZoneID: City.resolveTimeZone(identifier: item.timeZone) == nil ? nil : item.timeZone
            )
            let city = known.first { isSamePlace(item, $0) || $0.matchesSavedCity(candidate) } ?? candidate
            if !cities.contains(where: { $0.id == city.id || isSamePlace(item, $0) || $0.matchesSavedCity(city) }) {
                cities.append(city)
                if cities.count >= SyncBundle.maxCities { break }
            }
        }
        return cities.isEmpty ? known : cities
    }

    /// An id for a city that comes from a phone, which has no GeoNames id. Negative, so that it is never the id of
    /// a city found by the search, and the same each time for the same place.
    static func syntheticID(latitude: Double, longitude: Double) -> Int {
        let row = Int(((latitude + 90) * 1000).rounded())
        let column = Int(((longitude + 180) * 1000).rounded())
        return -(row * 1_000_000 + column) - 1
    }

    // MARK: Models

    /// - Parameter previous: ids of the section that is replaced. Those of models the Mac doesn't have are kept.
    static func selectedIDs(disabled: Set<String>, previous: [String]) -> [String] {
        let enabled = WeatherModel.catalog
            .filter { !disabled.contains($0.id) }
            .compactMap { SyncModelID.canonical(forLocal: $0.id) }
        let unknown = previous.filter { SyncModelID.local(forCanonical: $0) == nil }
        return enabled + unknown
    }

    /// - Returns: `current` when none of the selected models is one the Mac has: at least one stays on.
    static func disabledModelIDs(selected: [String], current: Set<String>) -> Set<String> {
        let enabled = Set(selected.compactMap(SyncModelID.local(forCanonical:)))
        guard !enabled.isEmpty else { return current }
        return Set(WeatherModel.catalog.map(\.id)).subtracting(enabled)
    }
}

// MARK: - Secrets

/// Where the passphrase and the API keys are kept: `FileSecretStore` in the app, memory in snapshots.
protocol SyncSecretStore: AnyObject, Sendable {
    func secret(for account: String) -> String?
    /// - Parameter value: nil or empty removes it.
    /// - Returns: false when it could not be saved.
    @discardableResult
    func setSecret(_ value: String?, for account: String) -> Bool
}

enum SyncSecretAccount {
    static let passphrase = "passphrase"
    /// A JSON object of key names and values.
    static let apiKeys = "api-keys"
}

final class MemorySecretStore: SyncSecretStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: String] = [:]

    func secret(for account: String) -> String? {
        lock.lock()
        defer { lock.unlock() }
        return values[account]
    }

    @discardableResult
    func setSecret(_ value: String?, for account: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        values[account] = (value?.isEmpty ?? true) ? nil : value
        return true
    }
}

extension SyncSecretStore {
    var apiKeys: [String: String] {
        get {
            guard let text = secret(for: SyncSecretAccount.apiKeys) else { return [:] }
            return (try? JSONDecoder().decode([String: String].self, from: Data(text.utf8))) ?? [:]
        }
        set {
            _ = saveAPIKeys(newValue)
        }
    }

    @discardableResult
    func saveAPIKeys(_ keys: [String: String]) -> Bool {
        let kept = keys.filter { !$0.value.isEmpty }
        guard !kept.isEmpty else { return setSecret(nil, for: SyncSecretAccount.apiKeys) }
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let data = try? encoder.encode(kept) else { return false }
        return setSecret(String(decoding: data, as: UTF8.self), for: SyncSecretAccount.apiKeys)
    }
}

// MARK: - Peers

/// A device to sync with, as listed in the Tailscale Sync window.
struct SyncPeer: Identifiable, Equatable, Sendable {
    enum Origin: Equatable, Sendable {
        /// A device of the tailnet.
        case tailscale
        /// A device that advertises `_skysplit-sync._tcp` on the local network.
        case localNetwork
        /// A name or an address typed by the user that is not a device of the tailnet.
        case manual
    }

    enum Route: Equatable, Sendable {
        case host(String)
        case bonjour(name: String, domain: String)
    }

    var id: String
    var name: String
    var route: Route
    var origin: Origin
    var os: String?
    /// Nil when there is no telling before trying.
    var isOnline: Bool?
    /// What the user typed to add it, to remove it again. Nil for a device that is listed by itself.
    var manualEntry: String?

    /// The address to compare with where an incoming sync comes from.
    var address: String? {
        if case let .host(host) = route { return host }
        return nil
    }
}

enum SyncPeerList {
    static let maxManualPeers = 32
    static let maxHostLength = 255
    /// - Parameters:
    ///   - tailscale: every other device of the tailnet. Phones are listed by themselves, as that is where
    ///     Skysplit runs. Computers and servers are only listed when the user names them.
    ///   - bonjour: names and domains of the `_skysplit-sync._tcp` services in sight.
    ///   - manual: what the user typed: MagicDNS names, host names or addresses.
    ///   - ownServiceName: the name this Mac advertises, which is in sight too.
    static func assemble(
        tailscale: [TailscalePeer],
        bonjour: [(name: String, domain: String)],
        manual: [String],
        ownServiceName: String?
    ) -> [SyncPeer] {
        var peers: [SyncPeer] = []
        var unmatched = manual.map(normalized).filter { !$0.isEmpty }

        for device in tailscale {
            let entry = unmatched.first { matches($0, device) }
            unmatched.removeAll { matches($0, device) }
            guard device.isAndroid || entry != nil else { continue }
            peers.append(SyncPeer(
                id: "ts:" + device.address,
                name: device.name,
                route: .host(device.address),
                origin: .tailscale,
                os: device.os,
                isOnline: device.isOnline,
                manualEntry: entry
            ))
        }
        for service in bonjour where service.name != ownServiceName {
            // The same service is in sight once per network interface.
            guard !peers.contains(where: { $0.id == "lan:" + service.name }) else { continue }
            peers.append(SyncPeer(
                id: "lan:" + service.name,
                name: service.name,
                route: .bonjour(name: service.name, domain: service.domain),
                origin: .localNetwork,
                os: nil,
                isOnline: true,
                manualEntry: nil
            ))
        }
        for entry in unmatched where !peers.contains(where: { $0.id == "host:" + entry }) {
            peers.append(SyncPeer(
                id: "host:" + entry,
                name: entry,
                route: .host(entry),
                origin: .manual,
                os: nil,
                isOnline: nil,
                manualEntry: entry
            ))
        }
        return peers
    }

    static func normalized(_ entry: String) -> String {
        var host = entry.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty else { return "" }
        // Strip optional http(s):// scheme if a user pasted a URL.
        let lower = host.lowercased()
        if lower.hasPrefix("http://") {
            host = String(host.dropFirst(7))
        } else if lower.hasPrefix("https://") {
            host = String(host.dropFirst(8))
        }
        // Strip path, query, or fragment.
        if let cut = host.firstIndex(where: { $0 == "/" || $0 == "?" || $0 == "#" }) {
            host = String(host[..<cut])
        }
        // Reject whitespace, control characters, credentials, or backslashes.
        guard !host.isEmpty,
              !host.unicodeScalars.contains(where: {
                  CharacterSet.whitespacesAndNewlines.contains($0)
                      || CharacterSet.controlCharacters.contains($0)
                      || $0 == "@" || $0 == "\\"
              })
        else { return "" }

        // Handle bracketed IPv6 literals such as [fd7a:115c:a1e0::1]:47835 or [fd7a:115c:a1e0::1%utun4].
        if host.hasPrefix("[") {
            guard let close = host.firstIndex(of: "]") else { return "" }
            let afterBracket = host[host.index(after: close)...]
            if !afterBracket.isEmpty {
                if afterBracket.hasPrefix(":") {
                    let portPart = afterBracket.dropFirst()
                    guard !portPart.isEmpty, portPart.allSatisfy(\.isNumber) else { return "" }
                } else if !afterBracket.hasPrefix("%") {
                    return ""
                }
            }
            host = String(host[host.index(after: host.startIndex)..<close])
        } else {
            // Strip single trailing :port for IPv4/hostnames (never split raw IPv6 addresses with >=2 colons).
            let colonCount = host.reduce(0) { $0 + ($1 == ":" ? 1 : 0) }
            if colonCount == 1, let colon = host.lastIndex(of: ":") {
                let portPart = host[host.index(after: colon)...]
                guard !portPart.isEmpty, portPart.allSatisfy(\.isNumber) else { return "" }
                host = String(host[..<colon])
            }
        }

        // Strip interface scope (%utun4).
        if let scope = host.firstIndex(of: "%") {
            host = String(host[..<scope])
        }
        host = host.lowercased()
        // Normalize IPv4-mapped IPv6 (::ffff:100.88.14.2 -> 100.88.14.2).
        if host.hasPrefix("::ffff:") {
            let v4 = String(host.dropFirst(7))
            if TailscaleNetwork.ipv4Bytes(v4) != nil {
                host = v4
            }
        }
        while host.hasSuffix(".") { host.removeLast() }
        guard !host.isEmpty, host.count <= maxHostLength else { return "" }
        return host
    }

    /// "oppo-find-n5", "oppo-find-n5.tail1234.ts.net" and "100.101.102.103" all name the same device.
    private static func matches(_ entry: String, _ device: TailscalePeer) -> Bool {
        let name = device.name.lowercased()
        return entry == name || entry == device.address || entry.hasPrefix(name + ".")
    }

    /// The peer an incoming sync comes from, if it is a listed one.
    static func peer(at address: String?, in peers: [SyncPeer]) -> SyncPeer? {
        guard let address, !address.isEmpty else { return nil }
        return peers.first { $0.address == address }
    }
}

// MARK: - Display Formatting

/// Pure-Foundation formatting helpers shared by Tailscale Sync UI surfaces.
enum SyncDisplayFormat {
    /// Formats a host address with an optional port, bracketing IPv6 literals cleanly (`[fd7a::1]:47835`).
    static func hostPort(_ address: String, port: UInt16, includePort: Bool) -> String {
        let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        guard includePort else { return trimmed }
        if trimmed.contains(":"), !(trimmed.hasPrefix("[") && trimmed.hasSuffix("]")) {
            return "[\(trimmed)]:\(port)"
        }
        return "\(trimmed):\(port)"
    }

    /// Normalizes raw Tailscale OS identifiers into crisp human-readable labels.
    static func osDisplayName(_ rawOS: String?) -> String? {
        guard let rawOS else { return nil }
        let trimmed = rawOS.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        switch trimmed.lowercased() {
        case "android": return "Android"
        case "ios": return "iOS"
        case "ipados": return "iPadOS"
        case "macos", "darwin": return "macOS"
        case "linux": return "Linux"
        case "windows": return "Windows"
        default: return trimmed
        }
    }

    /// Secondary metadata line for a peer row, e.g. `"100.88.14.2 · Android"` or `"100.92.7.31 · Android · Offline"`.
    static func peerDetail(_ peer: SyncPeer) -> String {
        var parts: [String] = []
        switch peer.origin {
        case .tailscale:
            if let address = peer.address, !address.isEmpty { parts.append(address) }
            if let os = osDisplayName(peer.os) { parts.append(os) }
            if peer.isOnline == false { parts.append("Offline") }
        case .localNetwork:
            parts.append("Local network")
        case .manual:
            parts.append("Manual")
        }
        return parts.joined(separator: " · ")
    }

    /// Concise tabular device summary for section headers, e.g. `"2/3 online"` or `"3 devices"`.
    static func peerCountSummary(online: Int, total: Int) -> String? {
        guard total > 0 else { return nil }
        let clampedOnline = min(max(online, 0), total)
        if clampedOnline < total {
            return "\(clampedOnline)/\(total) online"
        }
        return UnitFormatter.plural(total, "device")
    }

    /// Concise relative sync age: `"just now"`, `"2 min ago"`, `"3 h ago"`, `"yesterday"`, `"3 days ago"`.
    static func relativeAge(_ date: Date, now: Date) -> String {
        let seconds = max(0, now.timeIntervalSince(date))
        if seconds < 60 { return "just now" }
        if seconds < 3600 { return "\(Int(seconds / 60)) min ago" }
        if seconds < 86_400 { return "\(Int(seconds / 3600)) h ago" }
        let days = Int(seconds / 86_400)
        return days == 1 ? "yesterday" : "\(days) days ago"
    }
}
