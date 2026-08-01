import Foundation
import os.signpost

/// Signposts for the streaming coalescer. `streaming.networkDelta` fires per raw
/// text/thinking delta; `streaming.flush` fires per coalesced snapshot yielded
/// to the UI. In Instruments the first count must far exceed the second.
private let coalescerSignposter = OSSignposter(
    logHandle: OSLog(subsystem: "dev.jcodeforge.desktop", category: "Streaming")
)

/// Converts the bursty NDJSON event stream into bounded presentation snapshots.
/// Only adjacent text deltas of the same kind are merged. Every non-delta event
/// is an ordering barrier and flushes pending text before it is delivered.
public enum BridgeEventCoalescer {
    public static func stream(
        _ source: AsyncStream<BridgeEnvelope>,
        // 100 ms caps UI updates at ~10 Hz. Each flush still appends
        // incrementally to the live TextKit storage (O(delta)), but every
        // snapshot also re-lays-out the timeline and re-solves the window's
        // AutoLayout constraints — the dominant main-thread cost while
        // streaming. The previous 32 ms window (~30 Hz) made that layout
        // storm track the Java flush cadence almost 1:1 and saturated the
        // main thread (98%+ CPU on long replies). At 100 ms the same work
        // happens 3x less often; at typical LLM speeds (~150 chars/s) each
        // frame still adds ~15 chars, which reads as continuous text.
        interval: Duration = .milliseconds(100),
        maxCharacters: Int = 4_096
    ) -> AsyncStream<BridgeEnvelope> {
        AsyncStream { continuation in
            let state = State(
                continuation: continuation,
                interval: interval,
                maxCharacters: max(1, maxCharacters)
            )
            let driver = Task.detached {
                for await envelope in source {
                    guard !Task.isCancelled else { break }
                    await state.receive(envelope)
                }
                await state.finish()
            }
            continuation.onTermination = { _ in
                driver.cancel()
            }
        }
    }

    private actor State {
        private let continuation: AsyncStream<BridgeEnvelope>.Continuation
        private let interval: Duration
        private let maxCharacters: Int
        private var pendingEnvelope: BridgeEnvelope?
        private var pendingDelta = ""
        private var pendingCharacters = 0
        private var timer: Task<Void, Never>?
        private var ended = false

        init(
            continuation: AsyncStream<BridgeEnvelope>.Continuation,
            interval: Duration,
            maxCharacters: Int
        ) {
            self.continuation = continuation
            self.interval = interval
            self.maxCharacters = maxCharacters
        }

        func receive(_ envelope: BridgeEnvelope) {
            guard !ended else { return }
            guard Self.isDelta(envelope.type) else {
                flush()
                continuation.yield(envelope)
                return
            }

            let delta = BridgePayload(envelope.payload).string("delta") ?? ""
            guard !delta.isEmpty else { return }
            coalescerSignposter.emitEvent("streaming.networkDelta")

            if let pendingEnvelope,
               pendingEnvelope.type != envelope.type
                || pendingEnvelope.sessionId != envelope.sessionId
                || pendingEnvelope.projectId != envelope.projectId {
                flush()
            }

            // Keep the newest sequence/timestamp as the snapshot watermark.
            pendingEnvelope = envelope
            pendingDelta.append(delta)
            pendingCharacters += delta.count

            if pendingCharacters >= maxCharacters {
                flush()
            } else if timer == nil {
                scheduleTimer()
            }
        }

        func finish() {
            guard !ended else { return }
            flush()
            ended = true
            continuation.finish()
        }

        private func scheduleTimer() {
            let interval = interval
            timer = Task { [weak self] in
                do {
                    try await Task.sleep(for: interval)
                } catch {
                    return
                }
                guard !Task.isCancelled else { return }
                await self?.timerFired()
            }
        }

        private func timerFired() {
            timer = nil
            flush()
        }

        private func flush() {
            timer?.cancel()
            timer = nil
            guard let envelope = pendingEnvelope, !pendingDelta.isEmpty else {
                pendingEnvelope = nil
                pendingCharacters = 0
                return
            }
            var payload = envelope.payload
            payload["delta"] = pendingDelta
            coalescerSignposter.emitEvent("streaming.flush")
            continuation.yield(BridgeEnvelope(
                protocolVersion: envelope.protocolVersion,
                requestId: envelope.requestId,
                projectId: envelope.projectId,
                sessionId: envelope.sessionId,
                sequence: envelope.sequence,
                timestamp: envelope.timestamp,
                type: envelope.type,
                payload: payload
            ))
            pendingEnvelope = nil
            pendingDelta.removeAll(keepingCapacity: true)
            pendingCharacters = 0
        }

        private static func isDelta(_ type: String) -> Bool {
            type == BridgeProtocol.Event.streamTextDelta
                || type == BridgeProtocol.Event.streamThinkingDelta
        }
    }
}
