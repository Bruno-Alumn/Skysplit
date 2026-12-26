// SPDX-License-Identifier: LGPL-3.0-only
import AppKit

@main
enum SkysplitBar {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        let delegate = AppDelegate()
        app.delegate = delegate
        // No Dock icon: the app lives in the menu bar.
        app.setActivationPolicy(.accessory)
        app.run()
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var store: WeatherStore?
    private var updates: UpdateChecker?
    private var sync: TailscaleSyncService?
    private var controller: StatusController?
    private var systemObservers: [NSObjectProtocol] = []
    private var workspaceObservers: [NSObjectProtocol] = []
    private var distributedObservers: [NSObjectProtocol] = []

    func applicationDidFinishLaunching(_ notification: Notification) {
        if let options = SnapshotOptions(arguments: CommandLine.arguments) {
            Snapshot.run(options)
            return
        }

        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
        let bundleCache = caches?
            .appendingPathComponent(Bundle.main.bundleIdentifier ?? "io.github.brunoalumn.skysplit.mac")
        let forecasts = bundleCache?.appendingPathComponent("forecasts")
        let aemetMunicipalities = bundleCache?.appendingPathComponent(AEMETMunicipalityCache.fileName)
        let tiles = caches?
            .appendingPathComponent("SkysplitBar")
            .appendingPathComponent(TileDiskCache.directoryName)
        let notifications = NotificationService()
        let store = WeatherStore(
            cache: ForecastCache(directory: forecasts),
            aemetMunicipalities: AEMETMunicipalityCache(file: aemetMunicipalities),
            accuracy: AccuracyStore(directory: AccuracyStore.defaultDirectory),
            radarTiles: tiles.map { TileDiskCache(directory: $0) },
            location: LocationService(),
            notifications: notifications
        )
        let updates = UpdateChecker()
        let sync = TailscaleSyncService(store: store)
        let controller = StatusController(
            store: store,
            updates: updates,
            loginItem: LoginItem(),
            sync: sync,
            notifications: notifications
        )
        controller.start()
        self.store = store
        self.updates = updates
        self.sync = sync
        self.controller = controller
        installSystemObservers(store: store)
        installEditMenu()
    }

    func applicationWillTerminate(_ notification: Notification) {
        for observer in systemObservers {
            NotificationCenter.default.removeObserver(observer)
        }
        systemObservers.removeAll()
        for observer in workspaceObservers {
            NSWorkspace.shared.notificationCenter.removeObserver(observer)
        }
        workspaceObservers.removeAll()
        for observer in distributedObservers {
            DistributedNotificationCenter.default().removeObserver(observer)
        }
        distributedObservers.removeAll()
        sync?.shutdown()
        store?.shutdown()
        updates?.shutdown()
        controller = nil
        sync = nil
        store = nil
        updates = nil
    }

    /// Observes system timezone and clock changes (travel, DST transitions, manual/NTP clock jumps)
    /// without touching `StatusController.swift`.
    private func installSystemObservers(store: WeatherStore) {
        let tzObserver = NotificationCenter.default.addObserver(
            forName: .NSSystemTimeZoneDidChange,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleTimeZoneDidChange()
            }
        }
        let clockObserver = NotificationCenter.default.addObserver(
            forName: .NSSystemClockDidChange,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleClockDidChange()
            }
        }
        systemObservers = [tzObserver, clockObserver]

        let wsCenter = NSWorkspace.shared.notificationCenter
        let willSleep = wsCenter.addObserver(
            forName: NSWorkspace.willSleepNotification,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemSleepOrLock()
            }
        }
        let screensDidSleep = wsCenter.addObserver(
            forName: NSWorkspace.screensDidSleepNotification,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemSleepOrLock()
            }
        }
        let didWake = wsCenter.addObserver(
            forName: NSWorkspace.didWakeNotification,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemWakeOrUnlock()
            }
        }
        let screensDidWake = wsCenter.addObserver(
            forName: NSWorkspace.screensDidWakeNotification,
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemWakeOrUnlock()
            }
        }
        workspaceObservers = [willSleep, screensDidSleep, didWake, screensDidWake]

        let distCenter = DistributedNotificationCenter.default()
        let screenLocked = distCenter.addObserver(
            forName: Notification.Name("com.apple.screenIsLocked"),
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemSleepOrLock()
            }
        }
        let screenUnlocked = distCenter.addObserver(
            forName: Notification.Name("com.apple.screenIsUnlocked"),
            object: nil,
            queue: .main
        ) { [weak store] _ in
            Task { @MainActor [weak store] in
                store?.handleSystemWakeOrUnlock()
            }
        }
        distributedObservers = [screenLocked, screenUnlocked]
    }

    /// The app has no menu bar of its own, so this menu is never seen. It is what makes ⌘X, ⌘C, ⌘V, ⌘A and ⌘Z work
    /// in text fields, to paste a passphrase or an API key, and ⌘W close a window.
    private func installEditMenu() {
        let edit = NSMenu(title: "Edit")
        edit.addItem(withTitle: "Undo", action: Selector(("undo:")), keyEquivalent: "z")
        edit.addItem(withTitle: "Redo", action: Selector(("redo:")), keyEquivalent: "Z")
        edit.addItem(.separator())
        edit.addItem(withTitle: "Cut", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        edit.addItem(withTitle: "Copy", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        edit.addItem(withTitle: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        edit.addItem(.separator())
        let close = edit.addItem(withTitle: "Close Window", action: #selector(closeWindow), keyEquivalent: "w")
        close.target = self

        let item = NSMenuItem(title: "Edit", action: nil, keyEquivalent: "")
        item.submenu = edit
        let menu = NSMenu()
        menu.addItem(item)
        NSApp.mainMenu = menu
    }

    /// The popover is a window too, but not one that ⌘W closes.
    @objc private func closeWindow() {
        guard let window = NSApp.keyWindow, window.styleMask.contains(.closable) else { return }
        window.performClose(nil)
    }
}
