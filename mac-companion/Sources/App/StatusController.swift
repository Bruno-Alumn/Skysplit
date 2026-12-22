// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import Combine
import SwiftUI

/// Owns the menu-bar item and its popover.
@MainActor
final class StatusController: NSObject, NSPopoverDelegate {
    private let store: WeatherStore
    private let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    private let popover = NSPopover()
    private var timer: Timer?
    private var observation: AnyCancellable?

    init(store: WeatherStore) {
        self.store = store
        super.init()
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

        popover.behavior = .transient
        popover.delegate = self
        popover.contentSize = Theme.popoverSize
        popover.contentViewController = NSHostingController(rootView: PopoverView(store: store))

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
        store.start()
    }

    // MARK: - Menu bar

    private func updateButton() {
        guard let button = statusItem.button else { return }
        let summary = store.summary
        let image = NSImage(
            systemSymbolName: summary?.symbolName ?? "cloud.sun.fill",
            accessibilityDescription: "Skysplit"
        )?.withSymbolConfiguration(NSImage.SymbolConfiguration(pointSize: 13, weight: .medium))
        image?.isTemplate = true
        button.image = image

        let title = summary?.menuBarTitle(store.formatter) ?? (store.city == nil ? "" : "--°")
        button.attributedTitle = NSAttributedString(
            string: title.isEmpty ? "" : " " + title,
            attributes: [.font: NSFont.monospacedDigitSystemFont(ofSize: 13, weight: .regular)]
        )
        button.toolTip = tooltip(summary)
    }

    private func tooltip(_ summary: ConsensusSummary?) -> String {
        guard let city = store.city else { return "Skysplit: pick a city" }
        guard let summary, let temperature = summary.temperature else { return "Skysplit: \(city.name)" }
        var parts = ["\(city.name): \(store.formatter.temperature(temperature.median)) from \(temperature.count) models"]
        if let confidence = summary.confidence {
            parts.append("\(confidence.label) agreement")
        }
        return parts.joined(separator: ", ")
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
        NSApp.activate(ignoringOtherApps: true)
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
        popover.contentViewController?.view.window?.makeKey()
    }

    func popoverDidClose(_ notification: Notification) {
        store.scrubber.reset()
    }

    /// Right-click: what must stay reachable when the popover can't be used.
    private func showMenu() {
        let menu = NSMenu()
        let refresh = NSMenuItem(title: "Refresh", action: #selector(refresh), keyEquivalent: "r")
        refresh.target = self
        menu.addItem(refresh)
        menu.addItem(.separator())
        menu.addItem(NSMenuItem(title: "Quit Skysplit", action: #selector(NSApplication.terminate), keyEquivalent: "q"))

        // The menu is only attached for the time of the click, otherwise it would replace the popover.
        statusItem.menu = menu
        statusItem.button?.performClick(nil)
        statusItem.menu = nil
    }

    // MARK: - Keeping up to date

    @objc private func refresh() {
        store.refresh(force: true)
    }

    @objc private func tick() {
        store.tick()
    }

    @objc private func didWake() {
        // The network needs a moment to come back.
        perform(#selector(tick), with: nil, afterDelay: 5)
    }
}
