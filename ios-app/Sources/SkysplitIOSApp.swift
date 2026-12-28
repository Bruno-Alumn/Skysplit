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
    private let initialDemoScrollTarget: String?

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
        self.initialOpenSettings = openSettingsSync || (isDemo && (
            args.contains("-settings")
                || args.contains("--settings")
                || env["SKYSPLIT_SHEET"] == "settings"
        ))
        self.initialSettingsDestination = openSettingsSync ? .tailscaleSync : nil
        self.initialOpenCities = isDemo && (
            args.contains("-cities")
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
        self.initialDemoScrollTarget = demoScrollTarget

        let prefs = isDemo ? Preferences(defaults: MemoryDefaults()) : Preferences()
        let weatherStore = IOSWeatherStore(
            preferences: prefs,
            isDemo: isDemo,
            demoNoAEMETKey: demoNoAEMETKey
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
                initialDemoScrollTarget: initialDemoScrollTarget
            )
                .onAppear {
                    store.start(initialTab: initialTab)
                    sync.start()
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
