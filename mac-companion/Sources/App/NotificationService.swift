// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import UserNotifications

/// Native macOS `UNUserNotificationCenter` delivery for divergence and rain-starting alerts.
/// Safely no-ops when invoked outside a `.app` bundle (such as `--snapshot` or CLI tests).
@MainActor
final class NotificationService: NSObject, ObservableObject {
    @Published private(set) var permissionDenied = false

    /// Called when the user clicks a delivered notification to open the popover on the relevant city and tab.
    var onOpenTab: ((PopoverTab) -> Void)?
    var onOpenCityAndTab: ((Int?, PopoverTab) -> Void)?

    private let center: UNUserNotificationCenter?
    private let preferences: Preferences
    /// Keyed per `(cityID, kind)` request identifier so concurrent evaluations for different cities/kinds never cancel each other.
    private var evaluationTasks: [String: Task<Void, Never>] = [:]
    private var evaluationTokens: [String: UInt64] = [:]
    private var nextEvaluationToken: UInt64 = 0

    init(preferences: Preferences = Preferences(), isLive: Bool = true) {
        self.preferences = preferences
        let isAppBundle = Bundle.main.bundleURL.pathExtension == "app" && Bundle.main.bundleIdentifier != nil
        self.center = (isLive && isAppBundle) ? UNUserNotificationCenter.current() : nil
        super.init()
        center?.delegate = self
    }

    deinit {
        evaluationTasks.values.forEach { $0.cancel() }
        center?.delegate = nil
    }

    func shutdown() {
        evaluationTasks.values.forEach { $0.cancel() }
        evaluationTasks.removeAll()
        evaluationTokens.removeAll()
        onOpenTab = nil
        onOpenCityAndTab = nil
        center?.delegate = nil
    }

    /// Requests macOS notification authorization when alerts are enabled.
    /// Returns true if permission is granted (or running in a non-bundled test environment).
    func requestAuthorization() async -> Bool {
        guard let center else {
            permissionDenied = false
            return true
        }
        do {
            let granted = try await center.requestAuthorization(options: [.alert, .sound])
            permissionDenied = !granted
            return granted
        } catch {
            permissionDenied = true
            return false
        }
    }

    func dismissPermissionNotice() {
        permissionDenied = false
    }

    /// Evaluates current comparison against `settings` and delivers a native notification when authorized and rules match.
    func evaluateAndNotify(
        comparison: Comparison?,
        city: City,
        settings: AlertSettings,
        formatter: UnitFormatter,
        uses24Hours: Bool? = nil,
        now: Date = Date(),
        radarStart: Date? = nil,
        radarPeakMmH: Double? = nil,
        officialWarnings: [WeatherAdvisory] = [],
        forecastFetchedAt: Date? = nil,
        isStaleForecast: Bool = false,
        warningsFetchedAt: Date? = nil
    ) {
        guard let center else { return }
        let cooldowns = preferences.alertCooldowns
        let cooldownEntries = preferences.alertCooldownEntries
        guard let notification = AlertEngine.evaluate(
            comparison: comparison,
            city: city,
            settings: settings,
            formatter: formatter,
            now: now,
            radarStart: radarStart,
            radarPeakMmH: radarPeakMmH,
            officialWarnings: officialWarnings,
            forecastFetchedAt: forecastFetchedAt,
            isStaleForecast: isStaleForecast,
            warningsFetchedAt: warningsFetchedAt,
            lastFingerprint: preferences.lastAlertFingerprint,
            lastSentAt: preferences.lastAlertAt,
            cooldowns: cooldowns,
            cooldownEntries: cooldownEntries,
            uses24Hours: uses24Hours
        ) else { return }

        let payload = AlertNotificationPayload.build(notification: notification, cityID: city.id)
        let requestID = payload.identifier
        evaluationTasks[requestID]?.cancel()
        nextEvaluationToken &+= 1
        let token = nextEvaluationToken
        evaluationTokens[requestID] = token
        evaluationTasks[requestID] = Task { @MainActor [weak self] in
            defer {
                if let self, self.evaluationTokens[requestID] == token {
                    self.evaluationTasks.removeValue(forKey: requestID)
                    self.evaluationTokens.removeValue(forKey: requestID)
                }
            }
            guard let self, !Task.isCancelled else { return }
            let authStatus = await center.notificationSettings().authorizationStatus
            guard !Task.isCancelled else { return }
            let isAuthorized = authStatus == .authorized || authStatus == .provisional
            guard isAuthorized else {
                if authStatus == .denied {
                    self.permissionDenied = true
                }
                return
            }

            // Re-check enabled state, per-kind toggles, quiet hours, and escalation-aware cooldown after async lookup.
            let latestSettings = self.preferences.alertSettings
            guard latestSettings.divergenceAlertsEnabled else { return }
            switch notification.kind {
            case .severeWeather:
                guard latestSettings.severeWeatherAlertsEnabled else { return }
            case .rainStarting:
                guard latestSettings.rainStartingAlertsEnabled else { return }
            case .divergence:
                break
            }
            if latestSettings.quietHoursEnabled,
               AlertEngine.isInQuietHours(
                   date: now,
                   startHour: latestSettings.quietHoursStartHour,
                   endHour: latestSettings.quietHoursEndHour,
                   timeZone: .current
               ) {
                return
            }

            let latestEntries = self.preferences.alertCooldownEntries
            let latestCooldowns = self.preferences.alertCooldowns
            if AlertEngine.isSuppressedByCooldown(
                notification,
                now: now,
                cooldownEntries: latestEntries,
                cooldowns: latestCooldowns,
                lastFingerprint: self.preferences.lastAlertFingerprint,
                lastSentAt: self.preferences.lastAlertAt
            ) {
                return
            }

            let content = UNMutableNotificationContent()
            content.title = notification.title
            content.body = notification.body
            content.sound = .default
            content.threadIdentifier = payload.threadIdentifier
            content.interruptionLevel = payload.interruptionTier == .timeSensitive ? .timeSensitive : .active
            content.relevanceScore = payload.relevanceScore
            content.userInfo = payload.userInfo

            let request = UNNotificationRequest(
                identifier: requestID,
                content: content,
                trigger: nil
            )
            do {
                try await center.add(request)
                // Re-read cooldown maps after awaiting delivery so concurrent alerts for other kinds never clobber each other.
                var persistedEntries = self.preferences.alertCooldownEntries
                var persistedCooldowns = self.preferences.alertCooldowns
                persistedEntries[notification.cooldownKey] = AlertCooldownEntry(
                    sentAt: now,
                    severityRank: notification.severityRank,
                    fingerprint: notification.fingerprint
                )
                persistedCooldowns[notification.fingerprint] = now
                self.preferences.alertCooldownEntries = persistedEntries
                self.preferences.alertCooldowns = persistedCooldowns
                self.preferences.lastAlertFingerprint = notification.fingerprint
                self.preferences.lastAlertAt = now
            } catch {
                // Leave cooldown unconsumed if notification delivery fails.
            }
        }
    }
}

extension NotificationService: UNUserNotificationCenterDelegate {
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        [.banner, .sound]
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let deepLink = AlertNotificationPayload.parseDeepLink(
            userInfo: response.notification.request.content.userInfo
        )
        await MainActor.run {
            if let onOpenCityAndTab = self.onOpenCityAndTab {
                onOpenCityAndTab(deepLink.cityID, deepLink.tab)
            } else {
                self.onOpenTab?(deepLink.tab)
            }
        }
    }
}
