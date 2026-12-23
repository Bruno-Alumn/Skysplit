// SPDX-License-Identifier: LGPL-3.0-only
import AppKit
import Foundation

enum UpdateStatus: Equatable {
    /// Nothing newer that we know of.
    case idle
    case checking
    /// Just checked: this version is the latest one.
    case upToDate
    case available(AppRelease)
    /// GitHub couldn't be reached.
    case failed
    /// On its way. The app then quits and opens again by itself.
    case installing(AppRelease)
    case installFailed(AppRelease, UpdateFailure)
}

/// Looks for a newer version of the app in the releases of Skysplit on GitHub, and installs it when the user says so.
@MainActor
final class UpdateChecker: ObservableObject {
    @Published private(set) var status = UpdateStatus.idle
    /// The check that is running was asked for by the user, who waits for its answer.
    private(set) var isManualCheck = false

    /// `CFBundleShortVersionString`. Nil when the app is not run from its bundle.
    let currentVersion: String?

    private let preferences: Preferences
    private let session: URLSession
    private let isAutomatic: Bool

    /// - Parameter isAutomatic: false never asks GitHub by itself, for snapshots.
    init(
        preferences: Preferences = Preferences(),
        currentVersion: String? = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
        isAutomatic: Bool = true
    ) {
        self.preferences = preferences
        self.currentVersion = currentVersion
        self.isAutomatic = isAutomatic

        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        // GitHub rejects requests that don't say who they come from.
        configuration.httpAdditionalHeaders = [
            "User-Agent": ForecastAPI.userAgent,
            "Accept": "application/vnd.github+json",
        ]
        session = URLSession(configuration: configuration)

        // What the last check found is still true after the app is opened again, unless it was updated since.
        if isAutomatic, let release = preferences.latestRelease, isNewer(release) {
            status = .available(release)
        }
    }

    var availableRelease: AppRelease? {
        switch status {
        case let .available(release), let .installFailed(release, _): return release
        default: return nil
        }
    }

    var isBusy: Bool {
        if case .installing = status { return true }
        return status == .checking
    }

    /// Called every minute. Asks GitHub twice a day at most.
    func checkIfDue(now: Date = Date()) {
        guard isAutomatic, currentVersion != nil, !isBusy else { return }
        guard ReleaseCheck.isDue(lastCheck: preferences.lastUpdateCheck, now: now) else { return }
        Task { await check(isManual: false) }
    }

    /// - Parameter isManual: the user asked: the answer is shown even when there is nothing new.
    @discardableResult
    func check(isManual: Bool = true) async -> UpdateStatus {
        guard !isBusy else { return status }
        let previous = status
        isManualCheck = isManual
        status = .checking
        // A failure counts too: GitHub is not asked again every minute while offline.
        preferences.lastUpdateCheck = Date()
        do {
            let (data, response) = try await session.data(from: ReleaseCheck.latestReleaseURL)
            if let code = (response as? HTTPURLResponse)?.statusCode, !(200..<300).contains(code) {
                throw URLError(.badServerResponse)
            }
            let release = try ReleaseCheck.latestRelease(from: data)
            preferences.latestRelease = release
            if let release, isNewer(release) {
                status = .available(release)
            } else {
                status = isManual ? .upToDate : .idle
            }
        } catch {
            // What was found earlier is still worth showing.
            if case .available = previous, !isManual {
                status = previous
            } else {
                status = isManual ? .failed : .idle
            }
        }
        return status
    }

    /// Hides "You're up to date" and the like, once read.
    func dismiss() {
        if status == .upToDate || status == .failed { status = .idle }
    }

    /// Downloads the new version, puts it in place of this one and opens it.
    ///
    /// - Returns: what went wrong. Otherwise the app is about to quit.
    @discardableResult
    func install(_ release: AppRelease) async -> UpdateFailure? {
        guard !isBusy, let currentVersion else { return nil }
        status = .installing(release)
        do {
            let app = try await UpdateInstaller.install(release, current: currentVersion, session: session)
            UpdateInstaller.relaunch(app)
            return nil
        } catch {
            let failure = error as? UpdateFailure ?? .notWritable
            status = .installFailed(release, failure)
            return failure
        }
    }

    /// When the app can't do it by itself.
    func openPage(of release: AppRelease) {
        NSWorkspace.shared.open(release.pageURL ?? release.downloadURL)
    }

    private func isNewer(_ release: AppRelease) -> Bool {
        currentVersion.map { ReleaseCheck.isNewer(release, than: $0) } ?? false
    }
}
