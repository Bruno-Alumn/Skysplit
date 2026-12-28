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
    /// Focuses a single model against consensus on the chart (e.g. `ecmwf_ifs025`, `gfs_seamless`).
    var focusedModelID: String?
    /// Focuses a day in Days Ahead (0 = Today, 1 = Tomorrow, ..., 6 = Day 6).
    var selectedDay: Int?
    /// Expands a day inline inside Days Ahead to show its multi-model envelope sparkline.
    var expandedDay: Int?
    /// Expands the 48-hour barometric pressure history chart inside Atmosphere & Solar.
    var showPressureChart = false
    /// Renders only the Atmosphere & Solar card at popover width for crisp visual QA snapshots.
    var atmosphereOnly = false
    /// Injects a realistic 48-hour pressure drop with storm-front markers for visual QA.
    var hasPressureFrontDemo = false
    var tab: PopoverTab?
    /// Fills the Accuracy tab with made-up checks, as it takes days to get real ones.
    var hasAccuracyDemo = false
    /// Pins a specific day index on the Accuracy History trend chart to showcase the scrubbed tooltip.
    var accuracyScrubIndex: Int?
    /// Injects approaching-rain nowcast state (and synthetic forecast radar frames when needed) for visual QA.
    var hasNowcastDemo = false
    /// Injects a calm minimalist official + consensus severe-weather advisory strip for visual QA.
    var hasAdvisoryDemo = false
    /// Seeds multiple saved cities with cached glances (and header dots) for visual QA.
    var hasCitiesDemo = false
    /// Selects a specific outdoor preset (e.g. `STARGAZING`, `RUNNING`, `CUSTOM`) for visual QA.
    var outdoorPreset: OutdoorPreset?
    /// Expands the Freshness & Cache diagnostics card in the footer for visual QA.
    var hasDiagnosticsDemo = false
    /// Enables accuracy-weighted consensus toggle for visual QA.
    var isAccuracyWeighted = false
    /// Seeds a realistic live AEMET model curve for Spanish-city visual QA without requiring an API key on disk.
    var hasAEMETDemo = false
    /// Forces the Spain inline AEMET key-needed CTA for visual QA snapshots.
    var hasAEMETNeedsKeyDemo = false
    /// Draws the window of Tailscale Sync with made-up devices, instead of the popover.
    var syncDemo: TailscaleSyncService.Demo?
    /// Shows the city search with this text typed in, instead of the forecast.
    var searchQuery: String?
    /// Renders the minimalist PNG forecast share card instead of the popover (for visual QA).
    var isShareCard = false
    /// Renders a deterministic stress-test PNG share card (long city name, negative/double-digit temps, rain + model split).
    var isShareStress = false
    /// Seeds a deterministic offline top-of-feed stress fixture (long city `2 of 7`, sub-zero temps, advisory, rain approaching, split & outdoor window).
    var hasHeroStressDemo = false
    /// Seeds a deterministic offline extreme Imperial + 12h clock stress fixture (`−18°F`..`104°F`, `29.92 inHg`, `0.85 in`, `42 mph`, `12:00 PM`).
    var hasImperialStressDemo = false
    /// Taller than the popover, to show what would need scrolling.
    var height: CGFloat?
    var isDark = false
    /// Switches units to °F, mph, in, inHg, and 12-hour clock for imperial visual QA.
    var isImperial = false
    /// Simulates macOS Increase Contrast display accessibility for visual QA.
    var increaseContrast = false
    /// Forces offline/failed-fetch Models state (or offline City Search error when combined with `--search`).
    var hasOfflineDemo = false
    /// Forces offline cached-fallback Models state with the stale banner above the forecast.
    var hasOfflineStaleDemo = false
    /// Forces the Accuracy warming / 0-checks empty state for visual QA.
    var hasAccuracyEmptyDemo = false
    /// Forces the Radar load-failure overlay state for visual QA.
    var hasRadarErrorDemo = false
    /// Forces a deterministic Radar storm-motion bearing in degrees (`0 = N`, `45 = NE`, `315 = NW`) for visual QA.
    var demoStormBearingDegrees: Double?
    /// Forces the Radar storm-motion vector off (`nil`) for unobstructed default-ring visual QA.
    var forceNoStormDemo = false
    /// Forces a deterministic surface-wind "from" direction in degrees (`180` = S wind pointing due North) for visual QA.
    var demoWindFromDegrees: Double?
    /// Highlights deterministic keyboard focus rings for visual QA (`--focus-demo` or `--focus-demo <preset>`).
    var focusDemo: String?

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
        focusedModelID = value(of: "--focus-model")
        selectedDay = value(of: "--day").flatMap { Int($0) }
        expandedDay = value(of: "--expand-day").flatMap { Int($0) }
        showPressureChart = arguments.contains("--pressure-chart")
        atmosphereOnly = arguments.contains("--atmosphere-only")
        hasPressureFrontDemo = arguments.contains("--pressure-front-demo")
        tab = value(of: "--tab").flatMap(PopoverTab.init(rawValue:))
        hasAccuracyDemo = arguments.contains("--accuracy-demo")
        accuracyScrubIndex = value(of: "--accuracy-scrub").flatMap { Int($0) }
        hasNowcastDemo = arguments.contains("--nowcast-demo")
        hasAdvisoryDemo = arguments.contains("--advisory-demo")
        hasCitiesDemo = arguments.contains("--cities-demo")
        outdoorPreset = value(of: "--outdoor-preset").map(OutdoorPreset.fromWireId)
        hasDiagnosticsDemo = arguments.contains("--diagnostics-demo")
        isAccuracyWeighted = arguments.contains("--weighted")
        hasAEMETDemo = arguments.contains("--aemet-demo")
        hasAEMETNeedsKeyDemo = arguments.contains("--aemet-needs-key-demo")
        if arguments.contains("--sync-demo") {
            syncDemo = value(of: "--sync-demo").flatMap(TailscaleSyncService.Demo.init(rawValue:)) ?? .blank
        }
        searchQuery = value(of: "--search")
        isShareCard = arguments.contains("--share-card")
        isShareStress = arguments.contains("--share-stress")
        hasHeroStressDemo = arguments.contains("--hero-stress-demo")
        hasImperialStressDemo = arguments.contains("--imperial-stress")
        height = value(of: "--height").flatMap { Double($0) }.map { CGFloat($0) }
        isDark = arguments.contains("--dark")
        isImperial = arguments.contains("--imperial") || hasImperialStressDemo
        increaseContrast = arguments.contains("--increase-contrast")
        hasOfflineDemo = arguments.contains("--offline-demo")
        hasOfflineStaleDemo = arguments.contains("--offline-stale-demo")
        hasAccuracyEmptyDemo = arguments.contains("--accuracy-empty-demo")
        hasRadarErrorDemo = arguments.contains("--radar-error-demo")
        demoStormBearingDegrees = value(of: "--storm-bearing").flatMap(Double.init)
        forceNoStormDemo = arguments.contains("--no-storm-demo")
        demoWindFromDegrees = value(of: "--wind-from").flatMap(Double.init)
        if arguments.contains("--focus-demo") {
            let candidate = value(of: "--focus-demo")
            if let candidate, !candidate.hasPrefix("--") {
                focusDemo = candidate
            } else {
                focusDemo = "auto"
            }
        }
    }
}

/// Controls are drawn as they are in the window that is in use, rather than grayed out.
private final class SnapshotWindow: NSWindow {
    override var isKeyWindow: Bool { true }
    override var isMainWindow: Bool { true }
}

@MainActor
enum Snapshot {
    static func run(_ options: SnapshotOptions) {
        // Neither the preferences, the cache nor the history of the real app are touched.
        let preferences = Preferences(defaults: MemoryDefaults())
        let demo = options.hasAccuracyDemo
            ? FileManager.default.temporaryDirectory.appendingPathComponent("SkysplitBar-demo-\(UUID().uuidString)")
            : nil
        let accuracy = AccuracyStore(directory: demo)
        let store = WeatherStore(
            preferences: preferences,
            cache: ForecastCache(directory: nil),
            aemetMunicipalities: AEMETMunicipalityCache(file: nil),
            accuracy: accuracy
        )
        if let metric = options.metric { store.metric = metric }
        if let stepHours = options.stepHours { store.stepHours = stepHours }
        if let tab = options.tab { store.tab = tab }
        if let preset = options.outdoorPreset { store.outdoorPreset = preset }
        if options.hasDiagnosticsDemo { store.showDiagnostics = true }
        if options.isAccuracyWeighted { store.weightConsensusByAccuracy = true }
        if options.isImperial {
            store.temperatureUnit = .fahrenheit
            store.windUnit = .mph
            store.precipitationUnit = .inches
            store.pressureUnit = .inHg
            store.clockFormat = .h12
        }

        if options.isShareStress {
            let snapshot = makeShareStressSnapshot(
                metric: options.metric ?? .temperature,
                isImperial: options.isImperial
            )
            if let png = ShareCardRenderer.renderPNGData(snapshot, isDark: options.isDark) {
                do {
                    try png.write(to: options.output)
                    print("Wrote \(options.output.path)")
                    exit(0)
                } catch {
                    FileHandle.standardError.write(Data("Couldn't write \(options.output.path): \(error.localizedDescription)\n".utf8))
                    exit(1)
                }
            } else {
                FileHandle.standardError.write(Data("Couldn't render stress share card.\n".utf8))
                exit(1)
            }
        }

        if let syncDemo = options.syncDemo {
            Task {
                // Neither the network nor what is saved are touched.
                let sync = TailscaleSyncService(
                    store: store, preferences: preferences, secrets: MemorySecretStore(), isLive: false
                )
                sync.loadDemo(syncDemo)
                let a11yOverride: DisplayAccessibility? = options.increaseContrast
                    ? DisplayAccessibility(reduceTransparency: true, increaseContrast: true)
                    : nil
                let focusTargets = resolvedFocusDemoTargets(for: options)
                let view = NSHostingView(
                    rootView: TailscaleSyncView(service: sync)
                        .background(Color(nsColor: .windowBackgroundColor))
                        .environment(\.displayAccessibility, a11yOverride)
                        .environment(\.focusDemoTargets, focusTargets)
                        .environment(\.controlActiveState, .key)
                )
                let frame = NSRect(origin: .zero, size: TailscaleSyncView.size)
                view.frame = frame
                let window = SnapshotWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
                window.appearance = NSAppearance(named: options.isDark ? .darkAqua : .aqua)
                window.backgroundColor = .windowBackgroundColor
                window.contentView = view
                view.layoutSubtreeIfNeeded()
                try? await Task.sleep(nanoseconds: 800_000_000)
                if let failure = write(view, frame: frame, to: options.output) {
                    FileHandle.standardError.write(Data("\(failure)\n".utf8))
                    exit(1)
                }
                print("Wrote \(options.output.path)")
                exit(0)
            }
            return
        }

        Task {
            var failure: String?
            if options.hasImperialStressDemo {
                seedImperialStressDemo(into: store, accuracy: demo != nil ? accuracy : nil)
            } else if options.hasHeroStressDemo {
                seedHeroStressDemo(into: store)
            } else if let name = options.cityName {
                if case let .success(cities) = await store.searchCities(name), let city = cities.first {
                    if demo != nil {
                        let key = AccuracyStore.key(latitude: city.latitude, longitude: city.longitude)
                        accuracy.write(demoHistory(), for: key)
                        store.seedDemoAccuracyMeshStatus(
                            peerName: "oppo-find-n5",
                            cityCount: 3,
                            syncedAt: Date().addingTimeInterval(-140)
                        )
                    }
                    store.select(city)
                } else {
                    failure = "No city found for \"\(name)\"."
                }
            } else {
                store.start()
            }

            if failure == nil, !options.hasHeroStressDemo, !options.hasImperialStressDemo, await !waitForForecasts(store) {
                failure = "No forecast after 40 seconds."
            }
            if failure == nil {
                if let summary = store.summary {
                    print("Menu bar: \(summary.symbolName) \(summary.menuBarTitle(store.formatter, style: store.menuBarStyle))")
                }
                if options.isShareCard {
                    if options.hasAEMETDemo {
                        seedDemoAEMETIfNeeded(into: store)
                    }
                    if let day = options.selectedDay { store.toggleDaySelection(at: day) }
                    if let expanded = options.expandedDay, store.days.indices.contains(expanded) {
                        store.expandedDayIndex = expanded
                    }
                    if options.showPressureChart || options.hasPressureFrontDemo {
                        store.showPressureChart = true
                    }
                    if options.hasPressureFrontDemo {
                        store.demoPressureHistory = makeDemoPressureFrontHistory(start: store.comparison?.grid.start ?? Date())
                    }
                    if let snapshot = store.buildShareCardSnapshot(),
                       let png = ShareCardRenderer.renderPNGData(snapshot, isDark: options.isDark) {
                        do {
                            try png.write(to: options.output)
                        } catch {
                            failure = "Couldn't write \(options.output.path): \(error.localizedDescription)"
                        }
                    } else {
                        failure = "Couldn't render share card."
                    }
                } else {
                    failure = await render(store, options)
                }
            }
            if let demo { try? FileManager.default.removeItem(at: demo) }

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
            if store.city != nil, !store.isRefreshing, store.comparison != nil || store.failure != nil {
                // Give optional air quality a brief moment to settle if still in flight.
                if store.showAirQuality, store.airQuality == nil {
                    for _ in 0..<30 {
                        if store.airQuality != nil { break }
                        try? await Task.sleep(nanoseconds: 100_000_000)
                    }
                }
                return true
            }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    /// Three weeks of checks with organic multi-day synoptic drift and realistic model variance
    /// (matching iOS's organic trend curves without mechanical day-to-day sawtooth).
    private static func demoHistory(now: Date = Date()) -> AccuracyHistory {
        let models: [(id: String, temperature: Double, warm: Double, misses: Int, alarms: Int, wind: Double, windy: Double)] = [
            ("ecmwf_ifs025", 0.65, 0.1, 0, 1, 0.75, 0.2),
            ("icon_seamless", 1.0, -0.7, 1, 0, 0.95, 0.1),
            ("metno", 1.05, 0.0, 1, 1, 1.1, -0.2),
            ("meteofrance_seamless", 1.15, 0.2, 1, 1, 1.05, 0.3),
            ("gfs_seamless", 1.35, 0.9, 0, 3, 1.6, 1.3),
        ]
        let today = AccuracyEngine.day(of: now)
        var history = AccuracyHistory()
        for (mIdx, model) in models.enumerated() {
            for day in 0..<21 {
                // Smooth multi-day synoptic drift & low-frequency meteorological waves (no odd/even sawtooth).
                let progress = Double(20 - day) / 20.0
                let d = Double(day)
                let tempDrift: Double
                let windDrift: Double
                switch mIdx {
                case 0:
                    // ECMWF improving steadily with a gentle mid-window swell
                    tempDrift = -0.18 * progress + 0.06 * sin(d * 0.35)
                    windDrift = -0.12 * progress + 0.05 * cos(d * 0.29)
                case 1:
                    // ICON steady with mild synoptic oscillation
                    tempDrift = -0.04 * progress + 0.07 * sin(d * 0.41 + 0.6)
                    windDrift = -0.03 * progress + 0.06 * sin(d * 0.36 + 0.9)
                case 2:
                    // MET No gradual tightening over the second half of the window
                    tempDrift = -0.07 * progress + 0.08 * sin(d * 0.37 + 1.3)
                    windDrift = -0.05 * progress + 0.07 * cos(d * 0.33 + 0.5)
                case 3:
                    // M-France smooth multi-day wave across frontal passages
                    tempDrift = 0.12 * cos(d * 0.31) + 0.04 * sin(d * 0.56)
                    windDrift = 0.09 * cos(d * 0.34 + 0.4)
                default:
                    // GFS drifting slightly softer with realistic convective variance
                    tempDrift = 0.19 * progress - 0.08 + 0.08 * sin(d * 0.44 + 0.3)
                    windDrift = 0.14 * progress - 0.06 + 0.08 * cos(d * 0.40)
                }
                for (index, lead) in AccuracyEngine.leadHours.enumerated() {
                    let count = 10
                    let factor = 1 + 0.18 * Double(index)
                    // Occasional 24h-lead rain miss during synoptic front windows rather than alternating every day.
                    let inFrontWindow = (6...8).contains(day) || (14...15).contains(day)
                    let frontMiss = (index == 2 && inFrontWindow && (mIdx == 1 || mIdx == 3 || mIdx == 4)) ? 1 : 0
                    let misses = model.misses + frontMiss
                    let alarms = model.alarms
                    let dayTempErr = max(0.25, model.temperature + tempDrift)
                    let dayWindErr = max(0.3, model.wind + windDrift)
                    history.buckets.append(AccuracyBucket(
                        modelID: model.id,
                        day: today - day,
                        leadHours: lead,
                        sampleCount: count,
                        temperatureCount: count,
                        temperatureErrorSum: dayTempErr * factor * Double(count),
                        windCount: count,
                        windErrorSum: dayWindErr * factor * Double(count),
                        rainCount: count,
                        rainHits: max(0, count - misses - alarms),
                        temperatureBiasSum: model.warm * Double(count),
                        windBiasSum: model.windy * Double(count),
                        rainFalseAlarms: alarms
                    ))
                }
            }
        }
        // One model that has only just been added.
        history.buckets.append(AccuracyBucket(
            modelID: "gem_seamless", day: today, leadHours: 6, sampleCount: 3,
            temperatureCount: 3, temperatureErrorSum: 3.6, windCount: 3, windErrorSum: 3.0, rainCount: 3, rainHits: 2
        ))
        return history
    }

    /// The radar is made of many pictures, which come one by one.
    private static func waitForRadar(_ radar: RadarStore) async {
        for _ in 0..<250 {
            if radar.hasFailed || (radar.timeline != nil && radar.isIdle) { return }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
    }

    /// - Returns: what went wrong, if anything.
    private static func render(_ store: WeatherStore, _ options: SnapshotOptions) async -> String? {
        let defaultHeight: CGFloat = {
            if options.atmosphereOnly {
                return (options.showPressureChart || options.hasPressureFrontDemo) ? 556 : 416
            }
            return Theme.popoverSize.height
        }()
        let size = CGSize(width: Theme.popoverSize.width, height: options.height ?? defaultHeight)
        let frame = NSRect(origin: .zero, size: size)
        // The popover brings its own background, which a bare view doesn't have.
        let background = options.isDark ? Color(hex: 0x121417) : Color(hex: 0xF4F5F7)
        if options.hasCitiesDemo {
            seedCitiesDemo(into: store)
        }
        let a11yOverride: DisplayAccessibility? = options.increaseContrast
            ? DisplayAccessibility(reduceTransparency: true, increaseContrast: true)
            : nil
        let focusTargets = resolvedFocusDemoTargets(for: options)
        let searchHighlightIndex: Int? = {
            guard let query = options.searchQuery, options.focusDemo != nil else { return nil }
            if !query.isEmpty { return 0 }
            return nil
        }()
        if options.searchQuery != nil, options.hasOfflineDemo {
            store.demoSearchFailure = .offline
        }
        if options.hasRadarErrorDemo {
            store.radar.seedDemoFailure()
        }
        if let windFrom = options.demoWindFromDegrees, windFrom.isFinite {
            store.demoWindOverride = (direction: positiveRemainder(windFrom, 360.0), speed: 6.8)
        }
        if options.atmosphereOnly {
            if options.showPressureChart || options.hasPressureFrontDemo {
                store.showPressureChart = true
            }
            if options.hasPressureFrontDemo {
                store.demoPressureHistory = makeDemoPressureFrontHistory(start: store.comparison?.grid.start ?? Date())
            }
        }
        let hosting: NSView
        if let query = options.searchQuery {
            hosting = NSHostingView(
                rootView: CitySearchView(
                    store: store,
                    isPresented: .constant(true),
                    query: query,
                    initialHighlightedIndex: searchHighlightIndex,
                    autoFocus: false
                )
                    .frame(width: size.width, height: size.height)
                    .background(background)
                    .environment(\.displayAccessibility, a11yOverride)
                    .environment(\.focusDemoTargets, focusTargets)
                    .environment(\.controlActiveState, .key)
            )
        } else if options.atmosphereOnly, let comparison = store.comparison {
            hosting = NSHostingView(
                rootView: VStack(spacing: 0) {
                    AtmosphereSolarSection(
                        store: store,
                        scrubber: store.scrubber,
                        comparison: comparison
                    )
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, Theme.margin)
                .padding(.vertical, 12)
                .frame(width: size.width, height: size.height, alignment: .top)
                .background(background)
                .environment(\.displayAccessibility, a11yOverride)
                .environment(\.focusDemoTargets, focusTargets)
                .environment(\.controlActiveState, .key)
            )
        } else {
            hosting = NSHostingView(
                rootView: PopoverView(
                    store: store,
                    // Nothing is asked to GitHub, and the login items are left alone.
                    updates: UpdateChecker(preferences: Preferences(defaults: MemoryDefaults()), isAutomatic: false),
                    loginItem: LoginItem(isAvailable: false),
                    height: size.height
                )
                .background(background)
                .environment(\.displayAccessibility, a11yOverride)
                .environment(\.focusDemoTargets, focusTargets)
                .environment(\.controlActiveState, .key)
            )
        }
        hosting.frame = frame

        let window = SnapshotWindow(contentRect: frame, styleMask: [.borderless], backing: .buffered, defer: false)
        window.appearance = NSAppearance(named: options.isDark ? .darkAqua : .aqua)
        window.backgroundColor = .windowBackgroundColor
        window.contentView = hosting
        hosting.layoutSubtreeIfNeeded()
        store.isPopoverOpen = true
        // Lets SwiftUI settle. The day or hour is selected once the matrix is there, so that it scrolls like after a click.
        try? await Task.sleep(nanoseconds: 500_000_000)
        if let day = options.selectedDay { store.toggleDaySelection(at: day) }
        if let expanded = options.expandedDay, store.days.indices.contains(expanded) {
            store.expandedDayIndex = expanded
        }
        if options.showPressureChart || options.hasPressureFrontDemo {
            store.showPressureChart = true
        }
        if options.hasPressureFrontDemo {
            store.demoPressureHistory = makeDemoPressureFrontHistory(start: store.comparison?.grid.start ?? Date())
        }
        if options.hasNowcastDemo {
            store.demoRainNowcast = RainNowcast(
                start: Date().addingTimeInterval(35 * 60),
                minutesUntilStart: 35,
                peakRateMmH: 2.4,
                intensityTier: .moderate,
                rainyModels: 4,
                totalModels: 5,
                source: .radarAndModels
            )
        }
        if options.hasAdvisoryDemo {
            let now = Date()
            let fmt = store.formatter
            let lbl = store.timeLabels
            let windExpiry = lbl.time(now.addingTimeInterval(6 * 3600))
            let rainTime = lbl.time(now.addingTimeInterval(3 * 3600))
            store.demoAdvisories = [
                WeatherAdvisory(
                    id: "demo:official:wind",
                    kind: .official,
                    severity: .severe,
                    title: "Wind Advisory",
                    summary: "Gusts up to \(fmt.detailed(82.0 / 3.6, metric: .wind)) expected along exposed ridges · Until \(windExpiry)",
                    description: "Official meteorological service advisory for strong afternoon gusts. Expect difficult travel for high-profile vehicles.",
                    source: "NWS",
                    onset: now,
                    expires: now.addingTimeInterval(6 * 3600),
                    peakHourIndex: nil,
                    isOfficial: true
                ),
                WeatherAdvisory(
                    id: "demo:consensus:rain",
                    kind: .heavyRain,
                    severity: .severe,
                    title: "Heavy precipitation",
                    summary: "Up to \(fmt.precipitationRate(11.4)) around \(rainTime) · 5/5 models",
                    description: "Multi-model consensus indicates intense precipitation near \(rainTime).",
                    source: "Consensus",
                    onset: now.addingTimeInterval(3 * 3600),
                    expires: now.addingTimeInterval(8 * 3600),
                    peakHourIndex: 3,
                    isOfficial: false
                ),
            ]
        }
        if options.hasAEMETDemo {
            seedDemoAEMETIfNeeded(into: store)
        } else if options.hasAEMETNeedsKeyDemo {
            store.seedDemoAEMETNeedsKey()
        }
        if options.hasOfflineDemo && options.searchQuery == nil {
            store.seedDemoOffline(keepStaleCache: false)
        } else if options.hasOfflineStaleDemo && options.searchQuery == nil {
            store.seedDemoOffline(keepStaleCache: true)
        }
        if options.hasAccuracyEmptyDemo {
            store.seedDemoEmptyAccuracy()
        }
        if options.hasRadarErrorDemo {
            store.radar.seedDemoFailure()
        }
        store.demoAccuracyScrubIndex = options.accuracyScrubIndex
        store.scrubber.pinned = options.pinnedHour
        store.scrubber.pinnedModelID = options.focusedModelID
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        if store.tab == .radar, options.searchQuery == nil {
            await waitForRadar(store.radar)
            if options.hasNowcastDemo {
                store.radar.injectNowcastDemoFramesIfNeeded()
                store.radar.injectStormTrackDemoIfNeeded()
            }
            if options.forceNoStormDemo {
                store.radar.clearDemoStormTrack()
            } else if let bearing = options.demoStormBearingDegrees {
                store.radar.setDemoStormTrack(bearingToDegrees: bearing)
            }
            if options.hasNowcastDemo || options.forceNoStormDemo || options.demoStormBearingDegrees != nil {
                try? await Task.sleep(nanoseconds: 350_000_000)
            }
            try? await Task.sleep(nanoseconds: 500_000_000)
        }

        return write(hosting, frame: frame, to: options.output)
    }

    private static func resolvedFocusDemoTargets(for options: SnapshotOptions) -> Set<FocusDemoTarget> {
        guard let raw = options.focusDemo else { return [] }
        let preset = raw.lowercased()
        switch preset {
        case "auto":
            if options.syncDemo != nil {
                return [
                    .syncEnableToggle,
                    .syncCopyEndpoint,
                    .syncPassphraseField,
                    .syncAemetKeyReveal,
                    .syncAPIKeysToggle,
                    .syncFirstPeer,
                    .syncAddPeerField,
                ]
            }
            if let query = options.searchQuery {
                if query.isEmpty {
                    return [.searchField, .searchDone, .searchCurrentLocation, .searchFirstSavedRow, .searchRemoveCity]
                }
                return [.searchField, .searchClear, .searchDone, .searchFirstResultRow]
            }
            if options.hasDiagnosticsDemo {
                return [.tabModels, .diagnosticsToggle, .diagnosticsRefresh]
            }
            switch options.tab ?? .models {
            case .models:
                if options.atmosphereOnly {
                    return (options.showPressureChart || options.hasPressureFrontDemo)
                        ? [.pressureToggle, .pressureChart, .aqiScaleToggle]
                        : [.solarArc, .pressureToggle, .aqiScaleToggle]
                }
                if options.showPressureChart || options.hasPressureFrontDemo {
                    return [.solarArc, .pressureToggle, .pressureChart, .aqiScaleToggle]
                }
                if options.hasAEMETNeedsKeyDemo {
                    return [.headerRefresh, .tabModels, .modelLegendFirst, .aemetKeyNotice]
                }
                return [
                    options.hasCitiesDemo ? .cityPagerNext : .headerRefresh,
                    .tabModels,
                    .modelLegendFirst,
                ]
            case .radar:
                if options.hasRadarErrorDemo {
                    return [.tabRadar, .radarRetry]
                }
                return [.headerCityMenu, .tabRadar, .radarWindToggle, .radarZoomIn, .radarPlay, .radarScrubber, .radarSpeed]
            case .accuracy:
                return [.accuracySegment, .accuracyExport, .accuracyWeightedToggle, .accuracyTrendChart]
            }
        case "header":
            return [options.hasCitiesDemo ? .cityPagerNext : .headerRefresh, .headerCityMenu]
        case "tabs":
            switch options.tab ?? .models {
            case .models: return [.tabModels, .metricSegment]
            case .radar: return [.tabRadar]
            case .accuracy: return [.tabAccuracy]
            }
        case "diagnostics":
            return [.diagnosticsToggle, .diagnosticsRefresh]
        case "search":
            if let query = options.searchQuery, !query.isEmpty {
                return [.searchField, .searchClear, .searchDone, .searchFirstResultRow]
            }
            return [.searchField, .searchDone, .searchCurrentLocation, .searchFirstSavedRow, .searchRemoveCity]
        case "radar":
            if options.hasRadarErrorDemo {
                return [.radarRetry]
            }
            return [.radarWindToggle, .radarZoomIn, .radarPlay, .radarScrubber, .radarSpeed]
        case "accuracy":
            return [.accuracySegment, .accuracyExport, .accuracyWeightedToggle, .accuracyTrendChart]
        case "lower", "models-lower":
            return [.dailyRowFirst, .dailyFocusChart, .rainStrips, .matrixStep, .matrixModelFirst, .matrixGrid]
        case "solar", "atmosphere":
            return [.solarArc, .pressureToggle, .pressureChart, .aqiScaleToggle]
        case "sync":
            return [
                .syncEnableToggle,
                .syncCopyEndpoint,
                .syncPassphraseField,
                .syncAemetKeyReveal,
                .syncAPIKeysToggle,
                .syncFirstPeer,
                .syncAddPeerField,
            ]
        default:
            let tokens = raw.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            let parsed = Set(tokens.compactMap(FocusDemoTarget.init(rawValue:)))
            return parsed.isEmpty ? [.tabModels] : parsed
        }
    }

    /// Deterministic 7-model stress fixture exercising long multi-word city titles, negative & double-digit
    /// temperatures (−14.2° to +14°), active rain agreement, and wide model divergence callouts.
    private static func makeShareStressSnapshot(metric: Metric, isImperial: Bool) -> ShareCardSnapshot {
        let start = Date(timeIntervalSince1970: 1_798_444_800) // Mon Dec 28, 2026 08:00 UTC
        let city = City(
            id: 3110044,
            name: "San Sebastián de los Reyes",
            region: "Community of Madrid",
            country: "Spain",
            countryCode: "ES",
            latitude: 40.5564,
            longitude: -3.6273,
            timeZoneID: "Europe/Madrid"
        )
        let models = WeatherModel.catalog
        let grid = TimeGrid(start: start, size: 48)
        let baseOffsets: [Double] = [-2.2, -1.6, -0.7, 0.0, 0.8, 1.5, 2.4]
        var samples: [String: [HourlySample?]] = [:]
        for (mIdx, model) in models.enumerated() {
            var rows: [HourlySample?] = []
            rows.reserveCapacity(48)
            for h in 0..<48 {
                let t = Double(h)
                // Cold sub-zero morning (−12°, models down to −14.2°) warming to +14° on day 2 with a major frontal split
                let wave = 0.5 - 0.5 * cos(t * .pi / 12.0) // 0 at 0h/24h, 1 at 12h/36h
                let trend = 0.32 * t
                let diurnal = -12.0 + 11.5 * wave + trend
                let frontSplit = (h >= 24 && h <= 38)
                    ? Double(mIdx - 3) * 1.45 * sin(Double(h - 24) * .pi / 14.0)
                    : 0.0
                let temp = diurnal + baseOffsets[mIdx % baseOffsets.count] + frontSplit
                let rain: Double = {
                    guard mIdx < 5 else { return 0.0 } // 5/7 models see rain in next 12 h
                    if (4...11).contains(h) {
                        return max(0, 2.6 * sin(Double(h - 3) * .pi / 9.0) + Double(mIdx) * 0.35)
                    }
                    if (26...33).contains(h) {
                        return max(0, 3.8 * sin(Double(h - 25) * .pi / 9.0) + Double(mIdx % 3) * 0.6)
                    }
                    return 0.0
                }()
                let wind = max(1.0, 5.5 + 4.8 * sin(t * 0.22) + Double(mIdx) * 0.65)
                let gusts = wind * 1.75
                let clouds = min(100, max(5, 65.0 + 25.0 * sin(t * 0.19)))
                rows.append(HourlySample(
                    temperature: temp,
                    windSpeed: wind,
                    windGusts: gusts,
                    windDirection: 245,
                    precipitation: rain,
                    precipitationProbability: rain > 0 ? 80 : 15,
                    cloudCover: clouds
                ))
            }
            samples[model.id] = rows
        }
        let comparison = Comparison(grid: grid, modelIDs: models.map(\.id), samples: samples)
        let formatter = isImperial
            ? UnitFormatter(temperature: .fahrenheit, wind: .mph, precipitation: .inches, pressure: .inHg)
            : UnitFormatter(temperature: .celsius, wind: .kmh, precipitation: .mm, pressure: .hpa)
        let labels = TimeLabels(
            timeZone: TimeZone(identifier: "Europe/Madrid") ?? .current,
            clockFormat: isImperial ? .h12 : .h24
        )
        let summary = ConsensusSummary(comparison: comparison, isDaylight: true)
        let biggestSplit = ConsensusEngine.biggestSplit(in: comparison, metric: metric)
        return ShareCardSnapshot.build(
            city: city,
            comparison: comparison,
            summary: summary,
            metric: metric,
            formatter: formatter,
            timeLabels: labels,
            biggestSplit: biggestSplit,
            updatedAt: start
        )
    }

    private static func seedDemoAEMETIfNeeded(into store: WeatherStore) {
        guard let comp = store.comparison else { return }
        let now = Date()
        let points: [ForecastPoint] = comp.grid.indices.compactMap { i in
            let t = comp.grid.time(at: i)
            let consensus = comp.consensus[i]
            let baseTemp = consensus[.temperature]?.median
            let baseWind = consensus[.wind]?.median
            let baseRain = consensus[.rain]?.median ?? 0.0
            let baseClouds = consensus[.clouds]?.median
            let tempOffset = sin(Double(i) * 0.35) * 0.9 - 0.3
            let temp = baseTemp.map { $0 + tempOffset }
            return ForecastPoint(
                time: t,
                temperature: temp,
                apparentTemperature: temp,
                humidity: consensus.humidity,
                windSpeed: baseWind.map { max(0, $0 * 1.05) },
                windGusts: consensus.windGusts?.median,
                windDirection: consensus.windDirection,
                precipitation: baseRain,
                precipitationHours: 1,
                precipitationProbability: consensus.precipitationProbability,
                cloudCover: baseClouds,
                weatherCode: baseRain > 0.1 ? 61 : ((baseClouds ?? 0) > 65 ? 3 : 1)
            )
        }
        if !points.isEmpty {
            store.seedDemoAEMETForecast(ModelForecast(modelID: WeatherModel.aemet.id, fetchedAt: now, points: points))
        }
    }

    private static func makeDemoPressureFrontHistory(start: Date) -> PressureHistory48h {
        var points: [PressureHistoryPoint] = []
        for h in 0..<48 {
            let t = start.addingTimeInterval(Double(h) * 3600)
            let median: Double
            if h < 14 {
                median = 1018.5 - Double(h) * 0.25
            } else if h < 22 {
                // Rapid storm-front drop (~ -6.4 hPa / 3h around h=19)
                median = 1015.0 - Double(h - 14) * 2.15
            } else if h < 30 {
                median = 997.8 + Double(h - 22) * 0.9
            } else {
                median = 1005.0 + Double(h - 30) * 0.55
            }
            let spread = h >= 14 && h <= 26 ? 2.4 : 0.9
            points.append(
                PressureHistoryPoint(
                    hourIndex: h,
                    time: t,
                    medianHpa: median,
                    minHpa: median - spread * 0.5,
                    maxHpa: median + spread * 0.5,
                    modelCount: 5,
                    delta3hHpa: h >= 3 ? median - points[h - 3].medianHpa : nil
                )
            )
        }
        let markerIdx = 19
        let marker = PressureFrontMarker(
            hourIndex: markerIdx,
            time: points[markerIdx].time,
            pressureHpa: points[markerIdx].medianHpa,
            dropHpa: -6.4,
            windowHours: 3,
            isSevere: true,
            label: UnitFormatter().pressureFrontLabel(dropHpa: -6.4, windowHours: 3, isSevere: true)
        )
        return PressureHistory48h(
            points: points,
            minHpa: points.map(\.minHpa).min() ?? 996.0,
            maxHpa: points.map(\.maxHpa).max() ?? 1019.0,
            netChangeHpa: (points.last?.medianHpa ?? 1014.0) - (points.first?.medianHpa ?? 1018.5),
            frontMarkers: [marker]
        )
    }

    private static func seedCitiesDemo(into store: WeatherStore) {
        let now = Date()
        let currentHour = TimeGrid.starting(at: now, hours: 1).start
        let located = City.located(
            latitude: 38.722,
            longitude: -9.139,
            name: "Lisbon",
            region: "Lisbon",
            country: "Portugal",
            countryCode: "PT",
            timeZoneID: "Europe/Lisbon"
        )
        let london = City(
            id: 2643743,
            name: "London",
            region: "England",
            country: "United Kingdom",
            countryCode: "GB",
            latitude: 51.5085,
            longitude: -0.1257,
            timeZoneID: "Europe/London"
        )
        let tokyo = City(
            id: 1850147,
            name: "Tokyo",
            region: "Tokyo",
            country: "Japan",
            countryCode: "JP",
            latitude: 35.6895,
            longitude: 139.6917,
            timeZoneID: "Asia/Tokyo"
        )
        let zurich = City(
            id: 2657896,
            name: "Zurich",
            region: "Zurich",
            country: "Switzerland",
            countryCode: "CH",
            latitude: 47.3667,
            longitude: 8.55,
            timeZoneID: "Europe/Zurich"
        )
        let rouen = City(
            id: 2982652,
            name: "Rouen",
            region: "Normandy",
            country: "France",
            countryCode: "FR",
            latitude: 49.4431,
            longitude: 1.0993,
            timeZoneID: "Europe/Paris"
        )
        let orleans = City(
            id: 2989317,
            name: "Orléans",
            region: "Centre-Val de Loire",
            country: "France",
            countryCode: "FR",
            latitude: 47.9029,
            longitude: 1.9093,
            timeZoneID: "Europe/Paris"
        )
        let glances: [Int: CityGlance] = [
            located.id: CityGlance(
                temperature: Envelope(median: 16.9, min: 16.2, max: 17.4, count: 5),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 5),
                rainStart: nil,
                symbolName: "sun.max.fill",
                fetchedAt: now
            ),
            london.id: CityGlance(
                temperature: Envelope(median: 9.8, min: 8.4, max: 11.4, count: 5),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 4, totalModels: 5),
                rainStart: currentHour.addingTimeInterval(2 * 3600),
                symbolName: "cloud.rain.fill",
                fetchedAt: now
            ),
            tokyo.id: CityGlance(
                temperature: Envelope(median: 11.5, min: 11.0, max: 12.0, count: 5),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 5),
                rainStart: nil,
                symbolName: "moon.stars.fill",
                fetchedAt: now
            ),
            zurich.id: CityGlance(
                temperature: Envelope(median: 1.2, min: -1.5, max: 4.9, count: 5),
                confidence: .low,
                rainOutlook: RainAgreement(rainyModels: 3, totalModels: 5),
                rainStart: currentHour,
                symbolName: "cloud.snow.fill",
                fetchedAt: now.addingTimeInterval(-105 * 60)
            ),
            rouen.id: CityGlance(
                temperature: Envelope(median: 7.4, min: 6.8, max: 8.0, count: 5),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 1, totalModels: 5),
                rainStart: nil,
                symbolName: "cloud.sun.fill",
                fetchedAt: now
            ),
            orleans.id: CityGlance(
                temperature: Envelope(median: 8.9, min: 7.5, max: 10.6, count: 5),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 3, totalModels: 5),
                rainStart: currentHour.addingTimeInterval(3600),
                symbolName: "cloud.rain.fill",
                fetchedAt: now
            ),
        ]
        store.seedDemoCities([london, tokyo, zurich, rouen, orleans], glances: glances, located: located)
    }

    /// Deterministic offline extreme Imperial + 12h clock stress fixture:
    /// `"Minneapolis"` (`America/Chicago`, solar noon ~12:15 PM), `−18°F`..`104°F` crossing `32°F`,
    /// `29.92 inHg` current pressure (`29.50–30.15 inHg` 48h curve with steep front drop),
    /// `0.85 in` peak hourly rain, `42 mph` wind (`58 mph` gusts), and `Tue 11 AM–6 PM` Best Outdoor window.
    private static func seedImperialStressDemo(into store: WeatherStore, accuracy: AccuracyStore?) {
        // Mon Mar 2, 2026 18:00 UTC = Mon Mar 2, 2026 12:00 PM CST (America/Chicago; sunset ~6:02 PM so Tue 11 AM–6 PM is 100% daylight)
        let now = Date(timeIntervalSince1970: 1_772_474_400)
        let minneapolis = City(
            id: 5037649,
            name: "Minneapolis",
            region: "Minnesota",
            country: "United States",
            countryCode: "US",
            latitude: 44.9778,
            longitude: -93.2650,
            timeZoneID: "America/Chicago"
        )
        let located = City.located(
            latitude: 41.8781,
            longitude: -87.6298,
            name: "Chicago",
            region: "Illinois",
            country: "United States",
            countryCode: "US",
            timeZoneID: "America/Chicago"
        )
        let denver = City(
            id: 5419384, name: "Denver", region: "Colorado", country: "United States",
            countryCode: "US", latitude: 39.7392, longitude: -104.9903, timeZoneID: "America/Denver"
        )
        let phoenix = City(
            id: 5308655, name: "Phoenix", region: "Arizona", country: "United States",
            countryCode: "US", latitude: 33.4484, longitude: -112.0740, timeZoneID: "America/Phoenix"
        )
        let savedCities = [minneapolis, denver, phoenix]

        // 6 global models (US city — AEMET excluded automatically outside Spain)
        let models = WeatherModel.catalog.filter { $0.source != .aemet }
        // Offsets in °C around median so hour-0 median is −18°F (−27.78°C), spanning −21.6°F to −14.4°F
        let baseOffsetsC: [Double] = [-2.0, -1.3, -0.4, 0.4, 1.3, 2.0]
        var demoForecasts: [ModelForecast] = []
        demoForecasts.reserveCapacity(models.count)

        let minus18FInC = (-18.0 - 32.0) * 5.0 / 9.0   // -27.7778°C
        let plus104FInC = (104.0 - 32.0) * 5.0 / 9.0   // +40.0°C
        let outdoor72FInC = (72.0 - 32.0) * 5.0 / 9.0  // +22.2222°C
        let wind42MphInMs = 42.0 * 1609.344 / 3600.0   // 18.7757 m/s
        let gust58MphInMs = 58.0 * 1609.344 / 3600.0   // 25.9283 m/s
        let rain085InMm = 0.85 * 25.4                  // 21.59 mm

        for (mIdx, model) in models.enumerated() {
            var points: [ForecastPoint] = []
            points.reserveCapacity(168)
            let offsetC = baseOffsetsC[mIdx % baseOffsetsC.count]
            for h in 0..<168 {
                let time = now.addingTimeInterval(Double(h) * 3600)
                // Tue 11 AM–6 PM CST: h=23..29 (7 hours, inclusive) -> TimeLabels.range = "Tue 11 AM–6 PM"
                let isOutdoorWindow = (23...29).contains(h)
                let tempC: Double = {
                    if h == 0 {
                        return minus18FInC + offsetC
                    }
                    if isOutdoorWindow {
                        // Pleasant 72°F outdoor window with tight agreement
                        return outdoor72FInC + offsetC * 0.20
                    }
                    if h < 23 {
                        // Arctic cold front (−18°F at noon Mon) warming smoothly across 32°F (0°C) into Tue morning
                        let progress = Double(h) / 23.0
                        let base = minus18FInC + (outdoor72FInC - minus18FInC) * progress
                        // Wide model divergence around Tue 12 AM (h=12)
                        let split = (h >= 8 && h <= 16)
                            ? Double(mIdx - 2) * 2.1 * sin(Double(h - 7) * .pi / 10.0)
                            : 0.0
                        return base + offsetC * 0.65 + split
                    }
                    if h <= 47 {
                        // Extreme chinook heat surge peaking at 104°F (+40.0°C) on Wed morning/midday
                        let progress = Double(h - 29) / 18.0
                        let base = outdoor72FInC + (plus104FInC - outdoor72FInC) * progress
                        let split = (h >= 38 && h <= 46)
                            ? Double(mIdx - 2) * 1.9 * sin(Double(h - 37) * .pi / 10.0)
                            : 0.0
                        return base + offsetC * 0.65 + split
                    }
                    // Days 3–7: alternate between extreme hot (104°F) and extreme arctic (−18°F) to stress every DailyOutlook row
                    let dayOffset = h / 24
                    let hourInDay = h % 24
                    let diurnal = 0.5 - 0.5 * cos(Double(hourInDay) * .pi / 12.0)
                    switch dayOffset {
                    case 2:
                        return 12.0 + (plus104FInC - 12.0) * diurnal + offsetC * 0.5
                    case 3:
                        return minus18FInC + (5.0 - minus18FInC) * diurnal + offsetC * 0.6
                    case 4:
                        return -15.0 + 30.0 * diurnal + offsetC * 0.5
                    case 5:
                        return 15.0 + (plus104FInC - 15.0) * diurnal + offsetC * 0.4
                    default:
                        return minus18FInC + 20.0 * diurnal + offsetC * 0.5
                    }
                }()

                let rainMm: Double = {
                    if isOutdoorWindow { return 0.0 }
                    switch h {
                    case 2: return mIdx < 5 ? 2.54 + Double(mIdx) * 0.5 : 0.0       // ~0.10 in
                    case 3: return mIdx < 5 ? 6.35 + Double(mIdx) * 0.8 : 0.0       // ~0.25 in
                    case 4: return mIdx < 5 ? rain085InMm + Double(mIdx) * 1.5 - 2.25 : 0.0 // 0.85 in exact 6-model median!
                    case 5: return mIdx < 5 ? 5.08 + Double(mIdx) * 0.6 : 0.0       // ~0.20 in
                    case 6: return mIdx < 4 ? 2.54 : 0.0                            // ~0.10 in
                    case 52...55: return mIdx < 4 ? 8.0 : 0.0                       // Day 3 wet signal
                    case 78...81: return mIdx < 5 ? 6.0 + Double(mIdx) * 0.6 : 0.0  // Day 4 (~0.85..1.15 in) extreme −18°/104° stress!
                    default: return 0.0
                    }
                }()

                let windMs: Double = {
                    if isOutdoorWindow { return 2.68 } // 6 mph
                    // Keep h=18..22 brisk so Best Outdoor window starts crisply at Tue 11 AM (h=23) and ends Tue 6 PM (h=30)
                    if (18...22).contains(h) || h == 30 { return 10.5 }
                    if h == 0 { return wind42MphInMs + (Double(mIdx) - 2.5) * 0.7 } // 42 mph exact median!
                    if (1...8).contains(h) { return max(5.0, wind42MphInMs * 0.85 + (Double(mIdx) - 2.5) * 0.6) }
                    return max(2.5, 9.0 + 5.0 * sin(Double(h) * 0.25) + Double(mIdx % 3) * 0.9)
                }()
                let gustsMs: Double = isOutdoorWindow ? 4.0 : (h == 0 ? gust58MphInMs : windMs * 1.38)
                let clouds: Double = isOutdoorWindow ? 16.0 : ((2...7).contains(h) || (18...22).contains(h) ? 90.0 : 48.0)
                // Pressure curve: 29.92 inHg (1013.21 hPa) at h=0, cresting 30.15 inHg (1021.0 hPa), dropping steeply to 29.50 inHg (998.98 hPa)
                let pressureHpa: Double = {
                    if h == 0 { return 1013.21 }
                    if h < 10 { return 1013.21 + Double(h) * 0.86 } // up to ~1021.0 hPa (30.15 inHg)
                    if h < 20 { return 1021.0 - Double(h - 9) * 2.20 } // rapid front down to ~999.0 hPa (29.50 inHg)
                    return 999.0 + Double(h - 19) * 0.55
                }()
                let isNoon = (h % 24 == 0)
                points.append(ForecastPoint(
                    time: time,
                    temperature: tempC,
                    apparentTemperature: tempC - (isOutdoorWindow ? 0.2 : 6.0),
                    dewPoint: tempC - (isOutdoorWindow ? 6.0 : 3.5),
                    humidity: isOutdoorWindow ? 48.0 : 82.0,
                    surfacePressure: pressureHpa,
                    uvIndex: isNoon ? 7.8 : (isOutdoorWindow ? 5.2 : 0.4),
                    windSpeed: windMs,
                    windGusts: gustsMs,
                    windDirection: 315,
                    precipitation: rainMm,
                    precipitationHours: 1,
                    precipitationProbability: rainMm > 0 ? 85 : 10,
                    cloudCover: clouds,
                    weatherCode: rainMm > 0 ? (tempC <= 0 ? 75 : 65) : (isOutdoorWindow ? 1 : 3)
                ))
            }
            demoForecasts.append(ModelForecast(modelID: model.id, fetchedAt: now, points: points))
        }

        let glances: [Int: CityGlance] = [
            located.id: CityGlance(
                temperature: Envelope(median: -15.0, min: -16.5, max: -13.5, count: 6),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 6),
                rainStart: nil,
                symbolName: "sun.max.fill",
                fetchedAt: now
            ),
            denver.id: CityGlance(
                temperature: Envelope(median: 39.5, min: 38.0, max: 40.5, count: 6),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 4, totalModels: 6),
                rainStart: now.addingTimeInterval(2 * 3600),
                symbolName: "cloud.rain.fill",
                fetchedAt: now
            ),
        ]

        if let accuracy {
            let key = AccuracyStore.key(latitude: minneapolis.latitude, longitude: minneapolis.longitude)
            let history = demoHistory(now: now)
            accuracy.write(history, for: key)
            store.seedDemoAccuracyReport(AccuracyEngine.report(history, now: now))
            store.seedDemoAccuracyMeshStatus(
                peerName: "macbook-pro",
                cityCount: 4,
                syncedAt: now.addingTimeInterval(-140)
            )
        }

        store.seedDemoStressForecast(
            city: minneapolis,
            savedCities: savedCities,
            located: located,
            glances: glances,
            forecasts: demoForecasts,
            now: now
        )
        store.demoRainNowcast = RainNowcast(
            start: now.addingTimeInterval(35 * 60),
            minutesUntilStart: 35,
            peakRateMmH: rain085InMm,
            intensityTier: .heavy,
            rainyModels: 5,
            totalModels: 6,
            source: .radarAndModels
        )
        let formatter = store.formatter
        let labels = store.timeLabels
        let coldRange = formatter.temperatureRange(min: minus18FInC - 2.0, max: minus18FInC + 2.0, decimals: 1)
        store.demoAdvisories = [
            WeatherAdvisory(
                id: "demo:nws:cold",
                kind: .official,
                severity: .extreme,
                title: "Extreme Cold & Wind Warning",
                summary: "Arctic air \(coldRange), gusts \(formatter.detailed(gust58MphInMs, metric: .wind)) · Until \(labels.time(now.addingTimeInterval(9 * 3600)))",
                description: "Official NWS warning for extreme arctic temperatures and dangerous wind chills across the Twin Cities metro.",
                source: "NWS",
                onset: now,
                expires: now.addingTimeInterval(9 * 3600),
                peakHourIndex: 0,
                isOfficial: true
            ),
            WeatherAdvisory(
                id: "demo:consensus:rain",
                kind: .heavyRain,
                severity: .severe,
                title: "Heavy precipitation",
                summary: "Up to \(formatter.precipitationRate(rain085InMm)) around \(labels.time(now.addingTimeInterval(4 * 3600))) · 5/6 models",
                description: "Multi-model consensus indicates heavy precipitation peaking near \(formatter.precipitationRate(rain085InMm)).",
                source: "Consensus",
                onset: now.addingTimeInterval(2 * 3600),
                expires: now.addingTimeInterval(7 * 3600),
                peakHourIndex: 4,
                isOfficial: false
            ),
        ]
    }

    /// Deterministic offline top-of-feed stress fixture: `"San Sebastián de los Reyes"` as city `2 of 7`,
    /// sub-zero hour-0 consensus (`−12°`, `−14.2° to −9.2°`), active Severe Advisory (`+1`),
    /// Rain Approaching chip, negative-bound Biggest Split, and crisp Best Outdoor window.
    private static func seedHeroStressDemo(into store: WeatherStore) {
        let now = Date(timeIntervalSince1970: 1_798_444_800) // Mon Dec 28, 2026 08:00 UTC (09:00 CET)
        let sanSebastian = City(
            id: 3110044,
            name: "San Sebastián de los Reyes",
            region: "Community of Madrid",
            country: "Spain",
            countryCode: "ES",
            latitude: 40.5564,
            longitude: -3.6273,
            timeZoneID: "Europe/Madrid"
        )
        let located = City.located(
            latitude: 38.722,
            longitude: -9.139,
            name: "Lisbon",
            region: "Lisbon",
            country: "Portugal",
            countryCode: "PT",
            timeZoneID: "Europe/Lisbon"
        )
        let london = City(
            id: 2643743, name: "London", region: "England", country: "United Kingdom",
            countryCode: "GB", latitude: 51.5085, longitude: -0.1257, timeZoneID: "Europe/London"
        )
        let tokyo = City(
            id: 1850147, name: "Tokyo", region: "Tokyo", country: "Japan",
            countryCode: "JP", latitude: 35.6895, longitude: 139.6917, timeZoneID: "Asia/Tokyo"
        )
        let zurich = City(
            id: 2657896, name: "Zurich", region: "Zurich", country: "Switzerland",
            countryCode: "CH", latitude: 47.3667, longitude: 8.55, timeZoneID: "Europe/Zurich"
        )
        let rouen = City(
            id: 2982652, name: "Rouen", region: "Normandy", country: "France",
            countryCode: "FR", latitude: 49.4431, longitude: 1.0993, timeZoneID: "Europe/Paris"
        )
        let orleans = City(
            id: 2989317, name: "Orléans", region: "Centre-Val de Loire", country: "France",
            countryCode: "FR", latitude: 47.9029, longitude: 1.9093, timeZoneID: "Europe/Paris"
        )
        // 1 located + 6 saved = 7 switchable cities; San Sebastián de los Reyes is #2 of 7.
        let savedCities = [sanSebastian, london, tokyo, zurich, rouen, orleans]

        let models = WeatherModel.catalog
        let baseOffsets: [Double] = [-2.2, -1.6, -0.7, 0.0, 0.9, 1.8, 2.8]
        var demoForecasts: [ModelForecast] = []
        demoForecasts.reserveCapacity(models.count)

        for (mIdx, model) in models.enumerated() {
            var points: [ForecastPoint] = []
            points.reserveCapacity(168)
            for h in 0..<168 {
                let time = now.addingTimeInterval(Double(h) * 3600)
                let isOutdoorWindow = (27...31).contains(h) // Tue 12:00–16:00 CET: dry, calm, high agreement
                let temp: Double = {
                    if h == 0 {
                        // Exact hour-0 range: −14.2° to −9.2°, median −12.0°
                        return -12.0 + baseOffsets[mIdx % baseOffsets.count]
                    }
                    let t = Double(h)
                    // Smooth diurnal wave warming naturally from −12° morning into a sunny +6° Day 2 afternoon
                    let wave = 0.5 - 0.5 * cos(t * .pi / 12.0)
                    let trend = min(0.32 * t, 14.0)
                    let base = -12.0 + 7.5 * wave + trend
                    // Wide frontal divergence around Mon 22:00 (h=13), tightening smoothly into Tue afternoon (h=27..31)
                    let splitPeak = (h >= 9 && h <= 17)
                        ? Double(mIdx - 3) * 1.45 * sin(Double(h - 8) * .pi / 10.0)
                        : 0.0
                    let spreadScale: Double = {
                        if (26...32).contains(h) { return 0.22 }
                        if h == 25 || h == 33 { return 0.45 }
                        return 0.75
                    }()
                    return base + baseOffsets[mIdx % baseOffsets.count] * spreadScale + splitPeak
                }()
                let rain: Double = {
                    if isOutdoorWindow { return 0.0 }
                    if (2...7).contains(h), mIdx < 5 {
                        return 1.6 + Double(mIdx) * 0.25
                    }
                    return 0.0
                }()
                let wind: Double = isOutdoorWindow ? 2.4 : (5.8 + Double(mIdx % 3) * 1.1)
                let gusts: Double = isOutdoorWindow ? 4.2 : wind * 1.7
                let clouds: Double = isOutdoorWindow ? 18.0 : ((2...8).contains(h) ? 88.0 : 52.0)
                let pressure = 1018.0 - 11.0 * sin(Double(h) * 0.09)
                points.append(ForecastPoint(
                    time: time,
                    temperature: temp,
                    apparentTemperature: temp - (isOutdoorWindow ? 0.5 : 3.2),
                    dewPoint: temp - 4.0,
                    humidity: isOutdoorWindow ? 52.0 : 84.0,
                    surfacePressure: pressure,
                    uvIndex: isOutdoorWindow ? 2.8 : 0.6,
                    windSpeed: wind,
                    windGusts: gusts,
                    windDirection: 315,
                    precipitation: rain,
                    precipitationHours: 1,
                    precipitationProbability: rain > 0 ? 80 : 10,
                    cloudCover: clouds,
                    weatherCode: rain > 0 ? 73 : (isOutdoorWindow ? 1 : 3)
                ))
            }
            demoForecasts.append(ModelForecast(modelID: model.id, fetchedAt: now, points: points))
        }

        let glances: [Int: CityGlance] = [
            located.id: CityGlance(
                temperature: Envelope(median: 14.2, min: 13.5, max: 14.9, count: 6),
                confidence: .high,
                rainOutlook: RainAgreement(rainyModels: 0, totalModels: 6),
                rainStart: nil,
                symbolName: "sun.max.fill",
                fetchedAt: now
            ),
            london.id: CityGlance(
                temperature: Envelope(median: 6.4, min: 5.5, max: 7.4, count: 6),
                confidence: .medium,
                rainOutlook: RainAgreement(rainyModels: 4, totalModels: 6),
                rainStart: now.addingTimeInterval(2 * 3600),
                symbolName: "cloud.rain.fill",
                fetchedAt: now
            ),
        ]

        store.seedDemoStressForecast(
            city: sanSebastian,
            savedCities: savedCities,
            located: located,
            glances: glances,
            forecasts: demoForecasts,
            now: now
        )
        store.demoRainNowcast = RainNowcast(
            start: now.addingTimeInterval(35 * 60),
            minutesUntilStart: 35,
            peakRateMmH: 2.6,
            intensityTier: .moderate,
            rainyModels: 5,
            totalModels: 7,
            source: .radarAndModels
        )
        let formatter = store.formatter
        let coldRange = formatter.temperatureRange(min: -14.2, max: -9.2, decimals: 1)
        store.demoAdvisories = [
            WeatherAdvisory(
                id: "demo:aemet:cold",
                kind: .official,
                severity: .extreme,
                title: "Extreme Cold & Wind Chill Warning",
                summary: "Sub-zero air \(coldRange) across Madrid sierra · Until 21:00",
                description: "Official AEMET warning for severe sub-zero temperatures and brisk northerly gusts across the sierra and metropolitan north.",
                source: "AEMET",
                onset: now,
                expires: now.addingTimeInterval(12 * 3600),
                peakHourIndex: 0,
                isOfficial: true
            ),
            WeatherAdvisory(
                id: "demo:consensus:wind",
                kind: .windGusts,
                severity: .severe,
                title: "Strong wind gusts",
                summary: "Gusts up to 78 km/h around 15:00 · 6/7 models",
                description: "Multi-model consensus indicates strong northerly gusts this afternoon.",
                source: "Consensus",
                onset: now.addingTimeInterval(4 * 3600),
                expires: now.addingTimeInterval(9 * 3600),
                peakHourIndex: 6,
                isOfficial: false
            ),
        ]
    }

    /// - Returns: what went wrong, if anything.
    private static func write(_ view: NSView, frame: NSRect, to output: URL) -> String? {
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
        view.cacheDisplay(in: frame, to: bitmap)

        guard let png = bitmap.representation(using: .png, properties: [:]) else { return "Couldn't encode the picture." }
        do {
            try png.write(to: output)
            return nil
        } catch {
            return "Couldn't write \(output.path): \(error.localizedDescription)"
        }
    }
}
