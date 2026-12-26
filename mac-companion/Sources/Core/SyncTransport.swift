// SPDX-License-Identifier: LGPL-3.0-only
import Foundation
import Network

enum SyncTransportError: Error, Equatable {
    case timedOut
    /// The other device can't be reached, or refuses the connection: Skysplit is not listening there.
    case unreachable(String)
    /// The connection was closed without an answer. That's what a device does with a frame it doesn't accept:
    /// another passphrase, or a clock that is more than 15 minutes off.
    case noReply
    case frameTooLarge
}

enum SyncTransport {
    /// A bundle is a few kilobytes. Strict 512 KB bound prevents OOM DoS and matches Android.
    static let maxFrameBytes = SyncCrypto.maxFrameBytes
    static let newline = UInt8(ascii: "\n")

    enum SplitResult: Equatable {
        case incomplete
        case line(String, rest: Data)
        case tooLarge
    }

    /// Splits the first line while enforcing `maxFrameBytes` before decoding any string.
    static func splitBoundedLine(_ buffer: Data, maxBytes: Int = maxFrameBytes) -> SplitResult {
        if let end = buffer.firstIndex(of: newline) {
            let lineLen = buffer.distance(from: buffer.startIndex, to: end)
            var sliceEnd = end
            if lineLen > 0, buffer[buffer.index(before: end)] == UInt8(ascii: "\r") {
                sliceEnd = buffer.index(before: end)
            }
            let effectiveLen = buffer.distance(from: buffer.startIndex, to: sliceEnd)
            guard effectiveLen <= maxBytes else { return .tooLarge }
            let line = String(decoding: buffer[buffer.startIndex..<sliceEnd], as: UTF8.self)
            return .line(line, rest: Data(buffer[buffer.index(after: end)...]))
        }
        if buffer.count > maxBytes {
            return .tooLarge
        }
        return .incomplete
    }

    /// - Returns: the first line of the buffer without its end, and what follows it. Nil when no line is complete or over limit.
    static func splitLine(_ buffer: Data) -> (line: String, rest: Data)? {
        if case let .line(line, rest) = splitBoundedLine(buffer) {
            return (line, rest)
        }
        return nil
    }

    /// "100.101.102.103" for a connection from 100.101.102.103%utun4 or ::ffff:100.101.102.103.
    static func host(of endpoint: NWEndpoint?) -> String? {
        guard case let .hostPort(host, _)? = endpoint else { return nil }
        var text: String
        switch host {
        case let .ipv4(address): text = "\(address)"
        case let .ipv6(address): text = "\(address)"
        case let .name(name, _): text = name
        @unknown default: return nil
        }
        if text.hasPrefix("["), text.hasSuffix("]"), text.count >= 2 {
            text = String(text.dropFirst().dropLast())
        }
        if let scope = text.firstIndex(of: "%") { text = String(text[..<scope]) }
        if text.lowercased().hasPrefix("::ffff:"), TailscaleNetwork.ipv4Bytes(String(text.dropFirst(7))) != nil {
            text = String(text.dropFirst(7))
        }
        return text
    }

    static func tcpParameters(connectionTimeout: TimeInterval? = nil) -> NWParameters {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        if let connectionTimeout { tcp.connectionTimeout = max(1, Int(connectionTimeout.rounded(.up))) }
        return NWParameters(tls: nil, tcp: tcp)
    }
}

// MARK: - Listening

/// Answers the frames other devices send, one line each.
final class SyncListener: @unchecked Sendable {
    enum State: Equatable, Sendable {
        case ready(port: UInt16)
        case failed(String)
        case stopped
    }

    /// Given a frame and the address it comes from, returns the frame to answer with. Nil closes the connection.
    typealias Handler = @Sendable (_ frame: String, _ remoteHost: String?) async -> String?

    private static let maxConnections = 16
    /// Maximum frames processed on a single TCP connection (prevents slot-exhaustion abuse).
    private static let maxFramesPerConnection = 32
    /// A sync takes well under a second. A connection that stays open longer is closed.
    private static let connectionLifetime: TimeInterval = 20

    private let queue = DispatchQueue(label: "io.github.brunoalumn.skysplit.sync.listener")
    private var listener: NWListener?
    private var connections: [ObjectIdentifier: NWConnection] = [:]
    /// Counts the calls to `start` and `stop`: only the last one gets its way.
    private var generation = 0

    deinit {
        connections.values.forEach { $0.cancel() }
        listener?.cancel()
    }

    /// - Parameters:
    ///   - port: 0 lets the system choose one, which `onState` then tells.
    ///   - loopbackOnly: only this Mac can connect. For tests.
    ///   - serviceName: advertised as `_skysplit-sync._tcp` on the local network. Nil advertises nothing.
    func start(
        port: UInt16,
        loopbackOnly: Bool = false,
        serviceName: String? = nil,
        onState: @escaping @Sendable (State) -> Void,
        handler: @escaping Handler
    ) {
        queue.async {
            self.generation += 1
            let generation = self.generation
            // The port is only free once what listened on it is gone.
            self.close {
                guard self.generation == generation else { return }
                self.open(port: port, loopbackOnly: loopbackOnly, serviceName: serviceName, onState: onState, handler: handler)
            }
        }
    }

    private func open(
        port: UInt16,
        loopbackOnly: Bool,
        serviceName: String?,
        onState: @escaping @Sendable (State) -> Void,
        handler: @escaping Handler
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
        if let serviceName {
            listener.service = NWListener.Service(name: serviceName, type: SyncCrypto.bonjourType)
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
            self?.accept(connection, handler: handler)
        }
        self.listener = listener
        listener.start(queue: queue)
    }

    func stop(onState: (@Sendable (State) -> Void)? = nil) {
        queue.async {
            self.generation += 1
            self.close { onState?(.stopped) }
        }
    }

    /// Closes the connections and stops listening.
    ///
    /// - Parameter then: called on the queue, once, when the port is free again.
    private func close(then: @escaping () -> Void) {
        connections.values.forEach { $0.cancel() }
        connections = [:]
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
        // Should the listener never say that it is gone.
        queue.asyncAfter(deadline: .now() + 2, execute: finish)
    }

    private func accept(_ connection: NWConnection, handler: @escaping Handler) {
        guard connections.count < Self.maxConnections else {
            connection.cancel()
            return
        }
        let id = ObjectIdentifier(connection)
        connections[id] = connection
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed:
                connection.cancel()
            case .cancelled:
                self?.queue.async { self?.connections[id] = nil }
            default:
                break
            }
        }
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + Self.connectionLifetime) { [weak connection] in
            connection?.cancel()
        }
        pump(connection, buffer: Data(), isFinished: false, framesHandled: 0, handler: handler)
    }

    /// Answers the lines that are complete, then waits for more.
    private func pump(
        _ connection: NWConnection,
        buffer: Data,
        isFinished: Bool,
        framesHandled: Int,
        handler: @escaping Handler
    ) {
        switch SyncTransport.splitBoundedLine(buffer) {
        case .tooLarge:
            connection.cancel()
            return
        case let .line(line, rest):
            let nextCount = framesHandled + 1
            guard nextCount <= Self.maxFramesPerConnection else {
                connection.cancel()
                return
            }
            if line.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                pump(connection, buffer: rest, isFinished: isFinished, framesHandled: nextCount, handler: handler)
                return
            }
            let remoteHost = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
            Task { [weak self] in
                guard let reply = await handler(line, remoteHost),
                      reply.utf8.count <= SyncTransport.maxFrameBytes else {
                    connection.cancel()
                    return
                }
                connection.send(content: Data((reply + "\n").utf8), completion: .contentProcessed { error in
                    guard let self, error == nil else {
                        connection.cancel()
                        return
                    }
                    self.queue.async {
                        self.pump(connection, buffer: rest, isFinished: isFinished, framesHandled: nextCount, handler: handler)
                    }
                })
            }
            return
        case .incomplete:
            break
        }
        guard !isFinished, buffer.count <= SyncTransport.maxFrameBytes else {
            connection.cancel()
            return
        }
        connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, _, isComplete, error in
            guard let self else {
                connection.cancel()
                return
            }
            var buffer = buffer
            if let data {
                if buffer.count + data.count > SyncTransport.maxFrameBytes + 2,
                   buffer.firstIndex(of: SyncTransport.newline) == nil,
                   data.firstIndex(of: SyncTransport.newline) == nil {
                    connection.cancel()
                    return
                }
                buffer.append(data)
            }
            self.pump(connection, buffer: buffer, isFinished: isComplete || error != nil, framesHandled: framesHandled, handler: handler)
        }
    }
}

// MARK: - Asking

enum SyncClient {
    static let defaultTimeout: TimeInterval = 6

    struct ExchangeResponse: Sendable {
        let reply: String
        let connectedHost: String?
    }

    /// Connects first, inspects the actual connected peer IP (`currentPath?.remoteEndpoint`), builds the
    /// outgoing frame with `frameForConnectedHost`, sends it, and waits for the reply line.
    /// This guarantees blank-passphrase API keys are NEVER transmitted until the connected TCP socket IP is verified.
    static func exchangeWithVerifiedPeer(
        with endpoint: NWEndpoint,
        timeout: TimeInterval = defaultTimeout,
        frameForConnectedHost: @escaping @Sendable (String?) throws -> String
    ) async throws -> ExchangeResponse {
        try Task.checkCancellation()
        let connection = NWConnection(to: endpoint, using: SyncTransport.tcpParameters(connectionTimeout: timeout))
        let queue = DispatchQueue(label: "io.github.brunoalumn.skysplit.sync.client")
        let outcome = SyncOutcome<ExchangeResponse>()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<ExchangeResponse, Error>) in
                outcome.onResult = { result in
                    connection.stateUpdateHandler = nil
                    connection.cancel()
                    continuation.resume(with: result)
                }
                connection.stateUpdateHandler = { state in
                    switch state {
                    case .ready:
                        let connectedHost = SyncTransport.host(of: connection.currentPath?.remoteEndpoint ?? connection.endpoint)
                        let frame: String
                        do {
                            frame = try frameForConnectedHost(connectedHost)
                        } catch {
                            outcome.finish(.failure(error))
                            return
                        }
                        guard frame.utf8.count <= SyncTransport.maxFrameBytes else {
                            outcome.finish(.failure(SyncTransportError.frameTooLarge))
                            return
                        }
                        connection.send(content: Data((frame + "\n").utf8), completion: .contentProcessed { error in
                            if let error {
                                outcome.finish(.failure(SyncTransportError.unreachable(error.localizedDescription)))
                            } else {
                                receiveLine(from: connection, connectedHost: connectedHost, buffer: Data(), outcome: outcome)
                            }
                        })
                    case let .waiting(error), let .failed(error):
                        // "Waiting" is where a refused connection stays: there is no use in waiting.
                        outcome.finish(.failure(SyncTransportError.unreachable(error.localizedDescription)))
                    case .cancelled:
                        outcome.finish(.failure(SyncTransportError.noReply))
                    default:
                        break
                    }
                }
                connection.start(queue: queue)
                queue.asyncAfter(deadline: .now() + timeout) {
                    outcome.finish(.failure(SyncTransportError.timedOut))
                }
            }
        } onCancel: {
            outcome.finish(.failure(CancellationError()))
        }
    }

    /// Sends one frame and waits for the one that answers it.
    ///
    /// - Parameter timeout: for all of it. A phone that sleeps doesn't answer, and doesn't refuse either.
    static func exchange(
        with endpoint: NWEndpoint,
        frame: String,
        timeout: TimeInterval = defaultTimeout
    ) async throws -> String {
        let response = try await exchangeWithVerifiedPeer(with: endpoint, timeout: timeout) { _ in frame }
        return response.reply
    }

    static func exchange(
        host: String,
        port: UInt16 = SyncCrypto.port,
        frame: String,
        timeout: TimeInterval = defaultTimeout
    ) async throws -> String {
        let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port) ?? .any)
        return try await exchange(with: endpoint, frame: frame, timeout: timeout)
    }

    private static func receiveLine(
        from connection: NWConnection,
        connectedHost: String?,
        buffer: Data,
        outcome: SyncOutcome<ExchangeResponse>
    ) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { data, _, isComplete, error in
            var buffer = buffer
            if let data {
                if buffer.count + data.count > SyncTransport.maxFrameBytes + 2,
                   buffer.firstIndex(of: SyncTransport.newline) == nil,
                   data.firstIndex(of: SyncTransport.newline) == nil {
                    outcome.finish(.failure(SyncTransportError.frameTooLarge))
                    return
                }
                buffer.append(data)
            }
            switch SyncTransport.splitBoundedLine(buffer) {
            case let .line(line, _):
                outcome.finish(.success(ExchangeResponse(reply: line, connectedHost: connectedHost)))
            case .tooLarge:
                outcome.finish(.failure(SyncTransportError.frameTooLarge))
            case .incomplete:
                if isComplete || error != nil {
                    outcome.finish(.failure(SyncTransportError.noReply))
                } else {
                    receiveLine(from: connection, connectedHost: connectedHost, buffer: buffer, outcome: outcome)
                }
            }
        }
    }
}

/// The answer, the failure or the timeout: whichever comes first, and only that one.
private final class SyncOutcome<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var handler: ((Result<Value, Error>) -> Void)?
    private var pending: Result<Value, Error>?
    private var isFinished = false

    /// Called once. If the outcome is already known, right away.
    var onResult: ((Result<Value, Error>) -> Void)? {
        get { nil }
        set {
            lock.lock()
            let result = pending
            pending = nil
            if result == nil { handler = newValue }
            lock.unlock()
            if let result { newValue?(result) }
        }
    }

    func finish(_ result: Result<Value, Error>) {
        lock.lock()
        guard !isFinished else {
            lock.unlock()
            return
        }
        isFinished = true
        let handler = handler
        self.handler = nil
        if handler == nil { pending = result }
        lock.unlock()
        handler?(result)
    }
}
