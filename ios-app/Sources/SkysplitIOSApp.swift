// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

@main
struct SkysplitIOSApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store: IOSWeatherStore
    @StateObject private var sync: IOSTailscaleSyncService

    private let initialTab: PopoverTab?
    private let initialOpenSettings: Bool
    private let initialSettingsDestination: SettingsSyncSheet.Destination?
    private let initialOpenCities: Bool
    private let initialCityQuery: String
    private let initialDemoScrollTarget: String?
    private let initialDemoShareCard: Bool
    private let initialDemoShareStress: Bool
    private let initialDemoIncreaseContrast: Bool
    private let initialDemoExpandAdvisories: Bool

    init() {
        let args = ProcessInfo.processInfo.arguments
        let env = ProcessInfo.processInfo.environment
        let isDemo = args.contains("-demo")
            || args.contains("--demo")
            || env["SKYSPLIT_DEMO"] == "1"

        let tabArg: PopoverTab? = {
            if let idx = args.firstIndex(of: "-tab"), idx + 1 < args.count {
                return PopoverTab(rawValue: args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--tab"), idx + 1 < args.count {
                return PopoverTab(rawValue: args[idx + 1])
            }
            if let raw = env["SKYSPLIT_TAB"] {
                return PopoverTab(rawValue: raw)
            }
            return nil
        }()
        self.initialTab = tabArg
        let openSettingsSync = isDemo && (
            args.contains("-settings-sync")
                || args.contains("--settings-sync")
                || env["SKYSPLIT_SHEET"] == "settings-sync"
        )
        let openSettingsHA = isDemo && (
            args.contains("-settings-ha")
                || args.contains("--settings-ha")
                || env["SKYSPLIT_SHEET"] == "settings-ha"
        )
        self.initialOpenSettings = openSettingsSync || openSettingsHA || (isDemo && (
            args.contains("-settings")
                || args.contains("--settings")
                || env["SKYSPLIT_SHEET"] == "settings"
        ))
        self.initialSettingsDestination = openSettingsSync ? .tailscaleSync : (openSettingsHA ? .homeAssistant : nil)
        let demoCityQuery: String = {
            guard isDemo else { return "" }
            if let idx = args.firstIndex(of: "-demo-city-query"), idx + 1 < args.count {
                return args[idx + 1]
            }
            if let idx = args.firstIndex(of: "--demo-city-query"), idx + 1 < args.count {
                return args[idx + 1]
            }
            return env["SKYSPLIT_DEMO_CITY_QUERY"] ?? ""
        }()
        self.initialCityQuery = demoCityQuery
        self.initialOpenCities = isDemo && (
            !demoCityQuery.isEmpty
                || args.contains("-cities")
                || args.contains("--cities")
                || env["SKYSPLIT_SHEET"] == "cities"
        )
        let demoLocalNetworkDenied = isDemo && (
            args.contains("-demo-ln-denied")
                || env["SKYSPLIT_DEMO_LN_DENIED"] == "1"
        )
        let demoNoAEMETKey = isDemo && (
            args.contains("-demo-no-aemet-key")
                || args.contains("--demo-no-aemet-key")
                || env["SKYSPLIT_DEMO_NO_AEMET_KEY"] == "1"
        )
        let demoOffline = isDemo && (
            args.contains("-demo-offline")
                || args.contains("--demo-offline")
                || env["SKYSPLIT_DEMO_OFFLINE"] == "1"
        )
        let demoAccuracyEmpty = isDemo && (
            args.contains("-demo-accuracy-empty")
                || args.contains("--demo-accuracy-empty")
                || env["SKYSPLIT_DEMO_ACCURACY_EMPTY"] == "1"
        )
        let demoAccuracyScrubIndex: Int? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-accuracy-scrub"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--demo-accuracy-scrub"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let raw = env["SKYSPLIT_DEMO_ACCURACY_SCRUB"] {
                return Int(raw)
            }
            return nil
        }()
        let demoScrollTarget: String? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-scroll"), idx + 1 < args.count {
                return args[idx + 1]
            }
            if let idx = args.firstIndex(of: "--demo-scroll"), idx + 1 < args.count {
                return args[idx + 1]
            }
            return env["SKYSPLIT_DEMO_SCROLL"]
        }()
        let demoExpandDayIndex: Int? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-expand-day"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--demo-expand-day"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let raw = env["SKYSPLIT_DEMO_EXPAND_DAY"] {
                return Int(raw)
            }
            return nil
        }()
        let demoScrubHour: Int? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-scrub-hour"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--demo-scrub-hour"), idx + 1 < args.count {
                return Int(args[idx + 1])
            }
            if let raw = env["SKYSPLIT_DEMO_SCRUB_HOUR"] {
                return Int(raw)
            }
            return nil
        }()
        let demoExpandPressure = isDemo && (
            args.contains("-demo-expand-pressure")
                || args.contains("--demo-expand-pressure")
                || env["SKYSPLIT_DEMO_EXPAND_PRESSURE"] == "1"
        )
        let demoStressHero = isDemo && (
            args.contains("-demo-stress-hero")
                || args.contains("--demo-stress-hero")
                || env["SKYSPLIT_DEMO_STRESS_HERO"] == "1"
        )
        let demoImperial = isDemo && (
            args.contains("-demo-imperial")
                || args.contains("--demo-imperial")
                || env["SKYSPLIT_DEMO_IMPERIAL"] == "1"
        )
        let demoMetric: Metric? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-metric"), idx + 1 < args.count {
                return Metric(rawValue: args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--demo-metric"), idx + 1 < args.count {
                return Metric(rawValue: args[idx + 1])
            }
            if let raw = env["SKYSPLIT_DEMO_METRIC"] {
                return Metric(rawValue: raw)
            }
            return nil
        }()
        let demoAccuracyMetric: AccuracyMetric? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-accuracy-metric"), idx + 1 < args.count {
                return AccuracyMetric(rawValue: args[idx + 1])
            }
            if let idx = args.firstIndex(of: "--demo-accuracy-metric"), idx + 1 < args.count {
                return AccuracyMetric(rawValue: args[idx + 1])
            }
            if let raw = env["SKYSPLIT_DEMO_ACCURACY_METRIC"] {
                return AccuracyMetric(rawValue: raw)
            }
            return nil
        }()
        let demoWindFromDegrees: Double? = {
            guard isDemo else { return nil }
            if let idx = args.firstIndex(of: "-demo-wind-from"), idx + 1 < args.count,
               let val = Double(args[idx + 1]), val.isFinite {
                return val
            }
            if let idx = args.firstIndex(of: "--demo-wind-from"), idx + 1 < args.count,
               let val = Double(args[idx + 1]), val.isFinite {
                return val
            }
            if let raw = env["SKYSPLIT_DEMO_WIND_FROM"], let val = Double(raw), val.isFinite {
                return val
            }
            return nil
        }()
        self.initialDemoScrollTarget = demoScrollTarget
        self.initialDemoShareStress = isDemo && (
            args.contains("-demo-share-stress")
                || args.contains("--demo-share-stress")
                || env["SKYSPLIT_DEMO_SHARE_STRESS"] == "1"
        )
        self.initialDemoShareCard = self.initialDemoShareStress || (isDemo && (
            args.contains("-demo-share-card")
                || args.contains("--demo-share-card")
                || env["SKYSPLIT_DEMO_SHARE_CARD"] == "1"
        ))
        self.initialDemoIncreaseContrast = args.contains("-demo-increase-contrast")
            || args.contains("--demo-increase-contrast")
            || env["SKYSPLIT_DEMO_INCREASE_CONTRAST"] == "1"
        self.initialDemoExpandAdvisories = isDemo && (
            args.contains("-demo-expand-advisories")
                || args.contains("--demo-expand-advisories")
                || env["SKYSPLIT_DEMO_EXPAND_ADVISORIES"] == "1"
        )

        let prefs = isDemo ? Preferences(defaults: MemoryDefaults()) : Preferences()
        if isDemo, let idx = args.firstIndex(of: "-demo-outdoor-preset"), idx + 1 < args.count {
            prefs.outdoorPreset = OutdoorPreset.fromWireId(args[idx + 1])
        }
        let weatherStore = IOSWeatherStore(
            preferences: prefs,
            isDemo: isDemo,
            demoNoAEMETKey: demoNoAEMETKey,
            demoAccuracyScrubIndex: demoAccuracyScrubIndex,
            demoOffline: demoOffline,
            demoStale: args.contains("-demo-stale"),
            demoRefreshFailed: args.contains("-demo-refresh-failed"),
            demoAccuracyEmpty: demoAccuracyEmpty,
            demoExpandDayIndex: demoExpandDayIndex,
            demoScrubHour: demoScrubHour,
            demoExpandPressure: demoExpandPressure,
            demoStressHero: demoStressHero,
            demoImperial: demoImperial,
            demoMetric: demoMetric,
            demoAccuracyMetric: demoAccuracyMetric,
            demoWindFromDegrees: demoWindFromDegrees
        )
        let syncService = IOSTailscaleSyncService(
            store: weatherStore,
            preferences: prefs,
            isLive: !isDemo,
            demoLocalNetworkDenied: demoLocalNetworkDenied,
            demoNoAEMETKey: demoNoAEMETKey
        )
        _store = StateObject(wrappedValue: weatherStore)
        _sync = StateObject(wrappedValue: syncService)
    }

    var body: some Scene {
        WindowGroup {
            RootView(
                store: store,
                sync: sync,
                initialShowSettings: initialOpenSettings,
                initialSettingsDestination: initialSettingsDestination,
                initialShowCities: initialOpenCities,
                initialCityQuery: initialCityQuery,
                initialDemoScrollTarget: initialDemoScrollTarget,
                initialDemoShareCard: initialDemoShareCard,
                initialDemoShareStress: initialDemoShareStress,
                initialDemoExpandAdvisories: initialDemoExpandAdvisories
            )
                .environment(\.increaseContrastOverride, initialDemoIncreaseContrast)
                .onAppear {
                    sync.start()
                    store.start(initialTab: initialTab)
                }
                .onChange(of: scenePhase) { _, phase in
                    switch phase {
                    case .active:
                        store.handleSceneActive()
                        sync.handleSceneActive()
                    case .inactive:
                        store.handleSceneInactive()
                        sync.handleSceneInactive()
                    case .background:
                        store.handleSceneBackground()
                        sync.handleSceneBackground()
                    @unknown default:
                        break
                    }
                }
        }
    }
}
