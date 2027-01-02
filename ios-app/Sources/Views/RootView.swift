// SPDX-License-Identifier: LGPL-3.0-only
import SwiftUI

/// Adaptive root view:
/// - iPhone & narrow Split View / Slide Over / Stage Manager (`< 760 pt` or compact):
///   native iOS `TabView` (adopting Liquid Glass on iOS 27) with native `NavigationStack` toolbars.
/// - Wide iPadOS (`regular` horizontal size class AND actual width `>= 760 pt`):
///   2-pane `NavigationSplitView` using native `.navigationTitle` and `.toolbar` slots so the
///   system sidebar toggle, `+`, city title, section picker, Refresh, Share, and Settings align cleanly.
struct RootView: View {
    @ObservedObject var store: IOSWeatherStore
    @ObservedObject var sync: IOSTailscaleSyncService
    var initialShowSettings: Bool = false
    var initialSettingsDestination: SettingsSyncSheet.Destination? = nil
    var initialShowCities: Bool = false
    var initialCityQuery: String = ""
    var initialDemoScrollTarget: String? = nil
    var initialDemoShareCard: Bool = false
    var initialDemoShareStress: Bool = false
    var initialDemoExpandAdvisories: Bool = false

    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast

    private struct SettingsSheetRequest: Identifiable {
        let id = UUID()
        let destination: SettingsSyncSheet.Destination?
        let scrollTarget: String?
    }

    private struct ShareSheetPayload: Identifiable {
        let id = UUID()
        let items: [Any]
    }

    @State private var showCitiesSheet = false
    @State private var settingsSheetRequest: SettingsSheetRequest? = nil
    @State private var shareSheetPayload: ShareSheetPayload? = nil
    @State private var hasAppliedInitialSheet = false
    @State private var splitVisibility: NavigationSplitViewVisibility = .all
    @State private var detailWidth: CGFloat = 0

    var body: some View {
        Group {
            if initialDemoShareCard && store.isDemoMode {
                demoShareCardPreview
            } else {
                GeometryReader { geo in
                    let useSplitLayout = sizeClass == .regular && geo.size.width >= 760
                    Group {
                        if useSplitLayout {
                            iPadLayout
                        } else {
                            iPhoneLayout(availableWidth: geo.size.width)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .task {
            guard !hasAppliedInitialSheet else { return }
            hasAppliedInitialSheet = true
            guard initialShowSettings || initialShowCities else { return }
            try? await Task.sleep(nanoseconds: 150_000_000)
            guard !Task.isCancelled else { return }
            if initialShowSettings {
                settingsSheetRequest = SettingsSheetRequest(
                    destination: initialSettingsDestination,
                    scrollTarget: store.isDemoMode ? initialDemoScrollTarget : nil
                )
            } else if initialShowCities {
                showCitiesSheet = true
            }
        }
        .sheet(isPresented: $showCitiesSheet) {
            CitySearchSheet(store: store, initialQuery: initialCityQuery)
                .pageSheetSizing()
        }
        .sheet(item: $settingsSheetRequest) { request in
            SettingsSyncSheet(
                store: store,
                sync: sync,
                initialDestination: request.destination,
                demoScrollTarget: request.scrollTarget
            )
            .pageSheetSizing()
        }
        .sheet(item: $shareSheetPayload) { payload in
            IOSShareSheet(items: payload.items)
        }
    }

    private func presentShareSheet() {
        var items: [Any] = []
        if let snapshot = store.buildShareCardSnapshot() {
            let cardImage = IOSShareCardRenderer.renderImage(
                snapshot,
                isDark: scheme == .dark,
                increasedContrast: contrast == .increased
            )
            items.append(cardImage)
        }
        items.append(store.shareSummaryText())
        shareSheetPayload = ShareSheetPayload(items: items)
    }

    /// Demo-only full-bleed preview of the rendered `@2x` (`1200×1400`) PNG Share Card `UIImage`.
    /// Also writes the exact rendered PNG to `FileManager.default.temporaryDirectory/demo-share-card.png`
    /// so Simulator verification scripts can inspect the raw exported `1200×1400` PNG pixels directly.
    private var demoShareCardPreview: some View {
        let backdrop = scheme == .dark ? Color(hex: 0x0B0D11) : Color(hex: 0xEDEFF3)
        let cardBorder = contrast == .increased
            ? IOSTheme.controlBorder(scheme, contrast: contrast)
            : (scheme == .dark ? Color.white.opacity(0.14) : Color.black.opacity(0.10))
        let snapshot: ShareCardSnapshot? = initialDemoShareStress
            ? store.buildStressShareCardSnapshot()
            : store.buildShareCardSnapshot()
        return ZStack {
            backdrop.ignoresSafeArea()
            if let snapshot {
                let image = IOSShareCardRenderer.renderImage(
                    snapshot,
                    isDark: scheme == .dark,
                    increasedContrast: contrast == .increased
                )
                Image(uiImage: image)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .strokeBorder(cardBorder, lineWidth: contrast == .increased ? 1.5 : 1)
                    )
                    .shadow(color: Color.black.opacity(scheme == .dark ? 0.55 : 0.14), radius: 18, y: 6)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 16)
                    .accessibilityLabel("Skysplit forecast share card preview for \(snapshot.cityName)")
                    .task(id: "\(scheme == .dark ? "dark" : "light")-\(contrast == .increased ? "hc" : "std")-\(initialDemoShareStress ? "stress" : "std")-\(store.temperatureUnit.rawValue)") {
                        if let png = image.pngData() {
                            let url = FileManager.default.temporaryDirectory.appendingPathComponent("demo-share-card.png")
                            try? png.write(to: url, options: .atomic)
                        }
                    }
            } else {
                ProgressView()
            }
        }
    }

    // MARK: - iPhone / Compact Native TabView + NavigationStack Chrome

    private func iPhoneLayout(availableWidth: CGFloat) -> some View {
        let isWideSinglePane = availableWidth >= 680 && !dynamicTypeSize.isAccessibilitySize
        return TabView(selection: $store.tab) {
            compactTabContainer(showBottomScrollFade: true) {
                ModelsView(
                    store: store,
                    isRegularWidth: isWideSinglePane,
                    demoScrollTarget: initialDemoScrollTarget,
                    demoExpandAdvisories: initialDemoExpandAdvisories,
                    onOpenAEMETSettings: { openSettings(destination: .tailscaleSync, scrollTarget: "aemet") },
                    onOpenCities: { showCitiesSheet = true },
                    onEditOutdoorLimits: { openSettings() }
                )
            }
            .tabItem {
                Label("Models", systemImage: "chart.xyaxis.line")
            }
            .tag(PopoverTab.models)

            compactTabContainer(showBottomScrollFade: false) {
                RadarView(store: store, radar: store.radar, isRegularWidth: isWideSinglePane)
            }
            .tabItem {
                Label("Radar", systemImage: "dot.radiowaves.left.and.right")
            }
            .tag(PopoverTab.radar)

            compactTabContainer(showBottomScrollFade: true) {
                AccuracyView(
                    store: store,
                    isRegularWidth: isWideSinglePane,
                    demoScrollTarget: initialDemoScrollTarget
                )
            }
            .tabItem {
                Label("Accuracy", systemImage: "checkmark.seal")
            }
            .tag(PopoverTab.accuracy)
        }
        .tint(IOSTheme.accent(scheme, contrast: contrast))
    }

    private func compactTabContainer<Content: View>(
        showBottomScrollFade: Bool,
        @ViewBuilder content: () -> Content
    ) -> some View {
        let canvas = IOSTheme.background(scheme)
        return NavigationStack {
            content()
                .overlay(alignment: .bottom) {
                    if showBottomScrollFade {
                        LinearGradient(
                            stops: [
                                .init(color: canvas.opacity(0), location: 0.0),
                                .init(color: canvas.opacity(0.78), location: 0.40),
                                .init(color: canvas.opacity(0.98), location: 0.72),
                                .init(color: canvas, location: 1.0),
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                        .frame(height: 92)
                        .ignoresSafeArea(edges: .bottom)
                        .allowsHitTesting(false)
                    }
                }
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if store.isOffline {
                        if #available(iOS 26.0, *) {
                            ToolbarItem(placement: .topBarLeading) {
                                compactOfflineBadge
                            }
                            .sharedBackgroundVisibility(.hidden)
                        } else {
                            ToolbarItem(placement: .topBarLeading) {
                                compactOfflineBadge
                            }
                        }
                    }

                    ToolbarItem(placement: .principal) {
                        Button {
                            showCitiesSheet = true
                        } label: {
                            HStack(spacing: 5) {
                                if store.followsLocation {
                                    Image(systemName: "location.fill")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(IOSTheme.accent(scheme, contrast: contrast))
                                        .fixedSize()
                                        .accessibilityHidden(true)
                                }
                                Text(store.city?.name ?? "Choose City")
                                    .font(.headline)
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                                    .truncationMode(.tail)
                                    .minimumScaleFactor(0.80)
                                    .layoutPriority(1)
                                Image(systemName: "chevron.down")
                                    .font(.caption2.weight(.semibold))
                                    .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                                    .fixedSize()
                                    .accessibilityHidden(true)
                            }
                            .padding(.horizontal, 6)
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Active city \(store.city?.name ?? "none")")
                        .accessibilityHint("Double-tap to switch or search cities.")
                        .accessibilityAddTraits(.isHeader)
                    }

                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button {
                            presentShareSheet()
                        } label: {
                            Image(systemName: "square.and.arrow.up")
                        }
                        .accessibilityLabel("Share forecast")
                        .disabled(store.comparison == nil)

                        Button {
                            openSettings()
                        } label: {
                            ZStack(alignment: .topTrailing) {
                                Image(systemName: "slider.horizontal.3")
                                if sync.isLocalNetworkDenied {
                                    Circle()
                                        .fill(IOSTheme.warning(scheme, contrast: contrast))
                                        .frame(width: contrast == .increased ? 8 : 7, height: contrast == .increased ? 8 : 7)
                                        .offset(x: 3, y: -3)
                                        .accessibilityHidden(true)
                                }
                            }
                        }
                        .accessibilityLabel(
                            sync.isLocalNetworkDenied
                                ? "Settings and Tailscale Sync, Local Network access needed"
                                : "Settings and Tailscale Sync"
                        )
                    }
                }
        }
    }

    private var compactOfflineBadge: some View {
        let warningInk = IOSTheme.warning(scheme, contrast: contrast)
        return HStack(spacing: 4) {
            Image(systemName: "wifi.slash")
                .font(.caption2.weight(.semibold))
                .fixedSize()
                .accessibilityHidden(true)
            Text("Offline")
                .font(.caption.weight(.semibold))
                .lineLimit(1)
                .allowsTightening(false)
        }
        .foregroundStyle(warningInk)
        .dynamicTypeSize(...DynamicTypeSize.large)
        .fixedSize(horizontal: true, vertical: false)
        .padding(.horizontal, contrast == .increased ? 8 : 2)
        .padding(.vertical, contrast == .increased ? 3 : 0)
        .padding(.leading, contrast == .increased ? 0 : 2)
        .background(
            Capsule()
                .fill(contrast == .increased ? warningInk.opacity(scheme == .dark ? 0.20 : 0.12) : Color.clear)
        )
        .overlay(
            Capsule()
                .strokeBorder(contrast == .increased ? warningInk : Color.clear, lineWidth: 1)
        )
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Offline mode")
    }

    // MARK: - iPadOS Adaptive Layout (Native NavigationSplitView + Native Toolbars)

    private var iPadLayout: some View {
        let effectiveDetailWidth = detailWidth > 0 ? detailWidth : 740
        let detailIsRegular = effectiveDetailWidth >= 560
        let pickerWidth = min(max(effectiveDetailWidth * 0.34, 236), 270)
        let titleMaxWidth = max(min((effectiveDetailWidth - pickerWidth) * 0.5 - 24, 300), 112)
        let useScaledDetailHeader = dynamicTypeSize.isAccessibilitySize && store.tab != .radar

        return NavigationSplitView(columnVisibility: $splitVisibility) {
            iPadSidebar
        } detail: {
            NavigationStack {
                Group {
                    switch store.tab {
                    case .models:
                        ModelsView(
                            store: store,
                            isRegularWidth: detailIsRegular,
                            hasBottomTabBar: false,
                            showDetailLocationHeader: useScaledDetailHeader,
                            demoScrollTarget: initialDemoScrollTarget,
                            demoExpandAdvisories: initialDemoExpandAdvisories,
                            onOpenAEMETSettings: { openSettings(destination: .tailscaleSync, scrollTarget: "aemet") },
                            onOpenCities: { showCitiesSheet = true },
                            onEditOutdoorLimits: { openSettings() }
                        )
                    case .radar:
                        RadarView(store: store, radar: store.radar, isRegularWidth: detailIsRegular)
                    case .accuracy:
                        AccuracyView(
                            store: store,
                            isRegularWidth: detailIsRegular,
                            hasBottomTabBar: false,
                            demoScrollTarget: initialDemoScrollTarget
                        )
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .measureWidth($detailWidth)
                .background(IOSTheme.background(scheme))
                .navigationTitle(store.city?.name ?? "Skysplit")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if !useScaledDetailHeader {
                        if #available(iOS 26.0, *) {
                            ToolbarItem(placement: .topBarLeading) {
                                iPadDetailLeadingHeader(maxWidth: titleMaxWidth)
                            }
                            .sharedBackgroundVisibility(.hidden)
                        } else {
                            ToolbarItem(placement: .topBarLeading) {
                                iPadDetailLeadingHeader(maxWidth: titleMaxWidth)
                            }
                        }
                    } else if store.isOffline {
                        if #available(iOS 26.0, *) {
                            ToolbarItem(placement: .topBarLeading) {
                                compactOfflineBadge
                            }
                            .sharedBackgroundVisibility(.hidden)
                        } else {
                            ToolbarItem(placement: .topBarLeading) {
                                compactOfflineBadge
                            }
                        }
                    }

                    ToolbarItem(placement: .principal) {
                        Picker("Section", selection: $store.tab) {
                            Text("Models").tag(PopoverTab.models)
                            Text("Radar").tag(PopoverTab.radar)
                            Text("Accuracy").tag(PopoverTab.accuracy)
                        }
                        .pickerStyle(.segmented)
                        .frame(width: pickerWidth)
                        .accessibilityLabel("Workspace section")
                    }

                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button {
                            store.refresh(force: true)
                        } label: {
                            Image(systemName: "arrow.clockwise")
                        }
                        .accessibilityLabel("Refresh forecasts")

                        Button {
                            presentShareSheet()
                        } label: {
                            Image(systemName: "square.and.arrow.up")
                        }
                        .accessibilityLabel("Share forecast")
                        .disabled(store.comparison == nil)

                        Button {
                            openSettings()
                        } label: {
                            ZStack(alignment: .topTrailing) {
                                Image(systemName: "slider.horizontal.3")
                                if sync.isLocalNetworkDenied {
                                    Circle()
                                        .fill(IOSTheme.warning(scheme, contrast: contrast))
                                        .frame(width: contrast == .increased ? 8 : 7, height: contrast == .increased ? 8 : 7)
                                        .offset(x: 3, y: -3)
                                        .accessibilityHidden(true)
                                }
                            }
                        }
                        .accessibilityLabel(
                            sync.isLocalNetworkDenied
                                ? "Settings and Sync, Local Network access needed"
                                : "Settings and Sync"
                        )
                    }
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
        .tint(IOSTheme.accent(scheme, contrast: contrast))
    }

    private func iPadDetailLeadingHeader(maxWidth: CGFloat) -> some View {
        HStack(alignment: .center, spacing: 10) {
            VStack(alignment: .leading, spacing: 1) {
                Text(store.city?.name ?? "Skysplit")
                    .font(.headline)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .minimumScaleFactor(0.84)
                if let subtitle = store.city?.subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.caption2)
                        .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)

            if store.isOffline {
                compactOfflineBadge
                    .layoutPriority(1)
            }

            Spacer(minLength: 0)
        }
        .frame(width: maxWidth, alignment: .leading)
        .padding(.leading, 4)
    }

    private var iPadSidebar: some View {
        let footerInk = IOSTheme.sidebarFooterInk(scheme, contrast: contrast)
        let selectedBorder = contrast == .increased
            ? IOSTheme.controlBorder(scheme, contrast: contrast)
            : IOSTheme.hairline(scheme, contrast: contrast)

        return VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 4) {
                    if store.cities.isEmpty {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("No saved cities")
                                .font(.subheadline.weight(.medium))
                                .foregroundStyle(.primary)
                            Text("Tap + to search and add cities.")
                                .font(.caption)
                                .foregroundStyle(IOSTheme.secondaryInk(scheme, contrast: contrast))
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 16)
                    } else {
                        let disambiguated = City.disambiguatedSaved(store.cities)
                        ForEach(disambiguated, id: \.city.id) { entry in
                            let saved = entry.city
                            let glance = store.cityGlances[saved.id]
                            let isSelected = store.city?.id == saved.id

                            Button {
                                store.select(saved)
                            } label: {
                                sidebarCityLabel(
                                    city: saved,
                                    detail: entry.detail,
                                    glance: glance,
                                    isSelected: isSelected
                                )
                                .padding(.horizontal, 12)
                                .padding(.vertical, 9)
                                .frame(minHeight: 52)
                                .background(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .fill(isSelected ? IOSTheme.subtleFill(scheme, contrast: contrast) : Color.clear)
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .strokeBorder(
                                            isSelected ? selectedBorder : Color.clear,
                                            lineWidth: contrast == .increased ? 1.0 : IOSTheme.hairlineWidth(contrast)
                                        )
                                )
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(sidebarCityAccessibilityLabel(city: saved, detail: entry.detail, glance: glance))
                            .accessibilityAddTraits(isSelected ? .isSelected : [])
                        }
                    }
                }
                .padding(.horizontal, 10)
                .padding(.top, 8)
                .padding(.bottom, dynamicTypeSize.isAccessibilitySize ? 28 : 16)
            }

            HairlineDivider()

            IPadSidebarFooterView(
                followsLocation: store.followsLocation,
                isLocalNetworkDenied: sync.isLocalNetworkDenied,
                isSyncEnabled: sync.isEnabled,
                peerCount: sync.peers.count,
                dotColor: sidebarSyncDotColor,
                fallbackSyncText: sidebarSyncText,
                footerInk: footerInk,
                onRequestLocation: { store.requestCurrentLocation() },
                onOpenSettings: { openSettings() }
            )
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .background(IOSTheme.elevated(scheme, contrast: contrast))
        .navigationTitle("Skysplit")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    showCitiesSheet = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add city")
            }
        }
        .navigationSplitViewColumnWidth(
            min: sidebarColumnWidths.min,
            ideal: sidebarColumnWidths.ideal,
            max: sidebarColumnWidths.max
        )
    }

    private var sidebarColumnWidths: (min: CGFloat, ideal: CGFloat, max: CGFloat) {
        if dynamicTypeSize.isAccessibilitySize {
            return (min: 276, ideal: 304, max: 348)
        }
        return (min: 248, ideal: 280, max: 324)
    }

    @ViewBuilder
    private func sidebarCityLabel(city: City, detail: String, glance: CityGlance?, isSelected: Bool) -> some View {
        let isCachedOffline = store.isOffline
        let secondaryInk = IOSTheme.secondaryInk(scheme, contrast: contrast)
        let cachedCue = HStack(spacing: 3) {
            Image(systemName: "icloud.slash")
                .font(.caption2)
                .imageScale(.small)
            Text("Cached")
                .font(.caption2)
        }
        .foregroundStyle(secondaryInk)
        .accessibilityHidden(true)

        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                Text(city.name)
                    .font(.body.weight(isSelected ? .semibold : .medium))
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                if !detail.isEmpty {
                    Text(detail)
                        .font(.caption)
                        .foregroundStyle(secondaryInk)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let glance, let temp = glance.temperature {
                    HStack(spacing: 6) {
                        Image(systemName: glance.symbolName)
                            .symbolRenderingMode(.hierarchical)
                            .font(.subheadline)
                            .foregroundStyle(isCachedOffline ? secondaryInk.opacity(0.75) : secondaryInk)
                            .accessibilityHidden(true)
                        Text(store.formatter.temperature(temp.median))
                            .font(.headline.weight(.medium))
                            .monospacedDigit()
                            .foregroundStyle(isCachedOffline ? secondaryInk : .primary)
                            .fixedSize(horizontal: true, vertical: false)
                    }
                    if isCachedOffline {
                        cachedCue
                            .fixedSize(horizontal: true, vertical: false)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(city.name)
                        .font(.subheadline.weight(isSelected ? .semibold : .medium))
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    if !detail.isEmpty {
                        Text(detail)
                            .font(.caption)
                            .foregroundStyle(secondaryInk)
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 6)
                if let glance, let temp = glance.temperature {
                    VStack(alignment: .trailing, spacing: 2) {
                        HStack(spacing: 6) {
                            Image(systemName: glance.symbolName)
                                .symbolRenderingMode(.hierarchical)
                                .font(.subheadline)
                                .foregroundStyle(isCachedOffline ? secondaryInk.opacity(0.75) : secondaryInk)
                                .accessibilityHidden(true)
                            Text(store.formatter.temperature(temp.median))
                                .font(.headline.weight(.medium))
                                .monospacedDigit()
                                .foregroundStyle(isCachedOffline ? secondaryInk : .primary)
                                .frame(minWidth: 34, alignment: .trailing)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        if isCachedOffline {
                            cachedCue
                        }
                    }
                }
            }
        }
    }

    private func sidebarCityAccessibilityLabel(city: City, detail: String, glance: CityGlance?) -> String {
        var parts = [city.name]
        if !detail.isEmpty { parts.append(detail) }
        if let glance, let temp = glance.temperature {
            parts.append(IOSTheme.conditionLabel(for: glance.symbolName))
            parts.append(store.formatter.temperature(temp.median))
            if store.isOffline {
                parts.append("cached")
            }
            if let conf = glance.confidence {
                parts.append("\(conf.label) agreement")
            }
        }
        return parts.joined(separator: ", ")
    }

    private var sidebarSyncDotColor: Color {
        if sync.isLocalNetworkDenied { return IOSTheme.warning(scheme, contrast: contrast) }
        return sync.listener == .listening
            ? IOSTheme.color(for: .high, scheme: scheme)
            : IOSTheme.sidebarFooterInk(scheme, contrast: contrast).opacity(0.6)
    }

    private var sidebarSyncText: String {
        if sync.isLocalNetworkDenied { return "Local Network needed" }
        guard sync.isEnabled else { return "Settings & Sync" }
        let n = sync.peers.count
        return "Tailscale Sync · \(n) \(n == 1 ? "peer" : "peers")"
    }

    private func openSettings(destination: SettingsSyncSheet.Destination? = nil, scrollTarget: String? = nil) {
        settingsSheetRequest = SettingsSheetRequest(destination: destination, scrollTarget: scrollTarget)
    }
}

/// Pinned iPad sidebar footer hosted inside `iPadSidebar`'s `.dynamicTypeSize(...accessibility1)` scope
/// so `@ScaledMetric` scales the `Tailscale Sync` status dot and cap-height alignment proportionally
/// with the exact rendered footnote typography on both `large` and `AX1`–`AX5`.
private struct IPadSidebarFooterView: View {
    let followsLocation: Bool
    let isLocalNetworkDenied: Bool
    let isSyncEnabled: Bool
    let peerCount: Int
    let dotColor: Color
    let fallbackSyncText: String
    let footerInk: Color
    let onRequestLocation: () -> Void
    let onOpenSettings: () -> Void

    @Environment(\.colorScheme) private var scheme
    @Environment(\.effectiveContrast) private var contrast
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    @ScaledMetric(relativeTo: .footnote) private var rawSyncDotSize: CGFloat = 7.0
    @ScaledMetric(relativeTo: .footnote) private var rawSyncHCDotSize: CGFloat = 8.0
    @ScaledMetric(relativeTo: .footnote) private var rawSyncDotGap: CGFloat = 8.0
    @ScaledMetric(relativeTo: .footnote) private var rawLeadingSlotWidth: CGFloat = 14.0
    @ScaledMetric(relativeTo: .footnote) private var scaledFootnoteCapHeight: CGFloat = 9.2

    private var syncDotSize: CGFloat {
        contrast == .increased
            ? min(max(rawSyncHCDotSize, 8.0), 13.5)
            : min(max(rawSyncDotSize, 7.0), 12.0)
    }

    private var syncDotGap: CGFloat {
        min(max(rawSyncDotGap, 8.0), 11.0)
    }

    private var leadingSlotWidth: CGFloat {
        min(max(rawLeadingSlotWidth, 14.0), 22.0)
    }

    var body: some View {
        let isAX = dynamicTypeSize.isAccessibilitySize

        VStack(spacing: isAX ? 6 : 4) {
            Button(action: onRequestLocation) {
                HStack(alignment: .firstTextBaseline, spacing: syncDotGap) {
                    Image(systemName: followsLocation ? "location.fill" : "location")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(followsLocation ? IOSTheme.accent(scheme, contrast: contrast) : footerInk)
                        .frame(width: leadingSlotWidth, alignment: .center)
                        .accessibilityHidden(true)
                    Text("Use Current Location")
                        .font(.subheadline.weight(.medium))
                        .lineLimit(isAX ? nil : 2)
                        .fixedSize(horizontal: false, vertical: true)
                        .multilineTextAlignment(.leading)
                    Spacer(minLength: 4)
                }
                .foregroundStyle(.primary)
                .padding(.horizontal, 12)
                .padding(.vertical, isAX ? 6 : 2)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Use current location")

            Button(action: onOpenSettings) {
                HStack(alignment: .firstTextBaseline, spacing: syncDotGap) {
                    Circle()
                        .fill(dotColor)
                        .frame(width: syncDotSize, height: syncDotSize)
                        .frame(width: leadingSlotWidth, alignment: .center)
                        .alignmentGuide(.firstTextBaseline) { dim in
                            dim.height / 2 + scaledFootnoteCapHeight / 2
                        }
                        .accessibilityHidden(true)
                    syncLabel
                    Spacer(minLength: 6)
                    Image(systemName: "slider.horizontal.3")
                        .font(.footnote.weight(contrast == .increased ? .semibold : .medium))
                        .foregroundStyle(footerInk)
                        .accessibilityHidden(true)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, isAX ? 6 : 2)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(
                isLocalNetworkDenied
                    ? "Settings and Sync, Local Network access needed"
                    : "Settings and Tailscale Sync, \(peerCount) peers"
            )
        }
        .padding(.horizontal, 8)
        .padding(.top, 10)
        .padding(.bottom, 10)
    }

    @ViewBuilder
    private var syncLabel: some View {
        let ink = isLocalNetworkDenied ? IOSTheme.warning(scheme, contrast: contrast) : footerInk
        let weight: Font.Weight = contrast == .increased ? .semibold : .medium

        if !isLocalNetworkDenied && isSyncEnabled {
            let peersText = "\(peerCount) \(peerCount == 1 ? "peer" : "peers")"
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 5) {
                    Text("Tailscale Sync")
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                    Text("·")
                        .accessibilityHidden(true)
                    Text(peersText)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                }

                VStack(alignment: .leading, spacing: 1) {
                    Text("Tailscale Sync")
                        .fixedSize(horizontal: false, vertical: true)
                    Text(peersText)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .font(.footnote.weight(weight))
            .monospacedDigit()
            .foregroundStyle(ink)
        } else {
            Text(fallbackSyncText)
                .font(.footnote.weight(weight))
                .monospacedDigit()
                .foregroundStyle(ink)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : 2)
                .fixedSize(horizontal: false, vertical: true)
                .multilineTextAlignment(.leading)
        }
    }
}
