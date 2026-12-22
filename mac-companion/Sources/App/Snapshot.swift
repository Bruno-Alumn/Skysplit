// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import SwiftUI

/// `SkysplitBar --snapshot out.png` draws the popover into a picture instead of opening the menu-bar item.
/// Handy for screenshots, and for checking the interface without clicking through it.
struct SnapshotOptions {
    var output: URL
    var cityName: String?
    var metric: Metric?
    var stepHours: Int?
    var pinnedHour: Int?
    /// Shows the city search with this text typed in, instead of the forecast.
    var searchQuery: String?
    /// Taller than the popover, to show what would need scrolling.
    var height: CGFloat?
    var isDark = false

    /// - Returns: nil when the app is launched normally.
    init?(arguments: [String]) {
        func value(of flag: String) -> String? {
            guard let index = arguments.firstIndex(of: flag), index + 1 < arguments.count else { return nil }
            return arguments[index + 1]
        }
        guard let path = value(of: "--snapshot") else { return nil }
        output = URL(fileURLWithPath: path)
        cityName = value(of: "--city")
        metric = value(of: "--metric").flatMap(Metric.init(rawValue:))
        stepHours = value(of: "--step").flatMap { Int($0) }
        pinnedHour = value(of: "--pin").flatMap { Int($0) }
        searchQuery = value(of: "--search")
        height = value(of: "--height").flatMap { Double($0) }.map { CGFloat($0) }
        isDark = arguments.contains("--dark")
    }
}

@MainActor
enum Snapshot {
    static func run(_ options: SnapshotOptions) {
        // Neither the preferences nor the cache of the real app are touched.
        let preferences = Preferences(defaults: MemoryDefaults())
        let store = WeatherStore(preferences: preferences, cache: ForecastCache(directory: nil))
        if let metric = options.metric { store.metric = metric }
        if let stepHours = options.stepHours { store.stepHours = stepHours }

        Task {
            var failure: String?
            if let name = options.cityName {
                if case let .success(cities) = await store.searchCities(name), let city = cities.first {
                    store.select(city)
                } else {
                    failure = "No city found for \"\(name)\"."
                }
            } else {
                store.start()
            }

            if failure == nil, await !waitForForecasts(store) {
                failure = "No forecast after 40 seconds."
            }
            if failure == nil {
                if let summary = store.summary {
                    print("Menu bar: \(summary.symbolName) \(summary.menuBarTitle(store.formatter))")
                }
                failure = await render(store, options)
            }

            if let failure {
                FileHandle.standardError.write(Data("\(failure)\n".utf8))
                exit(1)
            }
            print("Wrote \(options.output.path)")
            exit(0)
        }
    }

    private static func waitForForecasts(_ store: WeatherStore) async -> Bool {
        for _ in 0..<400 {
            if store.city != nil, !store.isRefreshing, store.comparison != nil || store.failure != nil { return true }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    /// - Returns: what went wrong, if anything.
    private static func render(_ store: WeatherStore, _ options: SnapshotOptions) async -> String? {
        let size = CGSize(width: Theme.popoverSize.width, height: options.height ?? Theme.popoverSize.height)
        let frame = NSRect(origin: .zero, size: size)
        // The popover brings its own background, which a bare view doesn't have.
        let background = Color(nsColor: .windowBackgroundColor)
        let hosting: NSView
        if let query = options.searchQuery {
            hosting = NSHostingView(
                rootView: CitySearchView(store: store, isPresented: .constant(true), query: query)
                    .frame(width: size.width, height: size.height)
                    .background(background)
            )
        } else {
            hosting = NSHostingView(rootView: PopoverView(store: store, height: size.height).background(background))
        }
        hosting.frame = frame

        let window = NSWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: options.isDark ? .darkAqua : .aqua)
        window.backgroundColor = .windowBackgroundColor
        window.contentView = hosting
        hosting.layoutSubtreeIfNeeded()
        // Lets SwiftUI settle. The hour is pinned once the matrix is there, so that it scrolls to it like it does
        // after a click.
        try? await Task.sleep(nanoseconds: 500_000_000)
        store.scrubber.pinned = options.pinnedHour
        try? await Task.sleep(nanoseconds: 1_000_000_000)

        let scale = 2
        guard let bitmap = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: Int(frame.width) * scale,
            pixelsHigh: Int(frame.height) * scale,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        ) else { return "Couldn't create the picture." }
        bitmap.size = frame.size
        hosting.cacheDisplay(in: frame, to: bitmap)

        guard let png = bitmap.representation(using: .png, properties: [:]) else { return "Couldn't encode the picture." }
        do {
            try png.write(to: options.output)
            return nil
        } catch {
            return "Couldn't write \(options.output.path): \(error.localizedDescription)"
        }
    }
}
