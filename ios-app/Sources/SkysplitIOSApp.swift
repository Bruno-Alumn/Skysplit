// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

@main
struct SkysplitIOSApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var store: IOSWeatherStore
    @StateObject private var sync: IOSTailscaleSyncService

    private let initialTab: PopoverTab?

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

        let prefs = isDemo ? Preferences(defaults: MemoryDefaults()) : Preferences()
        let weatherStore = IOSWeatherStore(preferences: prefs, isDemo: isDemo)
        let syncService = IOSTailscaleSyncService(
            store: weatherStore,
            preferences: prefs,
            isLive: !isDemo
        )
        _store = StateObject(wrappedValue: weatherStore)
        _sync = StateObject(wrappedValue: syncService)
    }

    var body: some Scene {
        WindowGroup {
            RootView(store: store, sync: sync)
                .onAppear {
                    store.start(initialTab: initialTab)
                    sync.start()
                }
                .onChange(of: scenePhase) { _, phase in
                    switch phase {
                    case .active:
                        store.handleSceneActive()
                        sync.handleSceneActive()
                    case .background:
                        store.handleSceneBackground()
                        sync.handleSceneBackground()
                    default:
                        break
                    }
                }
        }
    }
}
