// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import Network

/// Lightweight read-only HTTP/1.1 TCP server on port `47836` for Home Assistant local / Tailscale integration.
/// Pure `Foundation` + `Network` (zero `AppKit`/`Cocoa` imports) so macOS and iOS/iPadOS share it directly.
///
/// Security invariants:
/// - Strictly rejects clients outside loopback, Tailscale (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`), and private LAN.
/// - Caps request size to `HomeAssistantAPI.maxRequestBytes` (`8 KB`).
/// - GET-only (`405` for all other methods); never exposes API keys or sync passphrases.
/// - Bounded concurrency (`defaultMaxConnections = 16`), strict slowloris header-read deadline (`5s`),
///   and short total connection lifetime (`10s`) with zero leaked timers or connections on `stop()`.
final class HomeAssistantServer: @unchecked Sendable {
    enum State: Equatable, Sendable {
        case ready(port: UInt16)
        case failed(String)
        case stopped
    }

    typealias SnapshotProvider = @Sendable () async -> HomeAssistantSnapshot

    static let defaultMaxConnections = 16
    static let defaultHeaderReadTimeout: TimeInterval = 5.0
    static let defaultConnectionLifetime: TimeInterval = 10.0

    private final class ConnectionSlot {
        let connection: NWConnection
        var headerDeadline: DispatchWorkItem?
        var lifetimeDeadline: DispatchWorkItem?
        var isClosing = false

        init(connection: NWConnection) {
            self.connection = connection
        }

        func cancelHeaderDeadline() {
            headerDeadline?.cancel()
            headerDeadline = nil
        }

        func cancelAllDeadlines() {
            headerDeadline?.cancel()
            headerDeadline = nil
            lifetimeDeadline?.cancel()
            lifetimeDeadline = nil
        }
    }

    private let maxConnections: Int
    private let headerReadTimeout: TimeInterval
    private let connectionLifetime: TimeInterval

    private let queue = DispatchQueue(label: "io.github.brunoalumn.skysplit.ha.server")
    private var listener: NWListener?
    private var connections: [ObjectIdentifier: ConnectionSlot] = [:]
    private let countLock = NSLock()
    private var trackedCount = 0
    private var generation = 0

    init(
        maxConnections: Int = HomeAssistantServer.defaultMaxConnections,
        headerReadTimeout: TimeInterval = HomeAssistantServer.defaultHeaderReadTimeout,
        connectionLifetime: TimeInterval = HomeAssistantServer.defaultConnectionLifetime
    ) {
        self.maxConnections = max(maxConnections, 1)
        self.headerReadTimeout = max(headerReadTimeout, 0.05)
        self.connectionLifetime = max(connectionLifetime, self.headerReadTimeout)
    }

    /// Current number of live tracked client connections (0 once stopped or idle).
    var activeConnectionCount: Int {
        countLock.lock()
        defer { countLock.unlock() }
        return trackedCount
    }

    deinit {
        for slot in connections.values {
            slot.cancelAllDeadlines()
            slot.connection.cancel()
        }
        listener?.cancel()
    }

    private func setTrackedCount(_ count: Int) {
        countLock.lock()
        trackedCount = count
        countLock.unlock()
    }

    /// Starts listening for read-only Home Assistant HTTP/1.1 GET requests.
    /// - Parameters:
    ///   - port: defaults to `47836` (`0` picks an ephemeral port for tests).
    ///   - loopbackOnly: binds strictly to `127.0.0.1` (used by unit tests).
    func start(
        port: UInt16 = HomeAssistantAPI.defaultPort,
        loopbackOnly: Bool = false,
        onState: @escaping @Sendable (State) -> Void,
        provider: @escaping SnapshotProvider
    ) {
        queue.async {
            self.generation += 1
            let gen = self.generation
            self.close {
                guard self.generation == gen else { return }
                self.open(port: port, loopbackOnly: loopbackOnly, onState: onState, provider: provider)
            }
        }
    }

    func stop(onState: (@Sendable (State) -> Void)? = nil) {
        queue.async {
            self.generation += 1
            self.close { onState?(.stopped) }
        }
    }

    private func open(
        port: UInt16,
        loopbackOnly: Bool,
        onState: @escaping @Sendable (State) -> Void,
        provider: @escaping SnapshotProvider
    ) {
        let parameters = SyncTransport.tcpParameters()
        parameters.allowLocalEndpointReuse = true
        let wanted = NWEndpoint.Port(rawValue: port) ?? .any
        let listener: NWListener
        do {
            if loopbackOnly {
                parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: wanted)
                listener = try NWListener(using: parameters)
            } else {
                listener = try NWListener(using: parameters, on: wanted)
            }
        } catch {
            onState(.failed(error.localizedDescription))
            return
        }

        listener.stateUpdateHandler = { [weak self, weak listener] state in
            switch state {
            case .ready:
                onState(.ready(port: listener?.port?.rawValue ?? port))
            case let .failed(error):
                onState(.failed(error.localizedDescription))
                self?.queue.async {
                    guard let self, self.listener === listener else { return }
                    self.close {}
                }
            default:
                break
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection, provider: provider)
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    private func close(then: @escaping () -> Void) {
        let existing = Array(connections.values)
        connections.removeAll()
        setTrackedCount(0)
        for slot in existing {
            slot.isClosing = true
            slot.cancelAllDeadlines()
            slot.connection.stateUpdateHandler = nil
            slot.connection.cancel()
        }
        guard let listener else {
            then()
            return
        }
        self.listener = nil
        var isDone = false
        let finish = {
            guard !isDone else { return }
            isDone = true
            then()
        }
        listener.newConnectionHandler = nil
        listener.stateUpdateHandler = { state in
            if case .cancelled = state { finish() }
        }
        listener.cancel()
        queue.asyncAfter(deadline: .now() + 2, execute: finish)
    }

    private func releaseSlot(_ id: ObjectIdentifier) {
        guard let slot = connections.removeValue(forKey: id) else { return }
        slot.isClosing = true
        slot.cancelAllDeadlines()
        setTrackedCount(connections.count)
    }

    private func cancelAndRelease(_ id: ObjectIdentifier, connection: NWConnection) {
        releaseSlot(id)
        connection.cancel()
    }

    private func accept(_ connection: NWConnection, provider: @escaping SnapshotProvider) {
        guard connections.count < maxConnections else {
            connection.cancel()
            return
        }
        let id = ObjectIdentifier(connection)
        let slot = ConnectionSlot(connection: connection)
        connections[id] = slot
        setTrackedCount(connections.count)

        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed:
                self?.cancelAndRelease(id, connection: connection)
            case .cancelled:
                self?.releaseSlot(id)
            default:
                break
            }
        }
        connection.start(queue: queue)

        // Strict slowloris header-read deadline: client must finish sending \r\n\r\n within `headerReadTimeout` (5s).
        let headerDeadline = DispatchWorkItem { [weak self, weak connection] in
            guard let self, let connection else { return }
            self.cancelAndRelease(id, connection: connection)
        }
        slot.headerDeadline = headerDeadline
        queue.asyncAfter(deadline: .now() + headerReadTimeout, execute: headerDeadline)

        // Overall connection lifetime cap (10s).
        let lifetimeDeadline = DispatchWorkItem { [weak self, weak connection] in
            guard let self, let connection else { return }
            self.cancelAndRelease(id, connection: connection)
        }
        slot.lifetimeDeadline = lifetimeDeadline
        queue.asyncAfter(deadline: .now() + connectionLifetime, execute: lifetimeDeadline)

        receiveRequest(on: connection, id: id, buffer: Data(), provider: provider)
    }

    private func receiveRequest(
        on connection: NWConnection,
        id: ObjectIdentifier,
        buffer: Data,
        provider: @escaping SnapshotProvider
    ) {
        guard let slot = connections[id], !slot.isClosing else { return }
        let remoteHost = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
        if let remoteHost, !HomeAssistantAPI.isAllowedClientIP(remoteHost) {
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 403, reason: "Forbidden", code: "forbidden"),
                on: connection,
                id: id
            )
            return
        }

        switch HomeAssistantAPI.parseRequest(buffer) {
        case .payloadTooLarge:
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                on: connection,
                id: id
            )
            return
        case .badRequest:
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 400, reason: "Bad Request", code: "bad_request"),
                on: connection,
                id: id
            )
            return
        case let .request(parsed):
            slot.cancelHeaderDeadline()
            dispatchParsedRequest(parsed, remoteHost: remoteHost, on: connection, id: id, provider: provider)
            return
        case .incomplete:
            break
        }

        let remainingBudget = HomeAssistantAPI.maxRequestBytes - buffer.count + 1
        guard remainingBudget > 0 else {
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                on: connection,
                id: id
            )
            return
        }

        connection.receive(minimumIncompleteLength: 1, maximumLength: min(4096, remainingBudget)) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            guard let slot = self.connections[id], !slot.isClosing else { return }
            var updated = buffer
            if let data {
                updated.append(data)
            }
            if updated.count > HomeAssistantAPI.maxRequestBytes {
                self.sendAndClose(
                    HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                    on: connection,
                    id: id
                )
                return
            }
            if isComplete || error != nil {
                slot.cancelHeaderDeadline()
                let host = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
                if error != nil || updated.isEmpty {
                    self.cancelAndRelease(id, connection: connection)
                    return
                }
                guard HomeAssistantAPI.isAllowedClientIP(host) else {
                    self.sendAndClose(
                        HomeAssistantAPI.errorResponse(status: 403, reason: "Forbidden", code: "forbidden"),
                        on: connection,
                        id: id
                    )
                    return
                }
                switch HomeAssistantAPI.parseRequest(updated) {
                case let .request(parsed):
                    self.dispatchParsedRequest(parsed, remoteHost: host, on: connection, id: id, provider: provider)
                case .payloadTooLarge:
                    self.sendAndClose(
                        HomeAssistantAPI.errorResponse(status: 413, reason: "Payload Too Large", code: "payload_too_large"),
                        on: connection,
                        id: id
                    )
                case .badRequest, .incomplete:
                    self.sendAndClose(
                        HomeAssistantAPI.errorResponse(status: 400, reason: "Bad Request", code: "bad_request"),
                        on: connection,
                        id: id
                    )
                }
                return
            }
            self.receiveRequest(on: connection, id: id, buffer: updated, provider: provider)
        }
    }

    private func dispatchParsedRequest(
        _ parsed: HomeAssistantAPI.HTTPRequest,
        remoteHost: String?,
        on connection: NWConnection,
        id: ObjectIdentifier,
        provider: @escaping SnapshotProvider
    ) {
        // Check IP allowlist and HTTP method strictly BEFORE invoking async snapshot provider.
        guard HomeAssistantAPI.isAllowedClientIP(remoteHost) else {
            sendAndClose(
                HomeAssistantAPI.errorResponse(status: 403, reason: "Forbidden", code: "forbidden"),
                on: connection,
                id: id
            )
            return
        }
        guard parsed.method == "GET" else {
            sendAndClose(
                HomeAssistantAPI.errorResponse(
                    status: 405,
                    reason: "Method Not Allowed",
                    code: "method_not_allowed",
                    extraHeaders: [("Allow", "GET")]
                ),
                on: connection,
                id: id
            )
            return
        }
        Task { [weak self] in
            let snapshot = await provider()
            let response = HomeAssistantAPI.route(parsed, remoteHost: remoteHost, snapshot: snapshot)
            self?.queue.async {
                guard let self, let slot = self.connections[id], !slot.isClosing else { return }
                self.sendAndClose(response, on: connection, id: id)
            }
        }
    }

    private func sendAndClose(
        _ response: HomeAssistantAPI.HTTPResponse,
        on connection: NWConnection,
        id: ObjectIdentifier
    ) {
        if let slot = connections[id] {
            slot.isClosing = true
            slot.cancelHeaderDeadline()
        }
        let payload = response.serialized()
        connection.send(content: payload, isComplete: true, completion: .contentProcessed { [weak self] _ in
            self?.queue.async {
                self?.cancelAndRelease(id, connection: connection)
            }
        })
    }
}
