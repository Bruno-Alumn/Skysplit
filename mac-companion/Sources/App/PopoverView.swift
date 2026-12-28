// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Content of the popover: city, then what models say, the radar or how right models were.
struct PopoverView: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    @ObservedObject var appearance: AppearanceMonitor = .static
    var sync: TailscaleSyncService? = nil
    /// Explicit height for snapshots; nil lets the popover control the height dynamically.
    var height: CGFloat? = nil
    /// Opens the window of Tailscale Sync.
    var openSync: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        (appearance.accessibility ?? displayAccessibility)?.resolvedContrast(contrast) ?? contrast
    }
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let _ = appearance.revision
        VStack(spacing: 0) {
            if store.isSearching || store.city == nil {
                CitySearchView(store: store, isPresented: $store.isSearching)
            } else {
                HeaderBar(store: store, updates: updates, loginItem: loginItem, sync: sync, openSync: openSync)
                Rectangle()
                    .fill(Theme.border(scheme, contrast: effectiveContrast))
                    .frame(height: effectiveContrast == .increased ? 1 : 0.5)
                UnderlineTabBar(
                    items: PopoverTab.allCases,
                    selection: $store.tab,
                    focusTarget: Self.tabFocusTarget,
                    title: \.title
                )
                    .help("Press 1, 2 or 3 to switch")
                NoticeBar(store: store, updates: updates, loginItem: loginItem)

                switch store.tab {
                case .models:
                    ScrollViewReader { scrollProxy in
                        ScrollView(.vertical) {
                            VStack(spacing: 8) {
                                if let active = store.activeComparison, let summary = store.summary {
                                    if store.isShowingStaleForecasts && !store.isRefreshing {
                                        OfflineStaleBanner(
                                            lastUpdated: store.lastUpdated,
                                            timeLabels: store.localTimeLabels,
                                            isOffline: store.isOffline,
                                            onRetry: { store.refresh(force: true) }
                                        )
                                    }
                                    let advisories = store.severeAdvisories
                                    if !advisories.isEmpty {
                                        SevereAdvisoryStrip(
                                            advisories: advisories,
                                            timeLabels: store.timeLabels,
                                            onJumpToHour: { hour in store.toggleInsightHour(hour) }
                                        )
                                    }
                                    HeroCard(store: store, summary: summary)
                                    ModelChips(store: store, openSync: openSyncForAEMETKey)
                                    ChartSection(store: store, comparison: active)
                                    AtmosphereSolarSection(store: store, scrubber: store.scrubber, comparison: active)
                                    DailyOutlookSection(store: store)
                                    RainTimelineSection(store: store)
                                    MatrixSection(store: store, comparison: active)
                                } else {
                                    StatusCard(store: store, openSync: openSyncForAEMETKey)
                                    ModelChips(store: store, openSync: openSyncForAEMETKey)
                                }
                                FooterView(store: store)
                                    .id("models_footer_diagnostics")
                            }
                            .padding(.horizontal, Theme.margin)
                            .padding(.top, 8)
                            .padding(.bottom, Theme.margin)
                        }
                        .onAppear {
                            if store.showDiagnostics {
                                scrollProxy.scrollTo("models_footer_diagnostics", anchor: .bottom)
                            }
                        }
                        .onValueChange(of: store.showDiagnostics) { expanded in
                            guard expanded else { return }
                            if reduceMotion {
                                scrollProxy.scrollTo("models_footer_diagnostics", anchor: .bottom)
                            } else {
                                withAnimation(.easeOut(duration: 0.18)) {
                                    scrollProxy.scrollTo("models_footer_diagnostics", anchor: .bottom)
                                }
                            }
                        }
                        .onValueChange(of: store.cacheDiagnostics != nil) { hasDiagnostics in
                            guard hasDiagnostics, store.showDiagnostics else { return }
                            scrollProxy.scrollTo("models_footer_diagnostics", anchor: .bottom)
                        }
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
        .environment(\.displayAccessibility, appearance.accessibility ?? displayAccessibility)
        .onAppear { store.onOpenSync = openSync }
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.18), value: scheme)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.18), value: appearance.accessibility)
    }

    private static func tabFocusTarget(for tab: PopoverTab) -> FocusDemoTarget {
        switch tab {
        case .models: return .tabModels
        case .radar: return .tabRadar
        case .accuracy: return .tabAccuracy
        }
    }

    private func openSyncForAEMETKey() {
        sync?.requestAEMETKeyFocus()
        openSync()
    }
}

// MARK: - Notices

/// A line under the tabs when there is something to tell: a newer version, or the answer to "Check for Updates".
private struct NoticeBar: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem

    @Environment(\.colorScheme) private var scheme

    private var hasVisibleNotice: Bool {
        switch updates.status {
        case .available, .installing, .installFailed, .upToDate, .failed:
            return true
        case .checking where updates.isManualCheck:
            return true
        default:
            break
        }
        return store.locationState != .idle
            || loginItem.failure != nil
            || store.notificationPermissionDenied
            || store.exportNotice != nil
    }

    var body: some View {
        VStack(spacing: 6) {
            switch updates.status {
            case let .available(release):
                notice("arrow.down.circle.fill", "Skysplit \(release.version) is available", tint: Theme.accent(scheme)) {
                    Button("Update") { Task { await updates.install(release) } }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                        .help("Installs the new version and opens Skysplit again")
                }
            case let .installing(release):
                notice("arrow.down.circle.fill", "Updating to Skysplit \(release.version)…", tint: Theme.accent(scheme)) {
                    ProgressView().controlSize(.small)
                }
            case let .installFailed(release, failure):
                notice("exclamationmark.triangle.fill", failure.message, tint: Theme.warning(scheme)) {
                    Button("Get It on GitHub") { updates.openPage(of: release) }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 8))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                    Button("Try Again") { Task { await updates.install(release) } }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 8))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                }
            case .checking where updates.isManualCheck:
                notice("arrow.triangle.2.circlepath", "Checking for updates…", tint: .secondary) {
                    ProgressView().controlSize(.small)
                }
            case .upToDate:
                notice("checkmark.circle.fill", upToDate, tint: Theme.color(for: .high, scheme: scheme)) { EmptyView() }
            case .failed:
                notice("exclamationmark.triangle.fill", "Couldn't check for updates", tint: Theme.warning(scheme)) {
                    Button("Try Again") { Task { await updates.check() } }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                }
            default:
                EmptyView()
            }
            switch store.locationState {
            case .denied:
                notice("location.slash.fill", "Skysplit isn't allowed to use your location", tint: Theme.warning(scheme)) {
                    Button("Open Settings") { LocationService.openSettings() }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                }
            case .failed:
                notice("location.slash.fill", "Couldn't find where you are", tint: Theme.warning(scheme)) {
                    Button("Try Again") { store.useCurrentLocation() }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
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
            if store.notificationPermissionDenied {
                notice("bell.slash.fill", "Notifications are off for Skysplit", tint: Theme.warning(scheme)) {
                    Button("Open Settings") {
                        if let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension") {
                            NSWorkspace.shared.open(url)
                        }
                    }
                    .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                    .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                }
            }
            if let exportNotice = store.exportNotice {
                notice("checkmark.circle.fill", exportNotice, tint: Theme.color(for: .high, scheme: scheme)) { EmptyView() }
            }
        }
        .padding(.horizontal, Theme.margin)
        .padding(.top, hasVisibleNotice ? 8 : 0)
        .task(id: store.exportNotice) {
            guard store.exportNotice != nil else { return }
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            if !Task.isCancelled { store.dismissExportNotice() }
        }
        .task(id: store.notificationPermissionDenied) {
            guard store.notificationPermissionDenied else { return }
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            if !Task.isCancelled { store.dismissNotificationPermissionNotice() }
        }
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
            Image(systemName: symbol)
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundStyle(tint)
                .accessibilityHidden(true)
            Text(text)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 6)
            trailing()
        }
        .font(.system(size: 11.5, weight: .medium))
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .frame(minHeight: 34)
        .card()
        .accessibilityElement(children: .contain)
    }
}

// MARK: - Header

private struct HeaderBar: View {
    @ObservedObject var store: WeatherStore
    @ObservedObject var updates: UpdateChecker
    @ObservedObject var loginItem: LoginItem
    var sync: TailscaleSyncService?
    let openSync: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let switchable = store.switchableCities
        let activeIdx = store.activeSwitchableIndex
        let iconTint = Color.primary.opacity(effectiveContrast == .increased ? 1.0 : 0.72)

        HStack(spacing: 8) {
            HStack(spacing: 6) {
                Menu {
                    Button {
                        store.useCurrentLocation()
                    } label: {
                        menuLabel(
                            title: currentLocationMenuTitle,
                            isSelected: store.city?.isCurrentLocation == true,
                            systemImage: "location.fill"
                        )
                    }
                    .keyboardShortcut("0", modifiers: .command)

                    if !store.cities.isEmpty {
                        Divider()
                    }
                    let disambiguatedSaved = City.disambiguatedSaved(store.cities)
                    let nameCounts = Dictionary(
                        store.cities.map { (City.normalizedText($0.name), 1) },
                        uniquingKeysWith: +
                    )
                    ForEach(Array(disambiguatedSaved.enumerated()), id: \.element.city.id) { index, item in
                        let city = item.city
                        let isSelected = store.city?.id == city.id && store.city?.isCurrentLocation != true
                        let isAmbiguous = (nameCounts[City.normalizedText(city.name)] ?? 0) > 1
                        let labelText = menuTitle(of: city, detail: item.detail, isAmbiguous: isAmbiguous)
                        if index < 9, let keyChar = "\(index + 1)".first {
                            Button {
                                store.select(city)
                            } label: {
                                menuLabel(title: labelText, isSelected: isSelected, systemImage: nil)
                            }
                            .keyboardShortcut(KeyEquivalent(keyChar), modifiers: .command)
                        } else {
                            Button {
                                store.select(city)
                            } label: {
                                menuLabel(title: labelText, isSelected: isSelected, systemImage: nil)
                            }
                        }
                    }
                    Divider()
                    Button("Search for a City…") { store.isSearching = true }
                        .keyboardShortcut("k", modifiers: .command)
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: store.city?.isCurrentLocation == true ? "location.fill" : "mappin.and.ellipse")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(effectiveContrast == .increased ? Color.primary.opacity(0.85) : Color.secondary)
                            .fixedSize()
                        Text(store.city?.name ?? "")
                            .font(.system(size: 14, weight: .semibold))
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }
                .menuStyle(.borderlessButton)
                .frame(minWidth: 0, alignment: .leading)
                .layoutPriority(0)
                .keyboardFocusRing(cornerRadius: Theme.controlRadius, inset: -2, demoTarget: .headerCityMenu)
                .help("Choose a city (⌘K, ⌘0–⌘9, ⌘[ / ⌘] or [ / ])")
                .accessibilityLabel(cityMenuAccessibilityLabel(switchable: switchable, activeIndex: activeIdx))
                .accessibilityHint("Switch saved cities or search for a new city")

                if switchable.count >= 2, let activeIdx {
                    CityPagerControl(
                        index: activeIdx,
                        total: switchable.count,
                        onPrevious: { store.stepCity(by: -1) },
                        onNext: { store.stepCity(by: 1) }
                    )
                    .fixedSize()
                    .layoutPriority(1)
                }
            }
            .frame(minWidth: 0, maxWidth: .infinity, alignment: .leading)

            Spacer(minLength: 4)

            Menu {
                Button {
                    store.copyForecastCard(isDark: scheme == .dark)
                } label: {
                    Label("Copy Forecast Card", systemImage: "doc.on.doc")
                }
                .keyboardShortcut("c", modifiers: .command)

                Button {
                    shareForecastCard()
                } label: {
                    Label("Share Forecast Card…", systemImage: "square.and.arrow.up")
                }

                Button {
                    saveForecastCard()
                } label: {
                    Label("Save PNG…", systemImage: "arrow.down.doc")
                }
            } label: {
                Image(systemName: "square.and.arrow.up")
                    .font(.system(size: 12.5, weight: .medium))
                    .foregroundStyle(store.activeComparison == nil ? Color.primary.opacity(effectiveContrast == .increased ? 0.45 : 0.32) : iconTint)
                    .frame(width: 24, height: 24)
                    .contentShape(Rectangle())
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .headerShare)
            .disabled(store.activeComparison == nil)
            .fixedSize()
            .layoutPriority(1)
            .help("Copy or share PNG forecast card (⌘C)")
            .accessibilityLabel("Share forecast card")
            .accessibilityHint("Copy, share, or save a PNG forecast card")

            Button {
                store.refresh(force: true)
            } label: {
                ZStack {
                    if store.isRefreshing {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12.5, weight: .medium))
                            .foregroundStyle(iconTint)
                    }
                }
                .frame(width: 24, height: 24)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .headerRefresh)
            .disabled(store.isRefreshing)
            .fixedSize()
            .layoutPriority(1)
            .help("Refresh (⌘R)")
            .accessibilityLabel("Refresh")
            .accessibilityValue(store.isRefreshing ? "Refreshing" : "")
            .accessibilityHint("Refresh forecasts from all weather models")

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
                Picker("Precipitation", selection: $store.precipitationUnit) {
                    ForEach(PrecipitationUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Picker("Pressure", selection: $store.pressureUnit) {
                    ForEach(PressureUnit.allCases, id: \.self) { unit in
                        Text(unit.symbol).tag(unit)
                    }
                }
                .pickerStyle(.inline)
                Picker("Clock", selection: $store.clockFormat) {
                    ForEach(ClockFormat.allCases, id: \.self) { format in
                        Text(format.title).tag(format)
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
                Menu("Alerts") {
                    Toggle("Divergence Alerts", isOn: Binding(
                        get: { store.alertSettings.divergenceAlertsEnabled },
                        set: { store.setDivergenceAlertsEnabled($0) }
                    ))
                    Toggle("Severe Weather Advisories", isOn: $store.alertSettings.severeWeatherAlertsEnabled)
                        .disabled(!store.alertSettings.divergenceAlertsEnabled)
                    Toggle("Rain Starting (<2 h)", isOn: $store.alertSettings.rainStartingAlertsEnabled)
                        .disabled(!store.alertSettings.divergenceAlertsEnabled)
                    Divider()
                    Menu("Rain Threshold (\(rainThresholdLabel(store.alertSettings.rainThresholdMm)))") {
                        ForEach(AlertSettings.rainThresholdsMm, id: \.self) { mm in
                            Button {
                                store.alertSettings.rainThresholdMm = mm
                                store.alertSettings.divergenceStrictMode = mm >= 6.0 && store.alertSettings.tempSpreadThresholdC >= 7.0
                            } label: {
                                if abs(store.alertSettings.rainThresholdMm - mm) < 0.1 {
                                    Label("\(rainThresholdLabel(mm)) / 3 h", systemImage: "checkmark")
                                } else {
                                    Text("\(rainThresholdLabel(mm)) / 3 h")
                                }
                            }
                        }
                    }
                    .disabled(!store.alertSettings.divergenceAlertsEnabled)
                    Menu("Temp Spread (\(tempThresholdLabel(store.alertSettings.tempSpreadThresholdC)))") {
                        ForEach(AlertSettings.tempSpreadThresholdsC, id: \.self) { deltaC in
                            Button {
                                store.alertSettings.tempSpreadThresholdC = deltaC
                                store.alertSettings.divergenceStrictMode = store.alertSettings.rainThresholdMm >= 6.0 && deltaC >= 7.0
                            } label: {
                                if abs(store.alertSettings.tempSpreadThresholdC - deltaC) < 0.1 {
                                    Label(tempThresholdLabel(deltaC), systemImage: "checkmark")
                                } else {
                                    Text(tempThresholdLabel(deltaC))
                                }
                            }
                        }
                    }
                    .disabled(!store.alertSettings.divergenceAlertsEnabled)
                    Menu("Quiet Hours (\(quietHoursLabel))") {
                        ForEach(QuietHoursPreset.allCases, id: \.self) { preset in
                            Button {
                                store.setQuietHoursPreset(preset)
                            } label: {
                                let label = preset.title(uses24Hours: store.resolvedUses24Hours)
                                if currentQuietPreset == preset {
                                    Label(label, systemImage: "checkmark")
                                } else {
                                    Text(label)
                                }
                            }
                        }
                    }
                    .disabled(!store.alertSettings.divergenceAlertsEnabled)
                }
                Toggle("Weight Consensus by Accuracy", isOn: $store.weightConsensusByAccuracy)
                Toggle("Air Quality & Pollen", isOn: $store.showAirQuality)
                Toggle("Diagnostics & Cache", isOn: Binding(
                    get: { store.showDiagnostics },
                    set: { enabled in
                        store.showDiagnostics = enabled
                        if enabled { store.tab = .models }
                    }
                ))
                Divider()
                Toggle("Launch at Login", isOn: Binding(get: { loginItem.isEnabled }, set: { loginItem.set($0) }))
                if let sync {
                    SyncQuickMenuItems(sync: sync, store: store, openSync: openSync)
                } else {
                    Button("Tailscale Sync…", action: openSync)
                        .keyboardShortcut(",", modifiers: .command)
                }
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
            .keyboardFocusRing(cornerRadius: Theme.controlRadius, inset: -2, demoTarget: .headerUnits)
            .fixedSize()
            .layoutPriority(1)
            .help("Units and settings")
            .accessibilityLabel("Units and settings")
            .accessibilityValue("\(store.temperatureUnit.symbol), \(store.windUnit.symbol), \(store.precipitationUnit.symbol), \(store.pressureUnit.symbol), \(store.clockFormat.title)")
        }
        .padding(.horizontal, Theme.margin)
        .frame(height: 38)
    }

    private func shareForecastCard() {
        guard let snapshot = store.buildShareCardSnapshot(),
              let fileURL = ShareCardRenderer.writeTemporaryPNG(snapshot, isDark: scheme == .dark),
              let contentView = NSApp.keyWindow?.contentView else {
            return
        }
        let picker = NSSharingServicePicker(items: [fileURL])
        let anchor = NSRect(x: contentView.bounds.maxX - 96, y: contentView.bounds.maxY - 36, width: 1, height: 1)
        picker.show(relativeTo: anchor, of: contentView, preferredEdge: .minY)
    }

    private func saveForecastCard() {
        guard let snapshot = store.buildShareCardSnapshot() else { return }
        ShareCardRenderer.saveWithPanel(snapshot, isDark: scheme == .dark) { saved in
            if saved {
                Task { @MainActor in
                    store.showExportNotice("Saved forecast card")
                }
            }
        }
    }

    private func cityMenuAccessibilityLabel(switchable: [City], activeIndex: Int?) -> String {
        let name = store.city?.name ?? "Choose city"
        if switchable.count >= 2, let activeIndex {
            return "City: \(name), \(activeIndex + 1) of \(switchable.count)"
        }
        return "City: \(name)"
    }

    private var currentLocationMenuTitle: String {
        guard let located = store.locatedCity else { return "Current Location" }
        var parts = ["Current Location"]
        if located.name != City.currentLocationName {
            parts.append(located.name)
        }
        if let temp = store.cityGlances[located.id]?.temperature?.median {
            parts.append(store.formatter.temperature(temp))
        }
        return parts.joined(separator: " · ")
    }

    @ViewBuilder
    private func menuLabel(title: String, isSelected: Bool, systemImage: String?) -> some View {
        if isSelected {
            Label(title, systemImage: "checkmark")
        } else if let systemImage {
            Label(title, systemImage: systemImage)
        } else {
            Text(title)
        }
    }

    private var currentQuietPreset: QuietHoursPreset {
        QuietHoursPreset.matching(
            enabled: store.alertSettings.quietHoursEnabled,
            startHour: store.alertSettings.quietHoursStartHour,
            endHour: store.alertSettings.quietHoursEndHour
        )
    }

    private var quietHoursLabel: String {
        QuietHoursPreset.formatWindow(
            enabled: store.alertSettings.quietHoursEnabled,
            startHour: store.alertSettings.quietHoursStartHour,
            endHour: store.alertSettings.quietHoursEndHour,
            uses24Hours: store.resolvedUses24Hours
        )
    }

    private func rainThresholdLabel(_ mm: Double) -> String {
        switch store.precipitationUnit {
        case .mm: return "\(Int(mm.rounded())) mm"
        case .inches: return store.formatter.precipitation(mm)
        }
    }

    private func tempThresholdLabel(_ deltaC: Double) -> String {
        let val = store.temperatureUnit.convertDelta(deltaC)
        return "\(Int(val.rounded()))°"
    }

    /// Two cities can have the same name (or even same name & subtitle); appends cached temperature when available.
    private func menuTitle(of city: City, detail: String, isAmbiguous: Bool) -> String {
        let base = isAmbiguous && !detail.isEmpty ? "\(city.name), \(detail)" : city.name
        if let temp = store.cityGlances[city.id]?.temperature?.median {
            return "\(base) · \(store.formatter.temperature(temp))"
        }
        return base
    }
}

/// Quiet inline saved-city pager (`‹ 2 of 7 ›`) in the popover header.
/// Clearly reads as saved-city pagination without mimicking the model-count readout below.
private struct CityPagerControl: View {
    let index: Int
    let total: Int
    let onPrevious: () -> Void
    let onNext: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var hoveredPrev = false
    @State private var hoveredNext = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let restTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.85) : Color.secondary
        HStack(spacing: 1) {
            Button(action: onPrevious) {
                Image(systemName: "chevron.left")
                    .font(.system(size: 8.5, weight: .semibold))
                    .foregroundStyle(hoveredPrev ? Color.primary : restTint)
                    .frame(width: 15, height: 18)
                    .background(
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .fill(hoveredPrev ? Theme.innerWash(scheme, isHovered: true) : Color.clear)
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(cornerRadius: 4, demoTarget: .cityPagerPrevious)
            .onHover { hoveredPrev = $0 }
            .help("Previous saved city (⌘[ or [)")
            .accessibilityLabel("Previous saved city")

            Text("\(index + 1) of \(total)")
                .font(.system(size: 10, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(restTint)
                .padding(.horizontal, 2)
                .accessibilityLabel("Saved city \(index + 1) of \(total)")

            Button(action: onNext) {
                Image(systemName: "chevron.right")
                    .font(.system(size: 8.5, weight: .semibold))
                    .foregroundStyle(hoveredNext ? Color.primary : restTint)
                    .frame(width: 15, height: 18)
                    .background(
                        RoundedRectangle(cornerRadius: 4, style: .continuous)
                            .fill(hoveredNext ? Theme.innerWash(scheme, isHovered: true) : Color.clear)
                    )
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardFocusRing(cornerRadius: 4, demoTarget: .cityPagerNext)
            .onHover { hoveredNext = $0 }
            .help("Next saved city (⌘] or ])")
            .accessibilityLabel("Next saved city")
        }
        .padding(.horizontal, 2)
        .frame(height: 20)
        .background(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .fill(Theme.innerWash(scheme))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.controlRadius, style: .continuous)
                .strokeBorder(
                    Theme.border(scheme, contrast: effectiveContrast),
                    lineWidth: effectiveContrast == .increased ? 1 : 0.5
                )
        )
        .help("Saved city \(index + 1) of \(total) (⌘[ / ⌘])")
    }
}

// MARK: - Nothing to show

/// Calm inline banner shown at the top of Models when displaying cached offline fallback forecasts.
private struct OfflineStaleBanner: View {
    let lastUpdated: Date?
    let timeLabels: TimeLabels
    let isOffline: Bool
    let onRetry: () -> Void

    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let message: String = {
            if let lastUpdated {
                return isOffline
                    ? "Offline · Cached \(timeLabels.time(lastUpdated))"
                    : "Cached forecast · \(timeLabels.time(lastUpdated))"
            }
            return isOffline ? "Offline · Cached forecast" : "Showing cached forecast"
        }()
        let spoken: String = {
            if let lastUpdated {
                return isOffline
                    ? "Offline. Showing cached forecast updated at \(timeLabels.time(lastUpdated))."
                    : "Showing cached forecast updated at \(timeLabels.time(lastUpdated))."
            }
            return isOffline ? "Offline. Showing cached forecast." : "Showing cached forecast."
        }()
        HStack(spacing: 7) {
            Image(systemName: isOffline ? "wifi.slash" : "clock.arrow.circlepath")
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundStyle(Theme.warning(scheme))
                .accessibilityHidden(true)
            Text(message)
                .font(.system(size: 11.5, weight: .medium))
                .monospacedDigit()
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 6)
            Button("Try Again", action: onRetry)
                .buttonStyle(InstrumentButtonStyle(minHeight: 22, horizontalPadding: 9))
                .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                .accessibilityHint("Retry fetching fresh weather forecasts")
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .frame(minHeight: 34)
        .card()
        .accessibilityElement(children: .contain)
        .accessibilityLabel(spoken)
    }
}

/// Takes the place of the consensus while the first forecasts are on their way, or when none could be fetched.
private struct StatusCard: View {
    @ObservedObject var store: WeatherStore
    var openSync: () -> Void = {}

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility

    private var secondaryTint: Color {
        let effective = displayAccessibility?.resolvedContrast(contrast) ?? contrast
        return effective == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    var body: some View {
        VStack(spacing: 12) {
            if let failure = store.failure {
                Image(systemName: failureIcon(for: failure))
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(Theme.warning(scheme))
                    .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text(failureTitle(for: failure))
                        .font(.system(size: 13.5, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                    Text(failure.message)
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 270)
                }
                .accessibilityElement(children: .combine)
                Button("Try Again") { store.refresh(force: true) }
                    .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                    .keyboardFocusRing(cornerRadius: Theme.controlRadius)
            } else if store.isRefreshing {
                ProgressView().controlSize(.small)
                Text("Asking \(UnitFormatter.plural(store.visibleModels.count, "model"))…")
                    .font(.system(size: 12))
                    .foregroundStyle(secondaryTint)
            } else {
                Image(systemName: store.needsAEMETKeyForCurrentCity ? "key.fill" : "cloud.slash")
                    .font(.system(size: 22, weight: .light))
                    .foregroundStyle(secondaryTint)
                    .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text("No forecast available")
                        .font(.system(size: 13.5, weight: .semibold))
                        .accessibilityAddTraits(.isHeader)
                    Text(store.needsAEMETKeyForCurrentCity
                        ? "Add an AEMET API key in Tailscale Sync or enable another model below."
                        : "Enable a weather model below or try again.")
                        .font(.system(size: 11.5))
                        .foregroundStyle(secondaryTint)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 270)
                }
                .accessibilityElement(children: .combine)
                HStack(spacing: 8) {
                    if store.needsAEMETKeyForCurrentCity {
                        Button("Set Key…", action: openSync)
                            .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                            .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                    }
                    Button("Try Again") { store.refresh(force: true) }
                        .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                        .keyboardFocusRing(cornerRadius: Theme.controlRadius)
                }
            }
        }
        .frame(maxWidth: .infinity, minHeight: 152)
        .padding(.horizontal, Theme.cardPadding)
        .padding(.vertical, 20)
        .card()
    }

    private func failureIcon(for failure: FetchFailure) -> String {
        switch failure {
        case .offline: return "wifi.slash"
        case .captivePortal: return "wifi.exclamationmark"
        case .timedOut: return "clock.badge.exclamationmark"
        case .rateLimited: return "hourglass"
        default: return "icloud.slash"
        }
    }

    private func failureTitle(for failure: FetchFailure) -> String {
        switch failure {
        case .offline: return "Offline"
        case .captivePortal: return "Network sign-in required"
        default: return "No forecast"
        }
    }
}

// MARK: - Footer & Freshness Diagnostics

private struct FooterView: View {
    @ObservedObject var store: WeatherStore

    @Environment(\.colorScheme) private var scheme
    @Environment(\.colorSchemeContrast) private var contrast
    @Environment(\.displayAccessibility) private var displayAccessibility
    @State private var isDiagnosticsHovered = false

    private var effectiveContrast: ColorSchemeContrast {
        displayAccessibility?.resolvedContrast(contrast) ?? contrast
    }

    var body: some View {
        let mutedTint: Color = effectiveContrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(attributionText)
                    .foregroundStyle(mutedTint)
                Spacer(minLength: 8)
                Button {
                    store.showDiagnostics.toggle()
                } label: {
                    HStack(spacing: 3) {
                        if let updated = store.lastUpdated {
                            let prefix = store.isShowingStaleForecasts ? "Offline · " : "Updated "
                            Text("\(prefix)\(store.localTimeLabels.time(updated))").monospacedDigit()
                        } else {
                            Text("Diagnostics")
                        }
                        Image(systemName: store.showDiagnostics ? "chevron.up" : "chevron.down")
                            .font(.system(size: 8, weight: .semibold))
                            .accessibilityHidden(true)
                    }
                    .foregroundStyle(isDiagnosticsHovered ? Color.primary : mutedTint)
                    .padding(.horizontal, 5)
                    .padding(.vertical, 2)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .keyboardFocusRing(cornerRadius: 4, demoTarget: .diagnosticsToggle)
                .onHover { isDiagnosticsHovered = $0 }
                .help("Show model freshness & cache diagnostics")
                .accessibilityLabel("Model freshness and cache diagnostics")
                .accessibilityValue(store.showDiagnostics ? "Expanded" : "Collapsed")
                .accessibilityHint(store.showDiagnostics ? "Click to hide diagnostics" : "Click to show model freshness and cache diagnostics")
            }
            .font(.system(size: 10))
            .lineLimit(1)

            if store.showDiagnostics, let diag = store.cacheDiagnostics {
                DiagnosticsCard(
                    diagnostics: diag,
                    scheme: scheme,
                    contrast: effectiveContrast,
                    onRefresh: { store.refreshCacheDiagnostics() },
                    onClearTiles: { store.clearRadarTileCache() }
                )
            }
        }
    }
    private var attributionText: String {
        if store.comparedModels.contains(where: { $0.source == .aemet }) {
            return "Open-Meteo.com · MET Norway · AEMET"
        }
        return "Open-Meteo.com (CC BY 4.0) · MET Norway (CC BY 4.0)"
    }
}

private struct SyncQuickMenuItems: View {
    @ObservedObject var sync: TailscaleSyncService
    @ObservedObject var store: WeatherStore
    let openSync: () -> Void

    var body: some View {
        Button {
            store.showExportNotice("Syncing tailnet…")
            sync.triggerQuickSync { message in
                store.showExportNotice(message)
            }
        } label: {
            Label(sync.quickSyncMenuTitle(), systemImage: "arrow.triangle.2.circlepath")
        }
        .disabled(sync.isSyncingAll)
        Button("Tailscale Sync…", action: openSync)
            .keyboardShortcut(",", modifiers: .command)
    }
}

private struct DiagnosticsCard: View {
    let diagnostics: CacheDiagnosticsSnapshot
    let scheme: ColorScheme
    let contrast: ColorSchemeContrast
    let onRefresh: () -> Void
    let onClearTiles: () -> Void

    private var hairline: Color {
        Theme.border(scheme, contrast: contrast)
    }

    private var hairlineHeight: CGFloat {
        contrast == .increased ? 1 : 0.5
    }

    private var labelTint: Color {
        contrast == .increased ? Color.primary.opacity(0.78) : Color.secondary
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                SectionEyebrow("Freshness & Cache")
                Spacer()
                Text("\(diagnostics.freshModelCount)/\(diagnostics.modelEntries.count) fresh · \(Self.formatBytes(diagnostics.totalCacheBytes))")
                    .font(.system(size: 10, weight: .medium))
                    .monospacedDigit()
                    .foregroundStyle(labelTint)
            }

            VStack(alignment: .leading, spacing: 5) {
                ForEach(diagnostics.modelEntries) { entry in
                    HStack(spacing: 6) {
                        Circle()
                            .fill(entry.model.color(scheme))
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                        Text(entry.model.shortName)
                            .font(.system(size: 11, weight: .medium))
                        Spacer()
                        Text(Self.modelStatusLabel(entry, now: diagnostics.capturedAt))
                            .font(.system(size: 10.5, weight: entry.status == .fresh ? .regular : .medium))
                            .monospacedDigit()
                            .foregroundStyle(Self.modelStatusColor(entry.status, scheme: scheme, contrast: contrast))
                    }
                }
            }

            Rectangle().fill(hairline).frame(height: hairlineHeight)

            VStack(alignment: .leading, spacing: 4.5) {
                statRow("Air quality cache", value: Self.optionalAge(
                    diagnostics.airQualityFetchedAt,
                    now: diagnostics.capturedAt,
                    disabledLabel: diagnostics.airQualityEnabled ? nil : "Off"
                ))
                statRow("Warnings cache", value: Self.optionalAge(diagnostics.warningsFetchedAt, now: diagnostics.capturedAt))
            }

            Rectangle().fill(hairline).frame(height: hairlineHeight)

            VStack(alignment: .leading, spacing: 4.5) {
                statRow("Forecast cache", value: "\(UnitFormatter.plural(diagnostics.forecastCacheFiles, "file")) · \(Self.formatBytes(diagnostics.forecastCacheBytes))")
                statRow("Radar tile cache", value: "\(UnitFormatter.plural(diagnostics.radarTileCount, "tile")) · \(Self.formatBytes(diagnostics.radarTileBytes))")
                statRow("Accuracy history", value: "\(UnitFormatter.plural(diagnostics.accuracyCacheFiles, "file")) · \(Self.formatBytes(diagnostics.accuracyCacheBytes))")
            }

            Rectangle().fill(hairline).frame(height: hairlineHeight)

            HStack(spacing: 8) {
                Button("Clear Tile Cache", action: onClearTiles)
                    .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                    .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .diagnosticsClearCache)
                    .disabled(diagnostics.radarTileCount == 0 && diagnostics.radarTileBytes == 0)
                Spacer()
                Button("Refresh", action: onRefresh)
                    .buttonStyle(InstrumentButtonStyle(minHeight: 24, horizontalPadding: 10))
                    .keyboardFocusRing(cornerRadius: Theme.controlRadius, demoTarget: .diagnosticsRefresh)
            }
        }
        .padding(Theme.cardPadding)
        .card()
    }

    private func statRow(_ label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: 10.5))
                .foregroundStyle(labelTint)
            Spacer()
            Text(value)
                .font(.system(size: 10.5, weight: .medium))
                .monospacedDigit()
                .foregroundStyle(.primary)
        }
    }

    private static func modelStatusColor(_ status: ModelFreshnessStatus, scheme: ColorScheme, contrast: ColorSchemeContrast) -> Color {
        switch status {
        case .fresh: return Theme.color(for: .high, scheme: scheme)
        case .stale: return Theme.warning(scheme)
        case .failed: return Theme.color(for: .low, scheme: scheme)
        case .missing: return contrast == .increased ? Color.primary.opacity(0.75) : .secondary
        }
    }

    private static func modelStatusLabel(_ entry: ModelFreshnessEntry, now: Date) -> String {
        switch entry.status {
        case .fresh:
            let age = entry.fetchedAt.map { formatAge(now.timeIntervalSince($0)) } ?? "Fresh"
            return "\(age) · \(entry.pointCount) h"
        case .stale:
            let age = entry.fetchedAt.map { formatAge(now.timeIntervalSince($0)) } ?? "Stale"
            return "Stale (\(age)) · \(entry.pointCount) h"
        case .failed:
            return "Failed"
        case .missing:
            return "Not cached"
        }
    }

    private static func optionalAge(_ date: Date?, now: Date, disabledLabel: String? = nil) -> String {
        if let disabledLabel { return disabledLabel }
        guard let date else { return "Not cached" }
        return formatAge(now.timeIntervalSince(date))
    }

    private static func formatAge(_ seconds: TimeInterval) -> String {
        let mins = Int(max(seconds, 0) / 60)
        if mins < 1 { return "Just now" }
        if mins < 60 { return "\(mins)m ago" }
        let hours = mins / 60
        let rem = mins % 60
        return rem == 0 ? "\(hours)h ago" : "\(hours)h \(rem)m ago"
    }

    private static func formatBytes(_ bytes: Int64) -> String {
        if bytes < 1024 { return "\(bytes) B" }
        let kb = Double(bytes) / 1024.0
        if kb < 1024.0 { return String(format: "%.0f KB", kb) }
        return String(format: "%.1f MB", kb / 1024.0)
    }
}
