import Foundation
import BridgeClient

/// Reads a `.jcodeforge/sessions/*.jsonl` transcript and rebuilds the
/// conversation timeline for display when a session is resumed. The Bridge loads
/// the same history into the agent for context; this mirrors it into the UI
/// without round-tripping every past message as an event (design §5.2, §7.4).
enum TranscriptLoader {

    static func load(transcriptPath: String, thinkingVisible: Bool) -> [ConversationItem] {
        guard FileManager.default.fileExists(atPath: transcriptPath),
              let handle = try? FileHandle(forReadingFrom: URL(fileURLWithPath: transcriptPath)) else {
            return []
        }
        defer { try? handle.close() }

        var parser = TranscriptParser(thinkingVisible: thinkingVisible)
        var buffer = Data()
        while let chunk = try? handle.read(upToCount: 64 * 1_024), !chunk.isEmpty {
            if Task.isCancelled { return [] }
            buffer.append(chunk)
            while let newline = buffer.firstIndex(of: 0x0A) {
                if newline > buffer.startIndex {
                    parser.consume(Data(buffer[buffer.startIndex..<newline]))
                }
                buffer.removeSubrange(buffer.startIndex...newline)
            }
        }
        if !buffer.isEmpty {
            parser.consume(buffer)
        }
        return parser.items
    }

    private struct TranscriptParser {
        let thinkingVisible: Bool
        var items: [ConversationItem] = []
        private var toolsByCallId: [String: ConversationItem] = [:]

        init(thinkingVisible: Bool) {
            self.thinkingVisible = thinkingVisible
        }

        mutating func consume(_ lineData: Data) {
            guard let object = try? JSONSerialization.jsonObject(with: lineData) as? [String: Any],
                  let type = object["type"] as? String else { return }

            if type == "cleared" {
                items.removeAll(keepingCapacity: true)
                toolsByCallId.removeAll(keepingCapacity: true)
                return
            }
            if type == "prompt_queue_started",
               let prompt = object["prompt"] as? [String: Any],
               let promptText = prompt["text"] as? String {
                items.append(.make(.user(promptText)))
                return
            }
            guard type == "message",
                  let message = object["message"] as? [String: Any],
                  let role = message["role"] as? String,
                  let content = message["content"] as? [[String: Any]] else { return }
            if role == "user" {
                applyToolResults(in: content)
                let userText = content.compactMap { block -> String? in
                    guard (block["type"] as? String) == "text" else { return nil }
                    return block["text"] as? String
                }.joined(separator: "\n")
                if !userText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    items.append(.make(.user(userText)))
                }
            } else if role == "assistant" {
                appendAssistant(content)
            }
        }

        private mutating func appendAssistant(_ content: [[String: Any]]) {
            var assistantText = ""
            func flushText() {
                guard !assistantText.isEmpty else { return }
                items.append(.assistant(assistantText, streaming: false))
                assistantText = ""
            }

            for block in content {
                let type = block["type"] as? String
                if type == "text", let text = block["text"] as? String, !text.isEmpty {
                    assistantText.append(text)
                } else if type == "thinking", thinkingVisible,
                          let text = block["thinking"] as? String, !text.isEmpty {
                    flushText()
                    items.append(.thinking(text, streaming: false))
                } else if type == "tool_call" {
                    flushText()
                    let id = block["id"] as? String ?? ""
                    let name = block["name"] as? String ?? ""
                    let input = block["input"] as? [String: Any] ?? [:]
                    let started = ToolStartedPayload(
                        toolCallId: id,
                        name: name,
                        input: input,
                        description: Self.describe(name: name, input: input)
                    )
                    let item = ConversationItem.make(
                        .tool(ToolCallState(started: started, completed: nil))
                    )
                    items.append(item)
                    if !id.isEmpty { toolsByCallId[id] = item }
                }
            }
            flushText()
        }

        private mutating func applyToolResults(in content: [[String: Any]]) {
            for block in content where (block["type"] as? String) == "tool_result" {
                guard let id = block["tool_use_id"] as? String,
                      let item = toolsByCallId[id],
                      case .tool(var tool) = item.kind else { continue }
                let failed = (block["is_error"] as? Bool) ?? false
                tool.completed = ToolCompletedPayload(
                    toolCallId: id,
                    name: tool.started.name,
                    success: !failed,
                    output: (block["content"] as? String) ?? ""
                )
                item.kind = .tool(tool)
            }
        }

        private static func describe(name: String, input: [String: Any]) -> String {
            switch name {
            case "read_file": return "Read \(input["path"] ?? "")"
            case "edit_file": return "Edit \(input["path"] ?? "")"
            case "write_file": return "Write \(input["path"] ?? "")"
            case "bash": return "Run \(input["command"] ?? "")"
            case "grep": return "Search \"\(input["pattern"] ?? "")\""
            case "glob": return "Glob \(input["pattern"] ?? "")"
            default: return name
            }
        }
    }
}
