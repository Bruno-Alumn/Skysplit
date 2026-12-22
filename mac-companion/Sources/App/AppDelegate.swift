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
        let directory = caches?
            .appendingPathComponent(Bundle.main.bundleIdentifier ?? "io.github.brunoalumn.skysplit.mac")
            .appendingPathComponent("forecasts")
        let controller = StatusController(store: WeatherStore(cache: ForecastCache(directory: directory)))
        controller.start()
        self.controller = controller
    }
}
