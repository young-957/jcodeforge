import Testing
import Foundation
@testable import BridgeClient

@Suite struct BridgeClientTests {

    // MARK: - Codec

    @Test func envelopeRoundTrip() throws {
        let codec = BridgeCodec()
        let data = try codec.encode(
            type: "session.create", requestId: "r1", projectId: "p1",
            sessionId: nil, sequence: nil, payload: ["projectId": "p1"]
        )
        let env = try codec.decode(data)
        #expect(env.type == "session.create")
        #expect(env.requestId == "r1")
        #expect(env.projectId == "p1")
        #expect(env.payload["projectId"] as? String == "p1")
    }

    @Test func lifecycleProtocolNamesStayInSyncWithJavaHost() {
        #expect(BridgeProtocol.Request.sessionClose == "session.close")
        #expect(BridgeProtocol.Request.sessionDelete == "session.delete")
        #expect(BridgeProtocol.Request.permissionModeSet == "permission.mode.set")
    }

    @Test func decodeRecordedJavaInitializeResult() throws {
        let line = """
        {"protocolVersion":"1","requestId":"s1","timestamp":"2026-07-31T11:22:34.662Z","type":"result","payload":{"protocolVersion":"1","provider":"anthropic","model":"stub-model","capabilities":["streaming","permissions","diff","session_resume","model_catalog"],"runtime":{"java":{"available":true,"version":"openjdk 21"},"git":{"available":true,"version":"git 2.50"},"ripgrep":{"available":false,"error":"rg not found"}}}}
        """
        let env = try BridgeCodec().decode(Data(line.utf8))
        #expect(env.type == BridgeProtocol.Event.result)
        #expect(env.requestId == "s1")
        let result = InitializeResult(env)
        #expect(result.provider == "anthropic")
        #expect(result.capabilities.contains("permissions"))
        #expect(result.capabilities.contains("model_catalog"))
        #expect(result.runtime.java.available)
        #expect(result.runtime.git.available)
        #expect(!result.runtime.ripgrep.available)
    }

    // MARK: - Typed payload accessors

    @Test func permissionRequestedAccessor() {
        let env = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 3, timestamp: "t", type: BridgeProtocol.Event.permissionRequested,
            payload: [
                "permissionId": "s1-perm-1",
                "tool": ["name": "bash", "risk": "process_execution", "description": "Run shell command: echo hi"],
                "input": ["command": "echo hi"] as [String: Any],
                "workingDirectory": "/tmp/repo",
            ]
        )
        let p = PermissionRequestedPayload(env)
        #expect(p.permissionId == "s1-perm-1")
        #expect(p.toolName == "bash")
        #expect(p.risk == .processExecution)
        #expect(p.description == "Run shell command: echo hi")
        #expect(p.workingDirectory == "/tmp/repo")
    }

    @Test func toolCompletedAccessor() {
        let env = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 5, timestamp: "t", type: BridgeProtocol.Event.toolCompleted,
            payload: [
                "toolCallId": "call-1", "name": "bash", "success": true,
                "durationMs": 42, "output": "Exit code: 0\n", "truncated": false,
            ]
        )
        let p = ToolCompletedPayload(env)
        #expect(p.success)
        #expect(p.durationMs == 42)
        #expect(p.output == "Exit code: 0\n")
        #expect(!p.truncated)
    }

    @Test func sessionStateChangedAccessor() {
        let env = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 1, timestamp: "t", type: BridgeProtocol.Event.sessionStateChanged,
            payload: ["state": "waiting_approval"]
        )
        #expect(SessionStateChangedPayload(env).state == .waitingApproval)
    }

    @Test func assistantMessageCompletedAccessor() {
        let env = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 9, timestamp: "t", type: BridgeProtocol.Event.assistantMessageCompleted,
            payload: [
                "stopReason": "end_turn", "turns": 2,
                "usage": ["inputTokens": 30, "outputTokens": 8],
            ]
        )
        let p = AssistantMessageCompletedPayload(env)
        #expect(p.stopReason == "end_turn")
        #expect(p.turns == 2)
        #expect(p.inputTokens == 30)
        #expect(p.outputTokens == 8)
    }

    @Test func promptQueueAndDeliveryAccessors() {
        let queueEvent = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 10, timestamp: "t", type: BridgeProtocol.Event.promptQueueChanged,
            payload: [
                "paused": true,
                "prompts": [[
                    "promptId": "prompt-1",
                    "text": "run tests",
                    "createdAt": "2026-08-01T01:00:00Z",
                ]],
            ]
        )
        let queue = PromptQueueChangedPayload(queueEvent)
        #expect(queue.paused)
        #expect(queue.prompts == [
            QueuedPromptDescriptor(
                id: "prompt-1",
                text: "run tests",
                createdAt: "2026-08-01T01:00:00Z"
            )
        ])

        let resultEnvelope = BridgeEnvelope(
            protocolVersion: "1", requestId: "r1", projectId: nil, sessionId: "s1",
            sequence: nil, timestamp: "t", type: BridgeProtocol.Event.result,
            payload: ["promptId": "prompt-1", "delivery": "queue", "position": 2]
        )
        let delivery = PromptDeliveryResult(resultEnvelope)
        #expect(delivery.promptId == "prompt-1")
        #expect(delivery.delivery == .queue)
        #expect(delivery.position == 2)
    }

    @Test func sessionSummaryAccessor() {
        let summary = SessionSummaryDescriptor([
            "sessionId": "session-1",
            "transcriptPath": "/workspace/.jcodeforge/sessions/session-1.jsonl",
            "updatedAt": "2026-08-01T04:00:00Z",
            "title": "Explain the project",
        ])
        #expect(summary.id == "session-1")
        #expect(summary.title == "Explain the project")
        #expect(summary.transcriptPath.hasSuffix("session-1.jsonl"))
    }

    // MARK: - Presentation stream coalescing

    @Test func coalescerPreservesContentAndOrderingBarriers() async {
        let (source, continuation) = AsyncStream.makeStream(of: BridgeEnvelope.self)
        let output = BridgeEventCoalescer.stream(
            source, interval: .seconds(10), maxCharacters: 10_000
        )
        let collector = Task {
            var values: [BridgeEnvelope] = []
            for await value in output { values.append(value) }
            return values
        }

        for sequence in 0..<100 {
            continuation.yield(Self.envelope(
                type: BridgeProtocol.Event.streamTextDelta,
                sequence: sequence,
                payload: ["delta": "x"]
            ))
        }
        continuation.yield(Self.envelope(
            type: BridgeProtocol.Event.toolStarted,
            sequence: 100,
            payload: ["toolCallId": "call-1", "name": "bash"]
        ))
        continuation.finish()

        let values = await collector.value
        #expect(values.count == 2)
        #expect(values[0].type == BridgeProtocol.Event.streamTextDelta)
        #expect(StreamTextDelta(values[0]).delta == String(repeating: "x", count: 100))
        #expect(values[1].type == BridgeProtocol.Event.toolStarted)
    }

    @Test func coalescerFlushesBeforeDeltaKindSwitch() async {
        let (source, continuation) = AsyncStream.makeStream(of: BridgeEnvelope.self)
        let output = BridgeEventCoalescer.stream(source, interval: .seconds(10))
        let collector = Task {
            var values: [BridgeEnvelope] = []
            for await value in output { values.append(value) }
            return values
        }

        continuation.yield(Self.envelope(
            type: BridgeProtocol.Event.streamTextDelta, sequence: 1,
            payload: ["delta": "answer"]
        ))
        continuation.yield(Self.envelope(
            type: BridgeProtocol.Event.streamThinkingDelta, sequence: 2,
            payload: ["delta": "reason"]
        ))
        continuation.yield(Self.envelope(
            type: BridgeProtocol.Event.assistantMessageCompleted, sequence: 3,
            payload: [:]
        ))
        continuation.finish()

        let values = await collector.value
        #expect(values.map(\.type) == [
            BridgeProtocol.Event.streamTextDelta,
            BridgeProtocol.Event.streamThinkingDelta,
            BridgeProtocol.Event.assistantMessageCompleted,
        ])
        #expect(StreamTextDelta(values[0]).delta == "answer")
        #expect(StreamThinkingDelta(values[1]).delta == "reason")
    }

    // MARK: - Runtime coordinator

    @Test func runtimeCoordinatorResolvesJava() {
        #expect(RuntimeCoordinator.resolveJava() != nil)
    }

    // MARK: - Live round trip against the real Java BridgeHost

    @Test(.enabled(if: RuntimeCoordinator.resolveJava() != nil
                && RuntimeCoordinator.resolveJar() != nil))
    func liveBridgeInitialize() async throws {
        let java = try #require(RuntimeCoordinator.resolveJava())
        let jar = try #require(RuntimeCoordinator.resolveJar())

        let client = BridgeClient()
        try client.runtime.launch(
            executable: java,
            arguments: RuntimeCoordinator.launchArguments(jarPath: jar)
        )
        defer { client.runtime.terminate() }

        let result = try await client.initialize(
            BridgeInitializeConfig(
                provider: "anthropic",
                apiKey: "stub-key",
                model: "stub-model",
                baseUrl: "https://example.test",
                authMode: "api_key"
            )
        )
        #expect(result.provider == "anthropic")
        #expect(result.capabilities.contains("permissions"))
        #expect(result.capabilities.contains("streaming"))

        let diag = try await client.diagnoseRuntime()
        #expect(diag.java.available)
    }

    private static func envelope(
        type: String,
        sequence: Int,
        payload: [String: Any]
    ) -> BridgeEnvelope {
        BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: sequence, timestamp: "t", type: type, payload: payload
        )
    }
}
