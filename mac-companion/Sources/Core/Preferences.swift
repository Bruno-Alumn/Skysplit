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
        static let disabledModelIDs = "disabledModelIDs"
        static let metric = "metric"
        static let stepHours = "stepHours"
        static let tab = "tab"
        static let menuBarStyle = "menuBarStyle"
        static let showMenuBarSymbol = "showMenuBarSymbol"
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

    /// Favorite cities, in the order they were added.
    var cities: [City] {
        get {
            guard let data = defaults.data(forKey: Key.cities) else { return [] }
            return (try? JSONDecoder().decode([City].self, from: data)) ?? []
        }
        nonmutating set {
            defaults.set(try? JSONEncoder().encode(newValue), forKey: Key.cities)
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
        get { defaults.data(forKey: Key.locatedCity).flatMap { try? JSONDecoder().decode(City.self, from: $0) } }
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

    /// When GitHub was last asked for a newer version, whatever the answer was.
    var lastUpdateCheck: Date? {
        get {
            (defaults.object(forKey: Key.lastUpdateCheck) as? Double).map(Date.init(timeIntervalSince1970:))
        }
        nonmutating set { defaults.set(newValue?.timeIntervalSince1970, forKey: Key.lastUpdateCheck) }
    }

    /// What GitHub answered, so that a newer version is still offered after the app is opened again.
    var latestRelease: AppRelease? {
        get {
            defaults.data(forKey: Key.latestRelease).flatMap { try? JSONDecoder().decode(AppRelease.self, from: $0) }
        }
        nonmutating set { defaults.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: Key.latestRelease) }
    }

    // MARK: - Tailscale Sync

    /// Off until the user turns it on: nothing listens and nothing is sent before that.
    var isSyncEnabled: Bool {
        get { defaults.bool(forKey: Key.syncEnabled) }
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

    /// Names and addresses of devices the user added by hand.
    var syncManualPeers: [String] {
        get { defaults.stringArray(forKey: Key.syncManualPeers) ?? [] }
        nonmutating set { defaults.set(newValue, forKey: Key.syncManualPeers) }
    }

    /// When each peer was last synced with, by the id of the peer.
    var syncLastSynced: [String: Date] {
        get {
            ((defaults.dictionary(forKey: Key.syncLastSynced) as? [String: Double]) ?? [:])
                .mapValues(Date.init(timeIntervalSince1970:))
        }
        nonmutating set { defaults.set(newValue.mapValues(\.timeIntervalSince1970), forKey: Key.syncLastSynced) }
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
