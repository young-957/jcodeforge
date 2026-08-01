import Foundation
import BridgeClient
import ConversationCore

/// Runnable smoke check for the BridgeClient, used because the CLT-only
/// environment cannot execute `swift test`. Verifies codec round-trip, typed
/// payload accessors, runtime resolution, and a live round trip against the
/// real Java BridgeHost. Exits non-zero on any failure.
@main
struct BridgeSmokeCheck {
    static func main() async {
        var failures = 0
        func check(_ name: String, _ condition: Bool, _ detail: String = "") {
            if condition {
                print("PASS: \(name)")
            } else {
                print("FAIL: \(name) \(detail)")
                failures += 1
            }
        }
        func milliseconds(_ duration: Duration) -> Double {
            let components = duration.components
            return Double(components.seconds) * 1_000
                + Double(components.attoseconds) / 1_000_000_000_000_000
        }

        // Codec round trip
        do {
            let codec = BridgeCodec()
            let data = try codec.encode(
                type: "session.create", requestId: "r1", projectId: "p1",
                sessionId: nil, sequence: nil, payload: ["projectId": "p1"]
            )
            let env = try codec.decode(data)
            check("codec.roundTrip.type", env.type == "session.create")
            check("codec.roundTrip.requestId", env.requestId == "r1")
            check("codec.roundTrip.payload", env.payload["projectId"] as? String == "p1")
        } catch {
            check("codec.roundTrip", false, "\(error)")
        }

        // Recorded Java fixture decode
        do {
            let line = #"{"protocolVersion":"1","requestId":"s1","timestamp":"t","type":"result","payload":{"protocolVersion":"1","provider":"anthropic","model":"stub","capabilities":["streaming","permissions"],"runtime":{"java":{"available":true,"version":"v"},"git":{"available":true,"version":"v"},"ripgrep":{"available":false,"error":"x"}}}}"#
            let env = try BridgeCodec().decode(Data(line.utf8))
            let result = InitializeResult(env)
            check("fixture.provider", result.provider == "anthropic")
            check("fixture.capabilities", result.capabilities.contains("permissions"))
            check("fixture.runtime.java", result.runtime.java.available)
        } catch {
            check("fixture.decode", false, "\(error)")
        }

        // Typed payload accessors
        let permEnv = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 3, timestamp: "t", type: BridgeProtocol.Event.permissionRequested,
            payload: [
                "permissionId": "s1-perm-1",
                "tool": ["name": "bash", "risk": "process_execution", "description": "Run echo"],
                "input": ["command": "echo hi"] as [String: Any],
            ]
        )
        let perm = PermissionRequestedPayload(permEnv)
        check("accessor.permission.id", perm.permissionId == "s1-perm-1")
        check("accessor.permission.risk", perm.risk == .processExecution)

        let stateEnv = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 1, timestamp: "t", type: BridgeProtocol.Event.sessionStateChanged,
            payload: ["state": "waiting_approval"]
        )
        check("accessor.state", SessionStateChangedPayload(stateEnv).state == .waitingApproval)

        let queueEnv = BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 4, timestamp: "t", type: BridgeProtocol.Event.promptQueueChanged,
            payload: [
                "paused": true,
                "prompts": [[
                    "promptId": "prompt-1",
                    "text": "Run the tests",
                    "createdAt": "2026-08-01T00:00:00Z",
                ]],
            ]
        )
        let queue = PromptQueueChangedPayload(queueEnv)
        check("accessor.queue.paused", queue.paused)
        check("accessor.queue.prompt", queue.prompts.first?.id == "prompt-1")

        let deliveryEnv = BridgeEnvelope(
            protocolVersion: "1", requestId: "r2", projectId: "p1", sessionId: "s1",
            sequence: nil, timestamp: "t", type: BridgeProtocol.Event.result,
            payload: ["promptId": "prompt-1", "delivery": "queue", "position": 2]
        )
        let delivery = PromptDeliveryResult(deliveryEnv)
        check("accessor.delivery.kind", delivery.delivery == .queue)
        check("accessor.delivery.position", delivery.position == 2)

        check(
            "composer.mention.query",
            ComposerInputParser.trailingMentionQuery(in: "inspect @src/ma") == "src/ma"
        )
        check(
            "composer.mention.spacePath",
            ComposerInputParser.fileReferenceToken("docs/my plan.md") == "@{docs/my plan.md}"
        )
        check(
            "composer.slash.query",
            ComposerInputParser.slashCommandQuery(in: "/qu") == "qu"
        )

        // Stable Markdown region + exact final source.
        let markdown = StreamingMarkdownDocument()
        markdown.append(String(repeating: "Stable **paragraph**. ", count: 256) + "\n\n")
        let stableID = markdown.segments.first?.id
        markdown.append("```swift\nlet value = 1\n")
        check("markdown.stableId", markdown.segments.first?.id == stableID)
        check("markdown.openFence", markdown.tailHasOpenFence)
        markdown.append("```\n")
        markdown.finalize()
        check("markdown.exactSource", markdown.segments.map(\.source).joined() == markdown.rawText)

        let renderedInline = MarkdownPresentationSanitizer.attributedInline(
            "**为什么这么设计？ ** 核心方法是 `runPending"
        )
        let visibleInline = String(renderedInline.characters)
        check("markdown.streamingBold", visibleInline.contains("为什么这么设计？"))
        check("markdown.streamingCode", visibleInline.contains("核心方法是 runPending"))
        check(
            "markdown.noRawMarkers",
            !visibleInline.contains("**") && !visibleInline.contains("`")
        )
        let cjkInline = MarkdownPresentationSanitizer.attributedInline(
            "传统 IO 是**面向流**的，NIO 是__面向缓冲__的"
        )
        check(
            "markdown.cjkStrong",
            String(cjkInline.characters) == "传统 IO 是面向流的，NIO 是面向缓冲的"
        )
        let liveVisible = MarkdownPresentationSanitizer.visiblePlainText(
            "### 标题\n- **重点**\n> 引用\n| A | B |\n| --- | --- |"
        )
        check(
            "markdown.liveNoMarkers",
            liveVisible.contains("标题")
                && liveVisible.contains("• 重点")
                && liveVisible.contains("A   B")
                && !liveVisible.contains("###")
                && !liveVisible.contains("**")
                && !liveVisible.contains("---")
        )

        let longSource = (0..<500).map {
            "Paragraph \($0): " + String(repeating: "x", count: 32) + "\n\n"
        }.joined()
        let longMarkdown = StreamingMarkdownDocument()
        let markdownStart = ContinuousClock.now
        for paragraph in longSource.components(separatedBy: "\n\n") where !paragraph.isEmpty {
            longMarkdown.append(paragraph + "\n\n")
        }
        longMarkdown.finalize()
        let markdownDuration = markdownStart.duration(to: .now)
        check("markdown.20k", longMarkdown.rawText.count > 20_000)
        check(
            "markdown.20kExact",
            longMarkdown.segments.map(\.source).joined() == longSource
        )
        print(String(
            format: "METRIC: markdown.20k append+finalize %.3f ms, %d stable segments",
            milliseconds(markdownDuration),
            longMarkdown.segments.count
        ))

        // Fifteen hundred provider deltas become one presentation snapshot before
        // the tool ordering barrier.
        let (source, sourceContinuation) = AsyncStream.makeStream(of: BridgeEnvelope.self)
        let coalesced = BridgeEventCoalescer.stream(
            source, interval: .seconds(10), maxCharacters: 10_000
        )
        let collector = Task {
            var values: [BridgeEnvelope] = []
            for await value in coalesced { values.append(value) }
            return values
        }
        for sequence in 0..<1_500 {
            sourceContinuation.yield(BridgeEnvelope(
                protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
                sequence: sequence, timestamp: "t", type: BridgeProtocol.Event.streamTextDelta,
                payload: ["delta": "x"]
            ))
        }
        sourceContinuation.yield(BridgeEnvelope(
            protocolVersion: "1", requestId: nil, projectId: "p1", sessionId: "s1",
            sequence: 1_500, timestamp: "t", type: BridgeProtocol.Event.toolStarted,
            payload: ["toolCallId": "call-1", "name": "bash"]
        ))
        sourceContinuation.finish()
        let snapshots = await collector.value
        check("coalescer.eventCount", snapshots.count == 2, "count=\(snapshots.count)")
        check(
            "coalescer.exactContent",
            snapshots.first.map { StreamTextDelta($0).delta } == String(repeating: "x", count: 1_500)
        )
        check("coalescer.barrierOrder", snapshots.last?.type == BridgeProtocol.Event.toolStarted)
        print("METRIC: streaming 1500 raw deltas -> \(max(0, snapshots.count - 1)) UI delta flush(es)")

        // Runtime coordinator
        check("coordinator.java", RuntimeCoordinator.resolveJava() != nil)

        // A non-responsive child must release the awaiting caller at the
        // configured timeout instead of leaking its checked continuation.
        let silentRuntime = BridgeRuntime()
        do {
            try silentRuntime.launch(executable: "/bin/sleep", arguments: ["60"])
            do {
                _ = try await silentRuntime.sendRequest("never.responds", timeout: 0.05)
                check("runtime.timeout", false, "request unexpectedly completed")
            } catch BridgeError.timeout {
                check("runtime.timeout", true)
            } catch {
                check("runtime.timeout", false, "\(error)")
            }

            let cancelledRequest = Task {
                try await silentRuntime.sendRequest("cancel.me", timeout: 60)
            }
            try? await Task.sleep(for: .milliseconds(10))
            cancelledRequest.cancel()
            do {
                _ = try await cancelledRequest.value
                check("runtime.cancellation", false, "request unexpectedly completed")
            } catch is CancellationError {
                check("runtime.cancellation", true)
            } catch {
                check("runtime.cancellation", false, "\(error)")
            }
        } catch {
            check("runtime.timeout.launch", false, "\(error)")
        }
        silentRuntime.terminate()

        // Live round trip against the real Java BridgeHost
        if let java = RuntimeCoordinator.resolveJava(),
           let jar = RuntimeCoordinator.resolveJar() {
            let client = BridgeClient()
            do {
                try client.runtime.launch(
                    executable: java,
                    arguments: RuntimeCoordinator.launchArguments(jarPath: jar)
                )
                defer { client.runtime.terminate() }
                let result = try await client.initialize(
                    BridgeInitializeConfig(
                        provider: "anthropic", apiKey: "stub-key", model: "stub-model",
                        baseUrl: "https://example.test", authMode: "api_key"
                    )
                )
                check("live.initialize.provider", result.provider == "anthropic")
                check("live.initialize.capabilities", result.capabilities.contains("permissions"))
                let diag = try await client.diagnoseRuntime()
                check("live.diagnose.java", diag.java.available)

                let smokeWorkspace = FileManager.default.temporaryDirectory
                    .appendingPathComponent("jcodeforge-bridge-smoke-\(UUID().uuidString)")
                try FileManager.default.createDirectory(
                    at: smokeWorkspace,
                    withIntermediateDirectories: true
                )
                defer { try? FileManager.default.removeItem(at: smokeWorkspace) }
                try Data("# smoke\n".utf8).write(
                    to: smokeWorkspace.appendingPathComponent("README.md")
                )
                try await client.openProject(projectId: "smoke-project", workspace: smokeWorkspace.path)
                let created = try await client.createSession(projectId: "smoke-project")
                let sessions = try await client.listSessions(projectId: "smoke-project")
                let files = try await client.listWorkspaceFiles(projectId: "smoke-project")
                check("live.sessionIndex", sessions.contains { $0.id == created.sessionId })
                check("live.fileIndex", files.contains("README.md"))
                try await client.setPermissionMode(created.sessionId, "bypass")
                check("live.permissionModeSet", true)
                try await client.deleteSession(
                    projectId: "smoke-project",
                    sessionId: created.sessionId
                )
                let afterDelete = try await client.listSessions(projectId: "smoke-project")
                check("live.sessionDelete", !afterDelete.contains { $0.id == created.sessionId })

                // Reproduce the Desktop's in-place Bridge restart. A late EOF
                // callback from the first child must not terminate the second.
                client.runtime.terminate()
                try client.runtime.launch(
                    executable: java,
                    arguments: RuntimeCoordinator.launchArguments(jarPath: jar)
                )
                let restarted = try await client.initialize(
                    BridgeInitializeConfig(
                        provider: "anthropic", apiKey: "stub-key", model: "stub-model",
                        baseUrl: "https://example.test", authMode: "api_key"
                    )
                )
                check("live.restart.generation", restarted.provider == "anthropic")
            } catch {
                check("live.roundTrip", false, "\(error)")
            }
        } else {
            print("SKIP: live round trip (Java 21 or Bridge JAR not available)")
        }

        print(failures == 0 ? "ALL PASS" : "\(failures) FAILURE(S)")
        exit(failures == 0 ? 0 : 1)
    }
}
