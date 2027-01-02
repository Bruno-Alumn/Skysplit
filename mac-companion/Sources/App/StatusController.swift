// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import Combine
import SwiftUI

/// Owns the menu-bar item and its popover.
@MainActor
final class StatusController: NSObject, NSPopoverDelegate {
    private let store: WeatherStore
    private let updates: UpdateChecker
    private let loginItem: LoginItem
    private let sync: TailscaleSyncService
    private let notifications: NotificationService?
    private let syncWindow: SyncWindowController
    private let appearance = AppearanceMonitor()
    private let focusTracker = PopoverFocusTracker()
    private var keyMonitor: Any?
    private struct MenuBarSignature: Equatable {
        let title: String
        let symbolName: String?
        let increaseContrast: Bool
        let tooltip: String
        let accessibilityDescription: String
    }

    private let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let popover = NSPopover()
    private var timer: Timer?
    private var observation: AnyCancellable?
    private var lastMenuBarSignature: MenuBarSignature?

    init(
        store: WeatherStore,
        updates: UpdateChecker,
        loginItem: LoginItem,
        sync: TailscaleSyncService,
        notifications: NotificationService? = nil
    ) {
        self.store = store
        self.updates = updates
        self.loginItem = loginItem
        self.sync = sync
        self.notifications = notifications
        syncWindow = SyncWindowController(service: sync)
        super.init()
    }

    deinit {
        timer?.invalidate()
        observation?.cancel()
        if let keyMonitor { NSEvent.removeMonitor(keyMonitor) }
        NSWorkspace.shared.notificationCenter.removeObserver(self)
        NotificationCenter.default.removeObserver(self)
        NSObject.cancelPreviousPerformRequests(withTarget: self)
    }

    func start() {
        // Stable autosaveName so macOS MenuBarAgent and menu-bar managers (like Tuckaway)
        // persist its exact visible-section slot across drags, collapses, and relaunches.
        statusItem.autosaveName = "skysplit_menubar"
        statusItem.isVisible = true
        if let button = statusItem.button {
            button.target = self
            button.action = #selector(statusItemClicked)
            button.sendAction(on: [.leftMouseUp, .rightMouseUp])
            button.imagePosition = .imageLeading
        }

        appearance.onChange = { [weak self] in
            self?.handleAppearanceChange()
        }
        appearance.start(observing: statusItem.button)

        popover.behavior = .transient
        popover.delegate = self
        popover.contentSize = Theme.popoverSize
        popover.contentViewController = NSHostingController(
            rootView: PopoverView(
                store: store,
                updates: updates,
                loginItem: loginItem,
                appearance: appearance,
                sync: sync,
                focusTracker: focusTracker
            ) { [weak self] in
                self?.showSync()
            }
        )

        // Published values change just after this fires, hence the hop to the next turn of the run loop.
        observation = store.objectWillChange
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.updateButton() }
        updateButton()

        // Cheap: it only looks at the clock, and fetches when forecasts are 15 minutes old.
        let timer = Timer(timeInterval: 60, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        timer.tolerance = 10
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer

        NSWorkspace.shared.notificationCenter.addObserver(
            self, selector: #selector(didWake), name: NSWorkspace.didWakeNotification, object: nil
        )
        NotificationCenter.default.addObserver(
            self, selector: #selector(localeDidChange), name: NSLocale.currentLocaleDidChangeNotification, object: nil
        )
        notifications?.onOpenCityAndTab = { [weak self] cityID, tab in
            guard let self else { return }
            if let cityID {
                self.store.selectCityByID(cityID)
            }
            self.store.tab = tab
            if !self.popover.isShown {
                self.showPopover()
            } else {
                AppActivation.activate()
            }
        }
        notifications?.onOpenTab = { [weak self] tab in
            guard let self else { return }
            self.store.tab = tab
            if !self.popover.isShown {
                self.showPopover()
            } else {
                AppActivation.activate()
            }
        }
        store.start()
        sync.start()
    }

    // MARK: - Menu bar

    private func updateButton(force: Bool = false) {
        guard let button = statusItem.button else { return }
        let summary = store.summary
        let title = summary?.menuBarTitle(store.formatter, style: store.menuBarStyle) ?? (store.city == nil ? "" : "--°")
        let showSymbol = store.showMenuBarSymbol || title.isEmpty
        let increaseContrast = appearance.accessibility?.increaseContrast
            ?? NSWorkspace.shared.accessibilityDisplayShouldIncreaseContrast
        let symbolName = showSymbol ? (summary?.symbolName ?? "cloud.sun.fill") : nil
        let tip = tooltip(summary)
        let a11yDescription = AccessibilityFormatting.statusBarDescription(
            cityName: store.city?.name,
            summary: summary,
            formatter: store.formatter
        )
        let signature = MenuBarSignature(
            title: title,
            symbolName: symbolName,
            increaseContrast: increaseContrast,
            tooltip: tip,
            accessibilityDescription: a11yDescription
        )
        guard force || signature != lastMenuBarSignature else { return }
        lastMenuBarSignature = signature

        if let symbolName {
            let symbolWeight: NSFont.Weight = increaseContrast ? .semibold : .medium
            let image = NSImage(
                systemSymbolName: symbolName,
                accessibilityDescription: a11yDescription
            )?.withSymbolConfiguration(NSImage.SymbolConfiguration(pointSize: 13, weight: symbolWeight))
            image?.isTemplate = true
            button.image = image
            button.imagePosition = title.isEmpty ? .imageOnly : .imageLeading
        } else {
            button.image = nil
            button.imagePosition = .noImage
        }

        let displayTitle = (showSymbol && !title.isEmpty) ? " " + title : title
        let titleWeight: NSFont.Weight = increaseContrast ? .medium : .regular
        button.attributedTitle = NSAttributedString(
            string: displayTitle,
            attributes: [.font: NSFont.monospacedDigitSystemFont(ofSize: 13, weight: titleWeight)]
        )
        button.toolTip = tip
        button.setAccessibilityLabel(a11yDescription)
    }

    @objc private func localeDidChange() {
        store.handleLocaleDidChange()
        updateButton(force: false)
    }

    private func handleAppearanceChange() {
        updateButton(force: false)
        guard popover.isShown, let view = popover.contentViewController?.view else { return }
        view.needsLayout = true
        view.needsDisplay = true
        view.window?.invalidateShadow()
    }

    private func tooltip(_ summary: ConsensusSummary?) -> String {
        let nowConsensus = store.comparison?.consensus.first
        return AirQualityMetrics.menuBarTooltip(
            cityName: store.city?.name,
            summary: summary,
            formatter: store.formatter,
            currentWindMs: nowConsensus?[.wind]?.median,
            currentGustsMs: nowConsensus?.windGusts?.median,
            airQualityPoint: store.currentAirQualityPoint,
            aqiScale: store.aqiScale,
            topAdvisory: store.severeAdvisories.first,
            isStale: store.isShowingStaleForecasts,
            isOffline: store.isOffline,
            isRefreshing: store.isRefreshing
        )
    }

    @objc private func statusItemClicked(_ sender: Any?) {
        if NSApp.currentEvent?.type == .rightMouseUp {
            showMenu()
        } else if popover.isShown {
            popover.performClose(sender)
        } else {
            showPopover()
        }
    }

    private func showPopover() {
        guard let button = statusItem.button else { return }
        store.tick()
        // A menu-bar app is never active by itself, and the search field needs the keyboard.
        loginItem.refresh()
        appearance.refresh()
        popover.contentSize = fittedPopoverSize(for: button)
        AppActivation.activate()
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
        popover.contentViewController?.view.window?.makeKey()
        store.isPopoverOpen = true
        store.popoverWillOpen()
        startKeyMonitor()
    }

    /// Clamps popover height to the display's visible frame so small screens never clip off-screen.
    private func fittedPopoverSize(for button: NSStatusBarButton) -> CGSize {
        let screenHeight = button.window?.screen?.visibleFrame.height ?? NSScreen.main?.visibleFrame.height
        guard let screenHeight else { return Theme.popoverSize }
        let maxHeight = max(Theme.minPopoverHeight, floor(screenHeight - 44))
        return CGSize(width: Theme.popoverSize.width, height: min(Theme.popoverSize.height, maxHeight))
    }

    func popoverDidClose(_ notification: Notification) {
        stopKeyMonitor()
        focusTracker.reset()
        store.isPopoverOpen = false
        store.scrubber.reset()
    }

    // MARK: - Keyboard

    /// ⌘R, ⌘K, ⌘0–⌘9, ⌘[/], 1–3, arrows, Return, Escape, and space work wherever the focus is in the popover.
    private func startKeyMonitor() {
        guard keyMonitor == nil else { return }
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            self?.handleKey(event) == true ? nil : event
        }
    }

    private func stopKeyMonitor() {
        if let keyMonitor { NSEvent.removeMonitor(keyMonitor) }
        keyMonitor = nil
    }

    /// - Returns: whether the key was used, and must go no further.
    private func handleKey(_ event: NSEvent) -> Bool {
        guard
            popover.isShown,
            let window = popover.contentViewController?.view.window, event.window === window
        else { return false }

        let key: ShortcutKey
        switch event.keyCode {
        case 123: key = .leftArrow
        case 124: key = .rightArrow
        case 125: key = .downArrow
        case 126: key = .upArrow
        case 36, 76: key = .returnKey
        case 53: key = .escape
        case 49: key = .space
        default:
            guard let characters = event.charactersIgnoringModifiers?.lowercased(), !characters.isEmpty else {
                return false
            }
            key = .character(characters)
        }

        let modifiers = event.modifierFlags.intersection([.command, .option, .control, .shift])
        let isCommandDown = modifiers == .command
        let hasOtherModifiers = !modifiers.subtracting(.command).isEmpty

        if store.isSearching || store.city == nil {
            // Respect active IME / dead-key composition (diacritics, CJK) inside the search field.
            if (window.firstResponder as? NSTextInputClient)?.hasMarkedText() == true {
                return false
            }
            guard let command = PopoverShortcuts.searchCommand(
                for: key,
                isCommandDown: isCommandDown,
                hasOtherModifiers: hasOtherModifiers
            ) else { return false }
            if command == .dismiss, store.city == nil { return false }
            store.performSearch(command)
            return true
        }

        // What is typed goes to the field that has the focus.
        guard !(window.firstResponder is NSText) else { return false }
        // Escape clears active chart/model/day pins before letting NSPopover dismiss.
        if key == .escape && !isCommandDown && !hasOtherModifiers {
            if store.scrubber.pinned != nil || store.scrubber.pinnedModelID != nil || store.selectedDayIndex != nil {
                store.scrubber.pinned = nil
                store.scrubber.pinnedModelID = nil
                store.clearDaySelection()
                return true
            }
            return false
        }
        let plotHandlesSpace: Bool
        if #available(macOS 14.0, *) {
            plotHandlesSpace = true
        } else {
            plotHandlesSpace = false
        }
        guard let command = PopoverShortcuts.command(
            for: key,
            tab: store.tab,
            isCommandDown: isCommandDown,
            hasOtherModifiers: hasOtherModifiers,
            hasFocusedControl: focusTracker.hasFocusedControl,
            hasFocusedPlot: focusTracker.hasFocusedPlot,
            plotHandlesSpace: plotHandlesSpace
        ) else { return false }
        store.perform(command)
        return true
    }

    /// Right-click: what must stay reachable when the popover can't be used.
    private func showMenu() {
        let menu = NSMenu()
        let refresh = NSMenuItem(title: "Refresh", action: #selector(refresh), keyEquivalent: "r")
        refresh.target = self
        menu.addItem(refresh)

        let copyCard = NSMenuItem(title: "Copy Forecast Card", action: #selector(copyForecastCard), keyEquivalent: "c")
        copyCard.target = self
        copyCard.isEnabled = store.activeComparison != nil
        menu.addItem(copyCard)
        menu.addItem(.separator())

        menu.addItem(menuBarSubmenuItem())
        menu.addItem(alertsSubmenuItem())
        menu.addItem(.separator())

        loginItem.refresh()
        let login = NSMenuItem(title: "Launch at Login", action: #selector(toggleLoginItem), keyEquivalent: "")
        login.target = self
        login.state = loginItem.isEnabled ? .on : .off
        menu.addItem(login)

        let syncNow = NSMenuItem(
            title: sync.quickSyncMenuTitle(),
            action: #selector(syncNow),
            keyEquivalent: ""
        )
        syncNow.target = self
        syncNow.isEnabled = !sync.isSyncingAll
        menu.addItem(syncNow)

        let syncItem = NSMenuItem(title: "Tailscale Sync…", action: #selector(showSync), keyEquivalent: "")
        syncItem.target = self
        menu.addItem(syncItem)
        menu.addItem(.separator())

        if let release = updates.availableRelease {
            let update = NSMenuItem(
                title: "Update to Skysplit \(release.version)", action: #selector(installUpdate), keyEquivalent: ""
            )
            update.target = self
            menu.addItem(update)
        }
        let check = NSMenuItem(title: "Check for Updates…", action: #selector(checkForUpdates), keyEquivalent: "")
        check.target = self
        menu.addItem(check)
        menu.addItem(.separator())
        if let version = updates.currentVersion {
            menu.addItem(NSMenuItem(title: "Skysplit \(version)", action: nil, keyEquivalent: ""))
        }
        menu.addItem(NSMenuItem(title: "Quit Skysplit", action: #selector(NSApplication.terminate), keyEquivalent: "q"))

        // The menu is only attached for the time of the click, otherwise it would replace the popover.
        statusItem.menu = menu
        statusItem.button?.performClick(nil)
        statusItem.menu = nil
    }

    // MARK: - Keeping up to date

    private func menuBarSubmenuItem() -> NSMenuItem {
        let submenu = NSMenu(title: "Menu Bar")
        for style in MenuBarStyle.allCases {
            let item = NSMenuItem(title: style.title, action: #selector(selectMenuBarStyle(_:)), keyEquivalent: "")
            item.target = self
            item.representedObject = style.rawValue
            item.state = store.menuBarStyle == style ? .on : .off
            submenu.addItem(item)
        }
        submenu.addItem(.separator())
        let symbolItem = NSMenuItem(title: "Show Weather Icon", action: #selector(toggleMenuBarSymbol), keyEquivalent: "")
        symbolItem.target = self
        symbolItem.state = store.showMenuBarSymbol ? .on : .off
        submenu.addItem(symbolItem)

        let parent = NSMenuItem(title: "Menu Bar", action: nil, keyEquivalent: "")
        parent.submenu = submenu
        return parent
    }

    private func alertsSubmenuItem() -> NSMenuItem {
        let submenu = NSMenu(title: "Alerts")
        let enableItem = NSMenuItem(
            title: "Divergence Alerts",
            action: #selector(toggleDivergenceAlerts),
            keyEquivalent: ""
        )
        enableItem.target = self
        enableItem.state = store.alertSettings.divergenceAlertsEnabled ? .on : .off
        submenu.addItem(enableItem)

        let severeItem = NSMenuItem(
            title: "Severe Weather Advisories",
            action: #selector(toggleSevereWeatherAlerts),
            keyEquivalent: ""
        )
        severeItem.target = self
        severeItem.state = store.alertSettings.severeWeatherAlertsEnabled ? .on : .off
        severeItem.isEnabled = store.alertSettings.divergenceAlertsEnabled
        submenu.addItem(severeItem)

        let rainItem = NSMenuItem(
            title: "Rain Starting (<2 h)",
            action: #selector(toggleRainStartingAlerts),
            keyEquivalent: ""
        )
        rainItem.target = self
        rainItem.state = store.alertSettings.rainStartingAlertsEnabled ? .on : .off
        rainItem.isEnabled = store.alertSettings.divergenceAlertsEnabled
        submenu.addItem(rainItem)

        submenu.addItem(.separator())

        let quietMenu = NSMenu(title: "Quiet Hours")
        let activeQuiet = QuietHoursPreset.matching(
            enabled: store.alertSettings.quietHoursEnabled,
            startHour: store.alertSettings.quietHoursStartHour,
            endHour: store.alertSettings.quietHoursEndHour
        )
        let uses24h = store.resolvedUses24Hours
        for preset in QuietHoursPreset.allCases {
            let item = NSMenuItem(
                title: preset.title(uses24Hours: uses24h),
                action: #selector(selectQuietHoursPreset(_:)),
                keyEquivalent: ""
            )
            item.target = self
            item.representedObject = preset.rawValue
            item.state = activeQuiet == preset ? .on : .off
            quietMenu.addItem(item)
        }
        let quietParent = NSMenuItem(title: "Quiet Hours", action: nil, keyEquivalent: "")
        quietParent.submenu = quietMenu
        quietParent.isEnabled = store.alertSettings.divergenceAlertsEnabled
        submenu.addItem(quietParent)

        let parent = NSMenuItem(title: "Alerts", action: nil, keyEquivalent: "")
        parent.submenu = submenu
        return parent
    }

    @objc private func toggleDivergenceAlerts() {
        store.setDivergenceAlertsEnabled(!store.alertSettings.divergenceAlertsEnabled)
    }

    @objc private func toggleSevereWeatherAlerts() {
        store.alertSettings.severeWeatherAlertsEnabled.toggle()
    }

    @objc private func toggleRainStartingAlerts() {
        store.alertSettings.rainStartingAlertsEnabled.toggle()
    }

    @objc private func selectQuietHoursPreset(_ sender: NSMenuItem) {
        guard let raw = sender.representedObject as? String,
              let preset = QuietHoursPreset(rawValue: raw) else { return }
        store.setQuietHoursPreset(preset)
    }

    @objc private func selectMenuBarStyle(_ sender: NSMenuItem) {
        guard let rawValue = sender.representedObject as? String,
              let style = MenuBarStyle(rawValue: rawValue) else { return }
        store.menuBarStyle = style
        updateButton()
    }

    @objc private func toggleMenuBarSymbol() {
        store.showMenuBarSymbol.toggle()
        updateButton()
    }

    @objc private func refresh() {
        store.refresh(force: true)
    }

    @objc private func copyForecastCard() {
        store.copyForecastCard()
    }

    @objc private func tick() {
        store.tick()
        updates.checkIfDue()
        sync.tick()
    }

    // MARK: - Tailscale Sync

    /// A window, not a sheet: the popover closes as soon as something else is clicked.
    @objc private func showSync() {
        if popover.isShown { popover.performClose(nil) }
        syncWindow.show()
    }

    @objc private func syncNow() {
        sync.triggerQuickSync()
    }

    // MARK: - Login item and updates

    @objc private func toggleLoginItem() {
        loginItem.toggle()
        if let failure = loginItem.failure {
            alert("Launch at Login", failure)
        }
    }

    @objc private func installUpdate() {
        if let release = updates.availableRelease { install(release) }
    }

    /// From the menu, there is no popover to tell what went wrong in.
    private func install(_ release: AppRelease) {
        Task {
            guard let failure = await updates.install(release) else { return }
            if alert("Couldn't update Skysplit", failure.message, buttons: ["Get It on GitHub", "Cancel"]) {
                updates.openPage(of: release)
            }
        }
    }

    /// From the menu, there is no popover to show the answer in.
    @objc private func checkForUpdates() {
        Task {
            let current = updates.currentVersion.map { "Skysplit \($0)" } ?? "This version"
            switch await updates.check() {
            case let .available(release):
                let isAccepted = alert(
                    "Skysplit \(release.version) is available",
                    "\(current) is the one you have. Skysplit installs the new one and opens again by itself.",
                    buttons: ["Update", "Later"]
                )
                if isAccepted { install(release) }
            case .upToDate:
                alert("You're up to date", "\(current) is the latest one.")
            case .failed:
                alert("Couldn't check for updates", "GitHub couldn't be reached. Check your connection and try again.")
            case .idle, .checking, .installing, .installFailed:
                break
            }
            updates.dismiss()
        }
    }

    /// - Returns: whether the first button was chosen.
    @discardableResult
    private func alert(_ title: String, _ text: String, buttons: [String] = ["OK"]) -> Bool {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = text
        buttons.forEach { alert.addButton(withTitle: $0) }
        // A menu-bar app is never active by itself, and the alert would open behind everything else.
        AppActivation.activate()
        return alert.runModal() == .alertFirstButtonReturn
    }

    @objc private func didWake() {
        // Coalesce rapid wake notifications and give the network a moment to come back.
        NSObject.cancelPreviousPerformRequests(withTarget: self, selector: #selector(handleWake), object: nil)
        perform(#selector(handleWake), with: nil, afterDelay: 5)
    }

    @objc private func handleWake() {
        store.tick()
        updates.checkIfDue()
        sync.didWake()
    }
}
