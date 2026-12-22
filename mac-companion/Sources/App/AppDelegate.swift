// SPDX-License-Identifier: LGPL-3.0-only
import AppKit

@main
enum SkysplitBar {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        let delegate = AppDelegate()
        app.delegate = delegate
        // No Dock icon, no main menu: the app lives in the menu bar.
        app.setActivationPolicy(.accessory)
        app.run()
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var controller: StatusController?

    func applicationDidFinishLaunching(_ notification: Notification) {
        if let options = SnapshotOptions(arguments: CommandLine.arguments) {
            Snapshot.run(options)
            return
        }

        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
        let forecasts = caches?
            .appendingPathComponent(Bundle.main.bundleIdentifier ?? "io.github.brunoalumn.skysplit.mac")
            .appendingPathComponent("forecasts")
        let tiles = caches?
            .appendingPathComponent("SkysplitBar")
            .appendingPathComponent(TileDiskCache.directoryName)
        let store = WeatherStore(
            cache: ForecastCache(directory: forecasts),
            accuracy: AccuracyStore(directory: AccuracyStore.defaultDirectory),
            radarTiles: tiles.map { TileDiskCache(directory: $0) }
        )
        let controller = StatusController(store: store, updates: UpdateChecker(), loginItem: LoginItem())
        controller.start()
        self.controller = controller
    }
}
