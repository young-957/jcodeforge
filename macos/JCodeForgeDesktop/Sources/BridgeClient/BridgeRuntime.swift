import Foundation
import os

/// Owns the Java Bridge Host child process and the NDJSON wire. Request/response
/// is correlated by `requestId` via one-shot continuations; unsolicited session
/// events are fanned out to per-session `AsyncStream`s.
///
/// Lock-protected storage (rather than an actor) keeps the read loop and the
/// subscriber fan-out free of actor reentrancy, which matters because permission
/// responses must be writable while a prompt's events are still streaming.
public final class BridgeRuntime: @unchecked Sendable {
    private struct PendingRequest {
        let continuation: CheckedContinuation<BridgeEnvelope, any Error>
        var timeoutTask: Task<Void, Never>?
    }

    private let codec = BridgeCodec()
    private var process: Process?
    private var stdin: FileHandle?
    private var stdoutRead: FileHandle?
    private var stderrRead: FileHandle?

    private let pending = OSAllocatedUnfairLock(initialState: [String: PendingRequest]())
    private let subscribers = OSAllocatedUnfairLock(initialState: [String: [UUID: AsyncStream<BridgeEnvelope>.Continuation]]())
    private let writeLock = OSAllocatedUnfairLock(initialState: ())
    private let idLock = OSAllocatedUnfairLock(initialState: 0)
    private let generationLock = OSAllocatedUnfairLock(initialState: 0)
    private let stateLock = OSAllocatedUnfairLock(initialState: BridgeRuntimeState.notStarted)
    private let stderrLock = OSAllocatedUnfairLock(initialState: [String]())
    private let (stateStream, stateContinuation) = AsyncStream.makeStream(of: BridgeRuntimeState.self)

    private var readTask: Task<Void, Never>?
    private var stderrTask: Task<Void, Never>?

    public init() {}

    // MARK: - Lifecycle

    public func launch(executable: String, arguments: [String], workingDirectory: String? = nil) throws {
        let generation = generationLock.withLock { value in
            value += 1
            return value
        }
        setState(.starting)
        let process = Process()
        process.executableURL = URL(fileURLWithPath: executable)
        process.arguments = arguments
        if let workingDirectory {
            process.currentDirectoryURL = URL(fileURLWithPath: workingDirectory)
        }

        let stdinPipe = Pipe()
        let stdoutPipe = Pipe()
        let stderrPipe = Pipe()
        process.standardInput = stdinPipe
        process.standardOutput = stdoutPipe
        process.standardError = stderrPipe

        do {
            try process.run()
        } catch {
            setState(.failed)
            throw BridgeError.processLaunchFailed(error.localizedDescription)
        }

        self.process = process
        self.stdin = stdinPipe.fileHandleForWriting
        self.stdoutRead = stdoutPipe.fileHandleForReading
        self.stderrRead = stderrPipe.fileHandleForReading
        setState(.running)

        startReader(handle: stdoutPipe.fileHandleForReading, generation: generation)
        startStderrReader(handle: stderrPipe.fileHandleForReading, generation: generation)

        // Detect process exit even if stdout stays open briefly.
        Task.detached { [weak self] in
            process.waitUntilExit()
            self?.handleProcessExit(generation: generation)
        }
    }

    public func terminate() {
        // Invalidate callbacks belonging to this process before a replacement
        // can launch. Without a generation check, the old waitUntilExit task
        // can observe the new runtime as running and incorrectly close it.
        generationLock.withLock { $0 += 1 }
        readTask?.cancel()
        stderrTask?.cancel()
        try? stdin?.close()
        process?.terminate()
        failPending(with: BridgeError.hostClosed)
    }

    public var state: BridgeRuntimeState {
        stateLock.withLock { $0 }
    }

    public func stateChanges() -> AsyncStream<BridgeRuntimeState> {
        stateStream
    }

    public func stderrLines() -> [String] {
        stderrLock.withLock { $0 }
    }

    // MARK: - Requests

    public func sendRequest(
        _ type: String,
        payload: [String: Any] = [:],
        sessionId: String? = nil,
        projectId: String? = nil,
        timeout seconds: TimeInterval = 60
    ) async throws -> BridgeEnvelope {
        let requestId = nextRequestId()
        let data = try codec.encode(
            type: type, requestId: requestId, projectId: projectId,
            sessionId: sessionId, sequence: nil, payload: payload
        )
        return try await awaitResult(
            requestId: requestId,
            data: data,
            timeout: seconds
        )
    }

    private func awaitResult(
        requestId: String,
        data: Data,
        timeout seconds: TimeInterval
    ) async throws -> BridgeEnvelope {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<BridgeEnvelope, any Error>) in
                guard !Task.isCancelled else {
                    cont.resume(throwing: CancellationError())
                    return
                }
                pending.withLock {
                    $0[requestId] = PendingRequest(continuation: cont, timeoutTask: nil)
                }
                do {
                    try writeLine(data)
                } catch {
                    let failed = pending.withLock { $0.removeValue(forKey: requestId) }
                    failed?.timeoutTask?.cancel()
                    failed?.continuation.resume(throwing: error)
                    return
                }

                let timeoutTask = Task.detached { [weak self] in
                    do {
                        try await Task.sleep(for: .seconds(seconds))
                    } catch {
                        return
                    }
                    self?.timeOutPendingRequest(requestId)
                }
                let retained = pending.withLock { requests -> Bool in
                    guard var request = requests[requestId] else { return false }
                    request.timeoutTask = timeoutTask
                    requests[requestId] = request
                    return true
                }
                if !retained { timeoutTask.cancel() }
            }
        } onCancel: { [weak self] in
            self?.cancelPendingRequest(requestId)
        }
    }

    private func cancelPendingRequest(_ requestId: String) {
        let request = pending.withLock { $0.removeValue(forKey: requestId) }
        request?.timeoutTask?.cancel()
        request?.continuation.resume(throwing: CancellationError())
    }

    private func timeOutPendingRequest(_ requestId: String) {
        let request = pending.withLock { $0.removeValue(forKey: requestId) }
        request?.continuation.resume(throwing: BridgeError.timeout)
    }

    // MARK: - Session event streams

    public func events(for sessionId: String) -> AsyncStream<BridgeEnvelope> {
        let id = UUID()
        let (stream, continuation) = AsyncStream.makeStream(of: BridgeEnvelope.self)
        subscribers.withLock { $0[sessionId, default: [:]][id] = continuation }
        continuation.onTermination = { [weak self] _ in
            _ = self?.subscribers.withLock { $0[sessionId]?.removeValue(forKey: id) }
        }
        return stream
    }

    // MARK: - Internals

    private func nextRequestId() -> String {
        "r\(idLock.withLock { counter in counter += 1; return counter })"
    }

    private func writeLine(_ data: Data) throws {
        guard let stdin else { throw BridgeError.hostClosed }
        let line = data + Data([0x0A])
        writeLock.withLock { _ in
            stdin.write(line)
        }
    }

    private func startReader(handle: FileHandle, generation: Int) {
        readTask = Task.detached { [weak self] in
            var buffer = Data()
            while !Task.isCancelled {
                let chunk = handle.availableData
                if chunk.isEmpty { break } // EOF
                buffer.append(chunk)
                var consumedThrough = buffer.startIndex
                while let newline = buffer[consumedThrough...].firstIndex(of: 0x0A) {
                    let lineData = buffer.subdata(in: consumedThrough..<newline)
                    consumedThrough = buffer.index(after: newline)
                    guard !lineData.isEmpty else { continue }
                    if let envelope = try? self?.codec.decode(lineData) {
                        self?.handleLine(envelope)
                    }
                }
                if consumedThrough > buffer.startIndex {
                    buffer.removeSubrange(buffer.startIndex..<consumedThrough)
                }
            }
            self?.handleEOF(generation: generation)
        }
    }

    private func startStderrReader(handle: FileHandle, generation: Int) {
        stderrTask = Task.detached { [weak self] in
            var buffer = Data()
            while !Task.isCancelled {
                let chunk = handle.availableData
                if chunk.isEmpty { break }
                buffer.append(chunk)
                var consumedThrough = buffer.startIndex
                while let newline = buffer[consumedThrough...].firstIndex(of: 0x0A) {
                    let lineData = buffer.subdata(in: consumedThrough..<newline)
                    consumedThrough = buffer.index(after: newline)
                    if let line = String(data: lineData, encoding: .utf8), !line.isEmpty {
                        self?.appendStderr(line)
                    }
                }
                if consumedThrough > buffer.startIndex {
                    buffer.removeSubrange(buffer.startIndex..<consumedThrough)
                }
            }
        }
    }

    private func handleLine(_ envelope: BridgeEnvelope) {
        // Correlated result/error: resume the waiting request.
        if let requestId = envelope.requestId {
            let request = pending.withLock { $0.removeValue(forKey: requestId) }
            if let request {
                request.timeoutTask?.cancel()
                if envelope.type == BridgeProtocol.Event.error {
                    let err = BridgeErrorPayload(envelope)
                    request.continuation.resume(
                        throwing: BridgeError.requestFailed(code: err.code, message: err.message)
                    )
                } else {
                    request.continuation.resume(returning: envelope)
                }
                return
            }
        }
        // Unsolicited session event: fan out to subscribers.
        if let sessionId = envelope.sessionId {
            let snapshot = subscribers.withLock { $0[sessionId] ?? [:] }
            for (_, continuation) in snapshot {
                continuation.yield(envelope)
            }
        }
    }

    private func handleEOF(generation: Int) {
        guard isCurrentGeneration(generation) else { return }
        failPending(with: BridgeError.hostClosed)
        setState(.terminated)
    }

    private func failPending(with error: any Error) {
        let waiting = pending.withLock { dict -> [PendingRequest] in
            let values = Array(dict.values)
            dict.removeAll()
            return values
        }
        for request in waiting {
            request.timeoutTask?.cancel()
            request.continuation.resume(throwing: error)
        }
    }

    private func handleProcessExit(generation: Int) {
        guard isCurrentGeneration(generation) else { return }
        if state != .terminated {
            handleEOF(generation: generation)
        }
    }

    private func isCurrentGeneration(_ generation: Int) -> Bool {
        generationLock.withLock { $0 == generation }
    }

    private func appendStderr(_ line: String) {
        stderrLock.withLock { lines in
            lines.append(line)
            if lines.count > 500 {
                lines.removeFirst(lines.count - 500)
            }
        }
    }

    private func setState(_ next: BridgeRuntimeState) {
        stateLock.withLock { $0 = next }
        stateContinuation.yield(next)
    }

    deinit {
        readTask?.cancel()
        stderrTask?.cancel()
    }
}
