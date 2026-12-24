// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Content of the popover: city, then what models say, the radar or how right models were.
struct PopoverView: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    @ObservedObject var appearance: AppearanceMonitor = .static
    /// Explicit height for snapshots; nil lets the popover control the height dynamically.
    var height: CGFloat? = nil
    /// Opens the window of Tailscale Sync.
    var openSync: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = appearance.revision
        let effectiveContrast = appearance.accessibility?.resolvedContrast(contrast) ?? contrast
        VStack(spacing: 0) {
            if store.isSearching || store.city == nil {
                CitySearchView(store: store, isPresented: $store.isSearching)
            } else {
                HeaderBar(store: store, updates: updates, loginItem: loginItem, openSync: openSync)
                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                UnderlineTabBar(items: PopoverTab.allCases, selection: $store.tab, title: \.title)
                    .help("Press 1, 2 or 3 to switch")
                NoticeBar(store: store, updates: updates, loginItem: loginItem)

                switch store.tab {
                case .models:
                    ScrollView(.vertical) {
                        VStack(spacing: 10) {
                            if let active = store.activeComparison, let summary = store.summary {
                                HeroCard(store: store, summary: summary)
                                ModelChips(store: store)
                                ChartSection(store: store, comparison: active)
                                AtmosphereSolarSection(store: store, scrubber: store.scrubber, comparison: active)
                                DailyOutlookSection(store: store)
                                RainTimelineSection(store: store)
                                MatrixSection(store: store, comparison: active)
                            } else {
                                StatusCard(store: store)
                                ModelChips(store: store)
                            }
                            FooterView(store: store)
                        }
                        .padding(.horizontal, Theme.margin)
                        .padding(.top, 10)
                        .padding(.bottom, Theme.margin)
                    }
                case .radar:
                    RadarSection(store: store, radar: store.radar)
                case .accuracy:
                    AccuracySection(store: store)
                }
            }
        }
        .frame(width: Theme.popoverSize.width)
        .frame(height: height)
        .frame(maxHeight: height == nil ? .infinity : nil)
        .environment(\.displayAccessibility, appearance.accessibility)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.18), value: scheme)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.18), value: appearance.accessibility)
    }
}

// MARK: - Notices

/// A line under the tabs when there is something to tell: a newer version, or the answer to "Check for Updates".
private struct NoticeBar: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(spacing: 6) {
            switch updates.status {
            case let .available(release):
                notice("arrow.down.circle.fill", "Skysplit \(release.version) is available", tint: Theme.accent(scheme)) {
                    Button("Update") { Task { await updates.install(release) } }
                        .controlSize(.small)
                        .help("Installs the new version and opens Skysplit again")
                }
            case let .installing(release):
                notice("arrow.down.circle.fill", "Updating to Skysplit \(release.version)…", tint: Theme.accent(scheme)) {
                    ProgressView().controlSize(.small)
                }
            case let .installFailed(release, failure):
                notice("exclamationmark.triangle.fill", failure.message, tint: Theme.warning(scheme)) {
                    Button("Get It on GitHub") { updates.openPage(of: release) }.controlSize(.small)
                    Button("Try Again") { Task { await updates.install(release) } }.controlSize(.small)
                }
            case .checking where updates.isManualCheck:
                notice("arrow.triangle.2.circlepath", "Checking for updates…", tint: .secondary) {
                    ProgressView().controlSize(.small)
                }
            case .upToDate:
                notice("checkmark.circle.fill", upToDate, tint: Theme.color(for: .high, scheme: scheme)) { EmptyView() }
            case .failed:
                notice("exclamationmark.triangle.fill", "Couldn't check for updates", tint: Theme.warning(scheme)) {
                    Button("Try Again") { Task { await updates.check() } }.controlSize(.small)
                }
            default:
                EmptyView()
            }
            switch store.locationState {
            case .denied:
                notice("location.slash.fill", "Skysplit isn't allowed to use your location", tint: Theme.warning(scheme)) {
                    Button("Open Settings") { LocationService.openSettings() }.controlSize(.small)
                }
            case .failed:
                notice("location.slash.fill", "Couldn't find where you are", tint: Theme.warning(scheme)) {
                    Button("Try Again") { store.useCurrentLocation() }.controlSize(.small)
                }
            case .locating:
                notice("location.fill", "Finding where you are…", tint: .secondary) {
                    ProgressView().controlSize(.small)
                }
            case .idle:
                EmptyView()
            }
            if let failure = loginItem.failure {
                notice("exclamationmark.triangle.fill", failure, tint: Theme.warning(scheme)) { EmptyView() }
            }
        }
        .padding(.horizontal, Theme.margin)
        .padding(.top, updates.status == .idle && store.locationState == .idle && loginItem.failure == nil ? 0 : 8)
        .task(id: store.locationState) {
            guard store.locationState == .denied || store.locationState == .failed else { return }
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            if !Task.isCancelled { store.dismissLocationState() }
        }
        // "You're up to date" doesn't need to stay.
        .task(id: updates.status) {
            guard updates.status == .upToDate || updates.status == .failed else { return }
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            if !Task.isCancelled { updates.dismiss() }
        }
    }

    private var upToDate: String {
        updates.currentVersion.map { "You're up to date · Skysplit \($0)" } ?? "You're up to date"
    }

    private func notice<Trailing: View>(
        _ symbol: String,
        _ text: String,
        tint: Color,
        @ViewBuilder trailing: () -> Trailing
    ) -> some View {
        HStack(spacing: 7) {
            Image(systemName: symbol).foregroundStyle(tint)
            Text(text)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 6)
            trailing()
        }
        .font(.system(size: 11.5, weight: .medium))
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .frame(minHeight: 32)
        .card()
    }
}

// MARK: - Header

private struct HeaderBar: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    let openSync: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Menu {
                Picker(selection: selectedCityID) {
                    Label("Current Location", systemImage: "location.fill").tag(Self.currentLocationTag)
                    ForEach(store.cities) { city in
                        Text(title(of: city)).tag(city.id)
                    }
                } label: {
                    EmptyView()
                }
                .pickerStyle(.inline)
                Divider()
                Button("Search for a City…") { store.isSearching = true }
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: store.city?.isCurrentLocation == true ? "location.fill" : "mappin.and.ellipse")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.secondary)
                    Text(store.city?.name ?? "")
                        .font(.system(size: 14, weight: .semibold))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .menuStyle(.borderlessButton)
            .frame(maxWidth: 235, alignment: .leading)
            .help("Choose a city")

            Spacer(minLength: 4)

            Button {
                store.refresh(force: true)
            } label: {
                ZStack {
                    if store.isRefreshing {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 22, height: 22)
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(store.isRefreshing)
            .fixedSize()
            .layoutPriority(1)
            .help("Refresh (⌘R)")
            .accessibilityLabel("Refresh")

            Menu {
                Picker("Temperature", selection: $store.temperatureUnit) {
                    ForEach(TemperatureUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Picker("Wind", selection: $store.windUnit) {
                    ForEach(WindUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Divider()
                Menu("Menu Bar") {
                    Picker(selection: $store.menuBarStyle) {
                        ForEach(MenuBarStyle.allCases, id: \.self) { style in
                            Text(style.title).tag(style)
                        }
                    } label: {
                        EmptyView()
                    }
                    .pickerStyle(.inline)
                    Divider()
                    Toggle("Show Weather Icon", isOn: $store.showMenuBarSymbol)
                }
                Divider()
                Toggle("Launch at Login", isOn: Binding(get: { loginItem.isEnabled }, set: { loginItem.set($0) }))
                Button("Tailscale Sync…", action: openSync)
                if let release = updates.availableRelease {
                    Button("Update to Skysplit \(release.version)") { Task { await updates.install(release) } }
                        .disabled(updates.isBusy)
                }
                Button("Check for Updates…") {
                    Task { await updates.check() }
                }
                .disabled(updates.isBusy)
                Divider()
                if let version = updates.currentVersion {
                    Text("Skysplit \(version)")
                }
                Button("Quit Skysplit") { NSApp.terminate(nil) }
            } label: {
                Text("\(store.temperatureUnit.symbol) · \(store.windUnit.symbol)")
                    .font(.system(size: 12, weight: .medium))
                    .monospacedDigit()
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
            .layoutPriority(1)
            .help("Units and settings")
        }
        .padding(.horizontal, Theme.margin)
        .frame(height: 40)
    }

    /// The id of no city.
    private static let currentLocationTag = Int.min

    private var selectedCityID: Binding<Int> {
        Binding(
            get: { store.city.map { $0.isCurrentLocation ? Self.currentLocationTag : $0.id } ?? 0 },
            set: { id in
                if id == Self.currentLocationTag { store.useCurrentLocation() }
                if let city = store.cities.first(where: { $0.id == id }) { store.select(city) }
            }
        )
    }

    /// Two cities can have the same name.
    private func title(of city: City) -> String {
        let isAmbiguous = store.cities.filter { $0.name == city.name }.count > 1
        return isAmbiguous && !city.subtitle.isEmpty ? "\(city.name), \(city.subtitle)" : city.name
    }
}

// MARK: - Nothing to show

/// Takes the place of the consensus while the first forecasts are on their way, or when none could be fetched.
private struct StatusCard: View {
    @ObservedObject var store: WeatherStore

    var body: some View {
        VStack(spacing: 10) {
            if let failure = store.failure {
                Image(systemName: "icloud.slash")
                    .font(.system(size: 26, weight: .light))
                    .foregroundStyle(.secondary)
                Text("No forecast").font(.headline)
                Text(failure.message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button("Try Again") { store.refresh(force: true) }
            } else {
                ProgressView().controlSize(.small)
                Text("Asking \(WeatherModel.catalog.count) models…")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 160)
        .padding(Theme.margin)
        .card()
    }
}

// MARK: - Footer

private struct FooterView: View {
    @ObservedObject var store: WeatherStore

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Open-Meteo.com (CC BY 4.0) · MET Norway (CC BY 4.0)")
            Spacer(minLength: 8)
            if let updated = store.lastUpdated {
                // When it was fetched matters here, not where the city is.
                Text("Updated \(TimeLabels(timeZone: .current).time(updated))").monospacedDigit()
            }
        }
        .font(.system(size: 10))
        .foregroundStyle(.secondary)
        .lineLimit(1)
    }
}
