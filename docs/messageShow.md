# JCodeForge Desktop 对话渲染与流式展示重构方案

> 文档状态：JCodeForge 可执行版本（2026-08-01）
>
> 适用范围：`macos/JCodeForgeDesktop` + Java `BridgeHost`
>
> 原则来源：JCodeForge 当前代码、OpenAI Codex 公开源码/协议、Anthropic 公开流式协议，以及 Claude Desktop/Codex Desktop 的公开产品行为。Claude Desktop 的渲染源码并未公开，本文不会把界面观察写成源码事实。

## 零、先读结论：本文在 JCodeForge 中如何落地

原始草案假设 SwiftUI 直接通过 `URLSession.AsyncBytes` 连接火山方舟。这个假设不符合当前项目：JCodeForge Desktop 不直接读取模型 SSE，而是复用 Java Agent Core，由 Java 负责模型协议、工具循环、权限与会话持久化，Swift 只消费 Bridge NDJSON。

当前真实链路是：

```text
Anthropic / OpenAI-compatible provider stream
    ↓ Java provider adapter
AgentSession（模型、工具、权限循环）
    ↓ AgentEventListener
BridgeEventListener（源端合并、内容块边界）
    ↓ NDJSON stdin/stdout
BridgeRuntime（后台解码）
    ↓ BridgeEventCoalescer（32ms 展示快照）
SessionViewModel（MainActor，只更新活动 item）
    ↓
ConversationItemView
    ├── stable Markdown segments（不可变、缓存）
    └── live tail（可变、轻量文本）
```

因此本文中的 `ArkChatClient`、`SSEEventParser`、`ArkStreamAdapter` 是“Java provider 层的参考模型”，不是当前 SwiftUI 端需要重复实现的模块。SwiftUI 端的本轮实现范围是：

1. Bridge 事件进入 MainActor 前再次合并，形成有上限的展示快照。
2. `ConversationItem` 使用稳定引用，只让活动消息行失效。
3. Markdown 使用“稳定区 + 活动尾部”，不再等待整条回复结束，也不在每次 delta 上解析全文。
4. 自动滚动服从用户位置；用户上滑后停止跟随，并显示“回到底部”。
5. 历史展示使用窗口加载，避免首次创建全部历史 View。
6. `tool.started`、`permission.requested`、`assistant.message.completed` 等边界前必须冲刷文本缓冲，保证事件顺序。

### 0.1 公开实现给出的可复用原则

#### Codex App Server：item 生命周期，而不是一条万能 String

Codex App Server 的公开协议把一次 turn 拆成独立 item。每个 item 遵循：

```text
item/started
    → 0..N item-specific delta
    → item/completed
```

`agentMessage`、`reasoning`、`commandExecution`、`fileChange`、`mcpToolCall` 都是不同 item；`item/completed` 携带最终权威状态。JCodeForge 已经有 text、thinking、tool、permission、error 等离散事件，应继续沿这个方向，而不是重新合并成单一 Markdown 字符串。

#### Codex CLI：稳定区、活动尾部与换行提交

Codex CLI 的公开 TUI 源码使用两区域模型：

```text
stable region：已经提交，不再改变
tail region：仍可能因后续 Markdown 改变，只在活动 cell 中展示
```

其 `MarkdownStreamCollector` 先累积原始 delta，只把最后一个换行以前的源码交给渲染器；`StreamingRender` 保留已经完成的顶层 Markdown block，只重渲染最后一个可变 block。表格会被特殊 hold back，因为新增一行可能改变此前所有列宽。

Codex CLI 还维护 FIFO 展示队列：正常时平滑提交；当队列深度达到 8 行或最老内容等待达到 120ms 时进入 catch-up，一次排空积压，并通过迟滞避免模式抖动。它还限制无意义的重复 frame 请求。JCodeForge 的 SwiftUI 布局成本比终端文本更高，因此默认采用约 32ms（约 31 FPS），并在积压或完成边界立即追平。

#### Anthropic：内容块有明确 start / delta / stop

Anthropic 公开的 Messages Streaming 协议是：

```text
message_start
content_block_start
content_block_delta × N
content_block_stop
message_delta
message_stop
```

文本、thinking、tool input 是不同 delta 类型；工具参数是 partial JSON，只应在内容块完成后解析成最终对象。这个结构支持 JCodeForge 把 text、thinking、tool 分成稳定 block，而不是猜测一整条字符串当前是什么类型。

#### Claude Desktop / Codex Desktop：可观察产品行为

从公开文档可以确认，这两类桌面产品都把对话、工具执行、diff、终端/文件等放在不同视图或 pane 中，支持中断、继续查看历史以及多会话。由此可以采用以下产品规则，但不能声称这是 Claude Desktop 的私有源码实现：

* 活动内容与已完成历史使用不同生命周期。
* 工具结果不是 Markdown 段落，而是独立卡片/状态项。
* 用户滚动查看历史时，实时输出不能抢走位置。
* 停止生成必须保留已展示内容。
* 大输出要降级展示，而不是让语法高亮或复杂布局阻塞交互。

### 0.2 当前代码差距与本轮文件映射

| 原始差距 | 落地方式 | 当前状态 |
| --- | --- | --- |
| Swift 逐 Bridge delta 修改 UI | `BridgeEventCoalescer` 以 32ms/字符上限输出展示快照 | ✅ 已实现 |
| `ConversationItem` 是值类型 | 改为稳定 `@Observable` 引用 | ✅ 已实现 |
| 流式 Markdown 只有“全纯文本/完成后全解析”两态 | `StreamingMarkdownDocument` 稳定 segment + live tail | ✅ 已实现 |
| Markdown 缓存粒度是整条消息 | 以稳定 segment UUID 为视图与解析边界 | ✅ 已实现 |
| 无法识别用户上滑 | macOS 15+ 使用 scroll geometry/phase，macOS 14 降级 | ✅ 已实现 |
| 历史一次创建所有 View | 首屏 80 项，每次向前 40 项且保持锚点 | ✅ 已实现 |
| 缺少可重复性能检查 | coalescer/segmenter 单测 + `BridgeSmokeCheck` | ✅ 已实现 |
| 代码高亮可阻塞主线程 | 完成后异步高亮、大代码降级 | ⏳ 下一阶段 |
| 性能只有功能回归 | Instruments signpost/Time Profiler 基线 | ⏳ 需要实机采样 |

### 0.3 本轮不可违反的不变量

1. **顺序不变**：任何 tool/permission/completed 事件出现前，之前的文本和 thinking 必须已 flush。
2. **最终内容权威**：流式 segment 是展示快照；完成时必须得到与原始 delta 串联完全一致的正文。
3. **稳定 ID**：历史 item、content segment 和 tool call 不因活动 tail 更新而换 ID。
4. **主线程有界**：一次 UI flush 只修改当前活动 item；网络解码、文件读取、分段扫描不进入 View `body`。
5. **用户滚动优先**：只有“仍在跟随”或用户明确点击时才能滚到底部。
6. **可降级**：未闭合 Markdown、超长单行、超长代码块先以纯文本显示；正确性和交互优先于即时高亮。
7. **取消隔离**：取消旧订阅后，迟到 delta 不得污染新订阅或新 turn。

### 0.4 分阶段验收门槛

| 阶段 | 必须通过 |
| --- | --- |
| Bridge 合并 | 100 个连续 delta 显著少于 100 次 UI 事件；边界顺序与字符完全一致 |
| Markdown 分段 | 已封闭段 ID 不变；只更新 tail；完成正文逐字一致；未闭合 fence 不崩溃 |
| 消息隔离 | 活动消息变化不替换历史消息对象；工具卡 ID 不变 |
| 滚动 | 底部时跟随；上滑后不抢位置；按钮可恢复；一次 flush 最多一次滚动 |
| 长会话 | 首屏只展示最近窗口；加载更早内容保持锚点；200 条消息可操作 |
| 长回复 | 20,000 字符期间输入框可用；无逐 token Markdown 全量解析；停止后末尾字符不丢 |

### 0.5 公开资料与源码基线

* [OpenAI Codex App Server 协议](https://github.com/openai/codex/blob/775fb21d2af9b9936618fe22dd62e6f0cb3ba4a3/codex-rs/app-server/README.md#turn-events)
* [Codex CLI Markdown 换行提交](https://github.com/openai/codex/blob/775fb21d2af9b9936618fe22dd62e6f0cb3ba4a3/codex-rs/tui/src/markdown_stream.rs)
* [Codex CLI 稳定区/活动尾部控制器](https://github.com/openai/codex/blob/775fb21d2af9b9936618fe22dd62e6f0cb3ba4a3/codex-rs/tui/src/streaming/controller.rs)
* [Codex CLI 自适应追平策略](https://github.com/openai/codex/blob/775fb21d2af9b9936618fe22dd62e6f0cb3ba4a3/codex-rs/tui/src/streaming/chunking.rs)
* [Codex CLI frame rate limiter](https://github.com/openai/codex/blob/775fb21d2af9b9936618fe22dd62e6f0cb3ba4a3/codex-rs/tui/src/tui/frame_rate_limiter.rs)
* [Anthropic Messages Streaming](https://platform.claude.com/docs/en/build-with-claude/streaming)
* [Claude Code Desktop 公开功能说明](https://code.claude.com/docs/en/desktop)

### 0.6 实机回归补充

本轮在 macOS 安装版中额外验证并修复了三个会放大“渲染不可用”体感的外围问题：

1. 启动后立即点历史会话时，`session.resume` 会抢在 Bridge `initialize` 之前；现在先等待 bootstrap ready。
2. 新 `.jcodeforge/sessions` 和旧 `.jcode/sessions` 必须同时扫描并按 session ID/更新时间去重；激活 security-scoped bookmark 后再扫描一次。
3. 同步目录会给 `.app` 附加 FinderInfo/file-provider xattr，从而破坏签名；打包现在于临时非同步目录组装、清理 xattr 后签名。

实机结果：长会话首次打开自动定位到底部；滚到顶部后出现“回到最新位置”；点击后返回底部并恢复跟随；启动阶段不再产生 `[not_initialized]` 假错误。

---

## 一、项目背景

当前项目是使用 SwiftUI 开发的 JCodeForge macOS 客户端。模型请求由 Java Agent Core 发起；SwiftUI 通过 NDJSON Bridge 接收统一事件，已具备基础对话、工具、权限、thinking 和流式输出能力。

现在需要重构对话渲染层，使客户端达到接近 Claude Desktop 的交互体验：

* 模型回复平滑流式显示
* Markdown 在流式过程中保持稳定
* 代码块不会反复闪烁或卡顿
* 长回复不会阻塞主线程
* 长会话不会导致整个页面频繁重绘
* 用户查看历史消息时不会被强制拉回底部
* 支持停止生成、重新生成和异常恢复
* 后续可以兼容其他模型服务商
* 保持 SwiftUI 原生架构，不引入 WebView 渲染整条消息

本方案以 macOS SwiftUI 客户端为主，同时尽量保持与 iOS SwiftUI 的兼容性。

---

# 二、核心架构

不要在 SwiftUI View 中直接执行以下操作：

* 发起火山方舟请求
* 读取 SSE
* 解析 JSON
* 拼接 token
* 处理 Markdown
* 写入数据库
* 控制请求取消

当前可执行架构：

```text
Java provider adapter (Anthropic / OpenAI-compatible)
    ↓ provider stream events
AgentSession + tools + permissions
    ↓ AgentEventListener
BridgeEventListener (33ms/512 chars source coalescing)
    ↓ ordered NDJSON
BridgeRuntime (background read/decode)
    ↓ AsyncStream<BridgeEnvelope>
BridgeEventCoalescer (32ms/2048 chars presentation coalescing)
    ↓
SessionViewModel (@MainActor, active item mutation)
    ↓
ConversationTimeline + AssistantMessageView
```

对应当前工程的模块划分：

```text
Java Core
├── provider/               # 模型协议、SSE/响应解析
├── agent/                  # Agent 循环和取消
├── tools/ + permission/    # 工具和硬权限边界
└── bridge/                 # 有序 NDJSON 事件

Swift Package
├── BridgeClient/
│   ├── BridgeRuntime.swift
│   └── BridgeEventCoalescer.swift
├── ConversationCore/
│   └── StreamingMarkdownDocument.swift
└── JCodeForgeDesktop/
    ├── Models/ConversationItem.swift
    ├── Features/Sessions/SessionViewModel.swift
    ├── Features/Conversation/ConversationPane.swift
    ├── Features/Conversation/MarkdownView.swift
    └── Persistence/TranscriptLoader.swift
```

职责必须明确：

| 组件                       | 职责                            |
| ------------------------ | ----------------------------- |
| Java provider/AgentSession | 模型协议、Agent 循环、工具、权限和 transcript |
| `BridgeEventListener` | 把 Java 回调映射成有序事件，源端合并且边界前 flush |
| `BridgeRuntime` | 子进程、NDJSON 后台解码、requestId/session 分发 |
| `BridgeEventCoalescer` | 合并相邻同类 delta，以非 delta 事件为排序屏障 |
| `SessionViewModel` | MainActor 上的会话状态机，只修改活动 item |
| `StreamingMarkdownDocument` | 保存权威 raw text，拆出稳定 segment 和 live tail |
| `ConversationTimeline` | 历史窗口、底部跟随、用户滚动优先级 |
| `TranscriptLoader` | 后台读取 JSONL，首屏只展示最近窗口 |

---

# 三、最低系统版本策略

如果项目部署目标支持 Observation，优先使用：

```swift
import Observation

@MainActor
@Observable
final class ChatStore {
}
```

如果需要兼容较低版本系统，则替换为：

```swift
@MainActor
final class ChatStore: ObservableObject {
    @Published var conversations: [ConversationModel] = []
}
```

不要在同一套业务代码中大量混用：

```swift
@Observable
ObservableObject
@Published
@StateObject
```

推荐统一选择一种状态管理方式。

本文后续示例以 `@Observable` 为主。

---

# 四、统一消息模型

不要把一条 assistant 消息只定义成一个不断增长的 `String`。

错误结构：

```swift
struct Message {
    var content: String
}
```

推荐使用消息和内容块两层结构：

```swift
import Foundation

enum MessageRole: String, Codable, Sendable {
    case system
    case user
    case assistant
}

enum MessageStatus: String, Codable, Sendable {
    case pending
    case streaming
    case completed
    case stopped
    case failed
}

struct ChatMessage: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    let conversationID: UUID
    let requestID: UUID?
    let role: MessageRole

    var status: MessageStatus
    var blocks: [ContentBlock]

    let createdAt: Date
    var updatedAt: Date

    var error: MessageError?
    var usage: TokenUsage?
}
```

内容块定义：

```swift
enum ContentBlock: Identifiable, Codable, Equatable, Sendable {
    case text(TextContentBlock)
    case thinking(ThinkingContentBlock)
    case toolCall(ToolCallContentBlock)
    case toolResult(ToolResultContentBlock)
    case error(ErrorContentBlock)

    var id: UUID {
        switch self {
        case .text(let block):
            return block.id
        case .thinking(let block):
            return block.id
        case .toolCall(let block):
            return block.id
        case .toolResult(let block):
            return block.id
        case .error(let block):
            return block.id
        }
    }
}
```

普通文本：

```swift
struct TextContentBlock: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    var text: String
}
```

思考内容：

```swift
struct ThinkingContentBlock: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    var text: String
    var isCollapsed: Bool
}
```

工具调用：

```swift
struct ToolCallContentBlock: Identifiable, Codable, Equatable, Sendable {
    let id: UUID
    let toolCallID: String
    let name: String

    var argumentsText: String
    var status: ToolCallStatus
}

enum ToolCallStatus: String, Codable, Sendable {
    case streaming
    case ready
    case running
    case completed
    case failed
}
```

错误和 Token 使用量：

```swift
struct MessageError: Codable, Equatable, Sendable {
    let code: String?
    let message: String
    let retryable: Bool
}

struct TokenUsage: Codable, Equatable, Sendable {
    var promptTokens: Int?
    var completionTokens: Int?
    var totalTokens: Int?
}
```

这样设计后：

* 文本和思考内容可以分开显示
* 工具调用参数可以独立追加
* 可以只更新发生变化的 block
* 后续增加图片、文件、搜索结果时不需要推翻消息结构
* 不会把所有内容强行塞进一段 Markdown

---

# 五、SwiftUI 状态模型

推荐让每条消息成为独立的可观察对象。

```swift
import Observation

@MainActor
@Observable
final class ChatMessageModel: Identifiable {
    let id: UUID
    let conversationID: UUID
    let requestID: UUID?
    let role: MessageRole

    var status: MessageStatus
    var blocks: [ContentBlock]
    var error: MessageError?
    var usage: TokenUsage?

    let createdAt: Date
    var updatedAt: Date

    init(
        id: UUID = UUID(),
        conversationID: UUID,
        requestID: UUID?,
        role: MessageRole,
        status: MessageStatus,
        blocks: [ContentBlock] = []
    ) {
        self.id = id
        self.conversationID = conversationID
        self.requestID = requestID
        self.role = role
        self.status = status
        self.blocks = blocks
        self.createdAt = Date()
        self.updatedAt = Date()
    }
}
```

Store：

```swift
@MainActor
@Observable
final class ChatStore {
    private(set) var messages: [ChatMessageModel] = []

    var activeRequestID: UUID?
    var activeMessageID: UUID?

    func appendMessage(_ message: ChatMessageModel) {
        messages.append(message)
    }

    func message(id: UUID) -> ChatMessageModel? {
        messages.first { $0.id == id }
    }

    func removeAll() {
        messages.removeAll()
        activeRequestID = nil
        activeMessageID = nil
    }
}
```

关键要求：

* 收到 delta 时，不要重新创建整个 `messages` 数组
* 不要对全部历史消息执行 `map`
* 不要每个 token 都替换整个会话对象
* 只修改当前 `ChatMessageModel`
* 历史消息对象保持稳定
* `ForEach` 必须使用稳定 UUID，不能使用数组下标

错误示例：

```swift
store.messages = store.messages.map { message in
    // 每次 token 都重建所有消息
    message
}
```

正确方向：

```swift
activeMessage.appendText(
    blockID: blockID,
    delta: delta
)
```

---

# 六、统一流式事件

不要让火山方舟的原始响应 DTO 直接进入 SwiftUI Store。

内部统一事件：

```swift
enum StreamEvent: Sendable {
    case messageStarted(
        requestID: UUID,
        messageID: UUID
    )

    case textStarted(
        blockID: UUID
    )

    case textDelta(
        blockID: UUID,
        delta: String
    )

    case thinkingStarted(
        blockID: UUID
    )

    case thinkingDelta(
        blockID: UUID,
        delta: String
    )

    case toolCallStarted(
        blockID: UUID,
        toolCallID: String,
        name: String
    )

    case toolCallDelta(
        blockID: UUID,
        delta: String
    )

    case usage(TokenUsage)

    case completed

    case failed(ChatStreamError)
}
```

错误定义：

```swift
struct ChatStreamError: Error, Sendable {
    let category: ChatErrorCategory
    let code: String?
    let message: String
    let retryable: Bool
}

enum ChatErrorCategory: String, Sendable {
    case network
    case authentication
    case rateLimit
    case invalidRequest
    case server
    case streamInterrupted
    case parse
    case cancelled
    case unknown
}
```

未来增加其他模型时，只需要新增：

```text
OpenAIStreamAdapter
ClaudeStreamAdapter
DeepSeekStreamAdapter
LocalModelStreamAdapter
```

SwiftUI 层不需要知道当前供应商是谁。

---

# 七、Provider 协议参考：使用 URLSession.AsyncBytes 接收流

> JCodeForge 当前由 Java provider 层完成这项工作，下面是协议设计参考，不应在 Swift 客户端再实现一套模型请求链。

火山方舟流式请求应放在独立 Client 中。

```swift
actor ArkChatClient {
    private let session: URLSession
    private let decoder: JSONDecoder
    private let adapter: ArkStreamAdapter

    init(
        session: URLSession = .shared,
        decoder: JSONDecoder = JSONDecoder(),
        adapter: ArkStreamAdapter = ArkStreamAdapter()
    ) {
        self.session = session
        self.decoder = decoder
        self.adapter = adapter
    }
}
```

对外返回：

```swift
func streamChat(
    request: URLRequest
) -> AsyncThrowingStream<StreamEvent, Error> {
    AsyncThrowingStream { continuation in
        let task = Task {
            do {
                let (bytes, response) = try await session.bytes(for: request)

                guard let httpResponse = response as? HTTPURLResponse else {
                    throw ChatStreamError(
                        category: .network,
                        code: nil,
                        message: "服务器响应格式无效",
                        retryable: true
                    )
                }

                guard 200..<300 ~= httpResponse.statusCode else {
                    throw mapHTTPError(statusCode: httpResponse.statusCode)
                }

                var parser = SSEEventParser()

                for try await line in bytes.lines {
                    try Task.checkCancellation()

                    guard let payload = parser.consume(line: line) else {
                        continue
                    }

                    if payload == "[DONE]" {
                        continuation.yield(.completed)
                        continuation.finish()
                        return
                    }

                    do {
                        let data = Data(payload.utf8)
                        let chunk = try decoder.decode(
                            ArkChunkDTO.self,
                            from: data
                        )

                        let events = adapter.transform(chunk)

                        for event in events {
                            continuation.yield(event)
                        }
                    } catch {
                        // 单个事件解析失败时记录日志。
                        // 是否终止流取决于错误类型和连续失败次数。
                        logMalformedEvent(
                            payload: payload,
                            error: error
                        )
                    }
                }

                if Task.isCancelled {
                    throw CancellationError()
                }

                // 没有收到 DONE，但网络流结束。
                throw ChatStreamError(
                    category: .streamInterrupted,
                    code: nil,
                    message: "连接意外中断",
                    retryable: true
                )
            } catch is CancellationError {
                continuation.finish(
                    throwing: ChatStreamError(
                        category: .cancelled,
                        code: nil,
                        message: "生成已停止",
                        retryable: false
                    )
                )
            } catch {
                continuation.finish(throwing: error)
            }
        }

        continuation.onTermination = { @Sendable _ in
            task.cancel()
        }
    }
}
```

关键点：

1. 使用 `session.bytes(for:)`，不要使用 `data(for:)` 等待整个响应完成。
2. 使用 `bytes.lines` 按文本行消费 SSE。
3. 每轮检查 `Task.checkCancellation()`。
4. 在 `AsyncThrowingStream.onTermination` 中取消底层 Task。
5. HTTP 非 2xx 时，在进入流解析前直接失败。
6. 不要在这里修改 SwiftUI Store。
7. 不要在日志中打印 API Key。

---

# 八、Provider 协议参考：SSE 解析器

使用 `bytes.lines` 后，不需要自己解决 UTF-8 字符被网络数据块拆分的问题，但仍然需要按 SSE 规则组合事件。

一条 SSE 事件可能包含多行：

```text
data: 第一部分
data: 第二部分

```

空行表示当前 SSE 事件结束。

```swift
struct SSEEventParser {
    private var dataLines: [String] = []

    mutating func consume(line: String) -> String? {
        if line.isEmpty {
            guard !dataLines.isEmpty else {
                return nil
            }

            let payload = dataLines.joined(separator: "\n")
            dataLines.removeAll(keepingCapacity: true)
            return payload
        }

        // SSE 注释或心跳行。
        if line.hasPrefix(":") {
            return nil
        }

        guard line.hasPrefix("data:") else {
            return nil
        }

        var value = String(line.dropFirst(5))

        if value.first == " " {
            value.removeFirst()
        }

        dataLines.append(value)
        return nil
    }

    mutating func finish() -> String? {
        guard !dataLines.isEmpty else {
            return nil
        }

        defer {
            dataLines.removeAll(keepingCapacity: true)
        }

        return dataLines.joined(separator: "\n")
    }
}
```

必须测试：

* 一个事件一行
* 一个事件多行
* 多个事件连续出现
* 心跳行
* 空行
* `[DONE]`
* 非法 JSON
* 网络突然结束
* 中文内容
* 用户取消任务

禁止简单使用：

```swift
line.replacingOccurrences(
    of: "data: ",
    with: ""
)
```

然后立即 `JSONDecoder.decode`。

因为 SSE 事件不一定只有一行。

---

# 九、Provider 协议参考：火山方舟适配层

火山响应字段只能存在于 DTO 和 Adapter 中。

示意 DTO：

```swift
struct ArkChunkDTO: Decodable, Sendable {
    let id: String?
    let choices: [ArkChoiceDTO]
    let usage: ArkUsageDTO?
}

struct ArkChoiceDTO: Decodable, Sendable {
    let index: Int
    let delta: ArkDeltaDTO
    let finishReason: String?

    enum CodingKeys: String, CodingKey {
        case index
        case delta
        case finishReason = "finish_reason"
    }
}

struct ArkDeltaDTO: Decodable, Sendable {
    let content: String?

    // 按当前实际接入模型的返回字段补充：
    // let reasoningContent: String?
    // let toolCalls: [ArkToolCallDTO]?
}
```

Adapter：

```swift
struct ArkStreamAdapter: Sendable {
    func transform(
        _ chunk: ArkChunkDTO
    ) -> [StreamEvent] {
        var events: [StreamEvent] = []

        for choice in chunk.choices {
            if let content = choice.delta.content,
               !content.isEmpty {
                events.append(
                    .textDelta(
                        blockID: currentTextBlockID,
                        delta: content
                    )
                )
            }

            if choice.finishReason != nil {
                events.append(.completed)
            }
        }

        if let usage = chunk.usage {
            events.append(
                .usage(
                    TokenUsage(
                        promptTokens: usage.promptTokens,
                        completionTokens: usage.completionTokens,
                        totalTokens: usage.totalTokens
                    )
                )
            )
        }

        return events
    }
}
```

实现时必须以当前项目真实火山响应为准，不要仅照抄示例 DTO。

需要检查：

* 当前接口是 Chat Completions 还是 Responses 风格接口
* 普通文本字段
* 深度思考字段
* Function Calling 字段
* usage 返回时机
* finish reason
* 错误响应结构
* `[DONE]` 是否存在
* 服务端是否通过代理转换过流格式

---

# 十、流式 token 合并

这是性能优化中最重要的一部分。

JCodeForge 实际采用两级合并：Java `BridgeEventListener` 减少跨进程 NDJSON 频率，Swift `BridgeEventCoalescer` 控制展示频率。两层都把文本/thinking 类型切换、工具、权限、错误、完成视为强制 flush 屏障。下方 `StreamUpdateBuffer` 是通用参考，当前对应实现为 `BridgeEventCoalescer.State`。

禁止每收到一个 delta 就执行：

```swift
message.text += delta
```

即使只是修改一个字符串，仍然可能触发：

* Observation 通知
* `MessageRow.body` 重新计算
* Markdown 重新解析
* SwiftUI diff
* 文本布局
* 消息高度变化
* 自动滚动
* 界面重绘

推荐把网络事件和 UI 更新频率分离。

## StreamUpdateBuffer

```swift
actor StreamUpdateBuffer {
    typealias FlushHandler =
        @MainActor @Sendable ([UUID: String]) -> Void

    private var pending: [UUID: String] = [:]
    private var flushTask: Task<Void, Never>?

    private let interval: Duration
    private let onFlush: FlushHandler

    init(
        interval: Duration = .milliseconds(32),
        onFlush: @escaping FlushHandler
    ) {
        self.interval = interval
        self.onFlush = onFlush
    }

    func append(
        blockID: UUID,
        delta: String
    ) {
        pending[blockID, default: ""] += delta

        guard flushTask == nil else {
            return
        }

        flushTask = Task {
            try? await Task.sleep(for: interval)
            await flush()
        }
    }

    func flush() async {
        flushTask?.cancel()
        flushTask = nil

        guard !pending.isEmpty else {
            return
        }

        let changes = pending
        pending.removeAll(keepingCapacity: true)

        await onFlush(changes)
    }

    func cancel() {
        flushTask?.cancel()
        flushTask = nil
        pending.removeAll()
    }
}
```

推荐默认刷新间隔：

```swift
let streamFlushInterval: Duration = .milliseconds(32)
```

对应每秒最多约 31 次 UI 更新。

可以根据客户端性能调整到：

```text
16ms：更流畅，但 UI 压力更高
32ms：推荐默认值
50ms：低性能设备或复杂 Markdown
```

消息结束、停止或失败前必须强制：

```swift
await streamBuffer.flush()
```

否则最后一批字符可能还在缓冲区中。

---

# 十一、请求生命周期控制器

```swift
@MainActor
@Observable
final class ChatSessionController {
    enum GenerationState: Equatable {
        case idle
        case requesting
        case streaming
        case completed
        case stopped
        case failed(String)
    }

    private(set) var state: GenerationState = .idle

    private var generationTask: Task<Void, Never>?
    private var activeRequestID: UUID?

    private let client: ArkChatClient
    private let store: ChatStore

    init(
        client: ArkChatClient,
        store: ChatStore
    ) {
        self.client = client
        self.store = store
    }
}
```

发送请求：

```swift
func send(
    request: URLRequest,
    conversationID: UUID
) {
    guard generationTask == nil else {
        return
    }

    let requestID = UUID()
    let messageID = UUID()
    let textBlockID = UUID()

    activeRequestID = requestID
    state = .requesting

    let assistantMessage = ChatMessageModel(
        id: messageID,
        conversationID: conversationID,
        requestID: requestID,
        role: .assistant,
        status: .pending,
        blocks: [
            .text(
                TextContentBlock(
                    id: textBlockID,
                    text: ""
                )
            )
        ]
    )

    store.appendMessage(assistantMessage)
    store.activeRequestID = requestID
    store.activeMessageID = messageID

    let buffer = StreamUpdateBuffer { [weak self] changes in
        self?.apply(
            changes: changes,
            requestID: requestID,
            messageID: messageID
        )
    }

    generationTask = Task { [weak self] in
        guard let self else {
            return
        }

        do {
            let events = await client.streamChat(request: request)

            for try await event in events {
                try Task.checkCancellation()

                guard activeRequestID == requestID else {
                    continue
                }

                switch event {
                case .textDelta(let blockID, let delta):
                    state = .streaming
                    assistantMessage.status = .streaming

                    await buffer.append(
                        blockID: blockID,
                        delta: delta
                    )

                case .usage(let usage):
                    assistantMessage.usage = usage

                case .completed:
                    await buffer.flush()

                    assistantMessage.status = .completed
                    state = .completed

                case .failed(let error):
                    throw error

                default:
                    handleNonTextEvent(
                        event,
                        message: assistantMessage
                    )
                }
            }

            await buffer.flush()

            if assistantMessage.status == .streaming {
                assistantMessage.status = .completed
                state = .completed
            }
        } catch is CancellationError {
            await buffer.flush()

            assistantMessage.status = .stopped
            state = .stopped
        } catch {
            await buffer.flush()

            assistantMessage.status = .failed
            assistantMessage.error = mapMessageError(error)
            state = .failed(error.localizedDescription)
        }

        finishRequest(requestID: requestID)
    }
}
```

停止生成：

```swift
func stopGenerating() {
    guard generationTask != nil else {
        return
    }

    state = .stopped
    activeRequestID = nil

    generationTask?.cancel()
    generationTask = nil
}
```

必须使用 `requestID` 防止迟到事件污染新请求：

```swift
guard activeRequestID == requestID else {
    return
}
```

不能只靠：

```swift
generationTask?.cancel()
```

因为底层网络和事件队列中可能仍有已经到达的事件。

---

# 十二、主线程边界

所有 SwiftUI 可观察状态修改必须在主 Actor 上：

```swift
@MainActor
final class ChatStore {
}
```

以下工作不能放在主线程：

* 网络读取
* JSON 解码
* SSE 事件转换
* 大段 Markdown 解析
* 代码语法高亮
* 文件读写
* 数据库批量查询
* 大型文本切分

推荐边界：

```text
ArkChatClient actor
    网络与 JSON

MarkdownRenderPipeline actor
    Markdown 分段与解析

CodeHighlightingService actor
    代码高亮

@MainActor ChatStore
    最终 UI 状态
```

不要在 `View.body` 中执行：

```swift
let document = parseMarkdown(message.text)
```

因为 `body` 可能被频繁重新计算。

---

# 十三、SwiftUI Markdown 渲染策略

## 13.1 不建议只使用 AttributedString(markdown:)

简单文本可以使用：

```swift
let attributed = try? AttributedString(
    markdown: markdown
)

Text(attributed ?? AttributedString(markdown))
```

但 AI 回答通常还需要：

* fenced code block
* 表格
* 自定义引用块
* 复制代码按钮
* 语言标识
* 思考内容折叠
* Mermaid
* 数学公式
* 自定义链接行为

因此建议抽象：

```swift
protocol MarkdownRendering: Sendable {
    func render(
        markdown: String,
        isStreaming: Bool
    ) async throws -> RenderedMarkdownDocument
}
```

推荐路线：

### 路线 A：快速实现

使用成熟 SwiftUI Markdown 组件，但必须封装在自己的 `MarkdownRenderer` 后面。

业务代码不能直接依赖第三方 View。

### 路线 B：可控实现

使用 Swift Markdown Parser 生成 AST，然后将节点映射为自己的 SwiftUI 组件：

```text
Document
├── Heading
├── Paragraph
├── BlockQuote
├── UnorderedList
├── OrderedList
├── CodeBlock
├── Table
└── ThematicBreak
```

生产项目更推荐路线 B，因为可以控制：

* 流式渲染
* 样式
* 代码块
* 缓存
* 链接安全
* 大文本性能

---

# 十四、不要每次解析完整 Markdown

假设模型已经生成 20,000 字符。

每次新增几个字符后重新解析全部 20,000 字符，会导致越生成越卡。

推荐把 Markdown 拆成：

```text
已封闭的稳定片段
+
仍在生成的活动尾部
```

例如：

```text
Segment 1：完整标题，不再变化
Segment 2：完整段落，不再变化
Segment 3：完整列表，不再变化
Segment 4：完整代码块，不再变化
Tail：当前正在生成的段落
```

定义：

```swift
struct MarkdownSegment: Identifiable, Equatable, Sendable {
    enum Kind: Equatable, Sendable {
        case markdown
        case code(language: String?)
        case plainText
    }

    let id: UUID
    let kind: Kind
    let source: String
    let isFinal: Bool
    let revision: Int
}
```

消息流式增长时：

* 已完成 segment 保持不变
* 只更新最后一个 tail segment
* SwiftUI 只重新渲染 tail
* 代码围栏闭合后，生成新的稳定代码段
* 消息完成后，对最后 tail 执行最终解析

示意：

```swift
actor MarkdownSegmenter {
    private var stableSegments: [MarkdownSegment] = []
    private var tail = ""
    private var revision = 0

    func append(
        _ delta: String,
        isFinal: Bool
    ) -> [MarkdownSegment] {
        tail += delta
        revision += 1

        extractCompletedSegments()

        if isFinal {
            finalizeTail()
        }

        return stableSegments + currentTailSegment()
    }
}
```

`extractCompletedSegments()` 至少识别：

* 空行结束的普通段落
* 闭合的代码围栏
* 完整标题行
* 完整引用块
* 完整列表区域

不要直接按每个换行符切分，因为：

* 列表可能跨多行
* 代码块可能跨多行
* 表格依赖连续行
* 引用块可能跨多行

---

# 十五、未闭合代码围栏

流式输出中经常出现：

````markdown
```swift
struct Demo {
````

此时代码围栏还未闭合。

渲染层必须允许这种中间状态。

推荐做法：

````swift
func normalizedStreamingMarkdown(
    _ markdown: String
) -> String {
    let fenceCount = markdown
        .components(separatedBy: "```")
        .count - 1

    guard fenceCount.isMultiple(of: 2) == false else {
        return markdown
    }

    return markdown + "\n```"
}
````

注意：

* 只修改用于渲染的副本
* 不修改原始消息
* 不保存自动补上的围栏
* 消息完成后使用原始文本重新解析

更可靠的实现应该由 `MarkdownSegmenter` 维护代码围栏状态，而不是每次扫描全文。

---

# 十六、代码块组件

```swift
struct CodeBlockView: View {
    let language: String?
    let code: String
    let isStreaming: Bool

    @State private var wrapsLines = false
    @State private var isExpanded = true

    var body: some View {
        VStack(spacing: 0) {
            header

            if isExpanded {
                codeContent
            }
        }
    }
}
```

代码块顶部：

```swift
private var header: some View {
    HStack {
        Text(language ?? "Plain Text")
            .font(.caption)
            .foregroundStyle(.secondary)

        Spacer()

        Button {
            copyCode()
        } label: {
            Label("复制", systemImage: "doc.on.doc")
        }
        .buttonStyle(.borderless)
    }
    .padding(8)
}
```

macOS 复制：

```swift
#if os(macOS)
import AppKit

private func copyCode() {
    NSPasteboard.general.clearContents()
    NSPasteboard.general.setString(
        code,
        forType: .string
    )
}
#endif
```

iOS 复制：

```swift
#if os(iOS)
import UIKit

private func copyCode() {
    UIPasteboard.general.string = code
}
#endif
```

流式过程中：

```text
isStreaming == true
    使用纯文本等宽字体
    不执行完整语法高亮
```

完成后：

```text
isStreaming == false
    后台执行语法高亮
    缓存高亮结果
    回到主线程更新 UI
```

大型代码保护：

```swift
let maximumHighlightCharacters = 50_000
```

超过限制时：

* 不执行语法高亮
* 使用纯文本显示
* 保留复制功能
* 显示“代码较长，已关闭高亮”

---

# 十七、代码高亮服务

不要在 `CodeBlockView.body` 内执行高亮。

```swift
actor CodeHighlightingService {
    private var cache: [HighlightCacheKey: AttributedString] = [:]

    func highlight(
        code: String,
        language: String?
    ) async -> AttributedString {
        let key = HighlightCacheKey(
            codeHash: code.hashValue,
            language: language
        )

        if let cached = cache[key] {
            return cached
        }

        let result = performHighlighting(
            code: code,
            language: language
        )

        cache[key] = result
        return result
    }
}
```

缓存键至少包含：

* 代码内容 hash
* 语言
* 主题
* 字体配置

消息流式阶段不要进入缓存，因为内容仍在变化。

---

# 十八、消息 View 拆分

推荐：

```swift
struct ChatMessageList: View {
    let messages: [ChatMessageModel]

    var body: some View {
        LazyVStack(spacing: 16) {
            ForEach(messages) { message in
                MessageRow(message: message)
                    .id(message.id)
            }
        }
    }
}
```

消息行：

```swift
struct MessageRow: View {
    let message: ChatMessageModel

    var body: some View {
        switch message.role {
        case .user:
            UserMessageView(message: message)

        case .assistant:
            AssistantMessageView(message: message)

        case .system:
            SystemMessageView(message: message)
        }
    }
}
```

Assistant：

```swift
struct AssistantMessageView: View {
    let message: ChatMessageModel

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(message.blocks) { block in
                ContentBlockView(
                    block: block,
                    messageStatus: message.status
                )
                .id(block.id)
            }

            MessageStatusView(
                status: message.status,
                error: message.error
            )
        }
    }
}
```

禁止创建一个巨大 View 同时负责：

* 网络
* Markdown
* 滚动
* 持久化
* 错误
* 工具调用
* 复制
* 重试

---

# 十九、长会话列表

SwiftUI 中优先使用：

```swift
ScrollView {
    LazyVStack {
        ForEach(messages) { message in
            MessageRow(message: message)
        }
    }
}
```

但需要注意：

> `LazyVStack` 是延迟创建，不等同于完整的可回收虚拟列表。

对话特别长时，仍然建议实现历史消息窗口。

例如：

```swift
@Observable
@MainActor
final class ConversationWindow {
    var loadedMessages: [ChatMessageModel] = []
    var hasMoreBefore = true

    let pageSize = 40
}
```

初次加载：

```text
最近 40 条消息
```

用户滚动到顶部后：

```text
再加载前 40 条
```

不要首次进入会话就加载：

```text
全部 1000 条消息
```

分页加载历史消息时，必须保持当前视觉锚点，避免页面突然跳动。

---

# 二十、自动滚动策略

需要维护：

```swift
@MainActor
@Observable
final class ChatScrollState {
    var isNearBottom = true
    var userHasScrolledUp = false
    var hasUnreadStreamingContent = false
}
```

规则：

1. 用户发送消息时滚动到底部。
2. 用户位于底部附近时，流式内容自动跟随。
3. 用户主动上滑后停止自动滚动。
4. 显示“回到底部”按钮。
5. 新 token 到达时不抢夺用户位置。
6. 用户点击按钮后恢复底部跟随。
7. 不要每个网络 token 都滚动一次。
8. 每个 UI flush 最多滚动一次。

基础结构：

```swift
struct ChatScrollView: View {
    let messages: [ChatMessageModel]

    @State private var scrollState = ChatScrollState()

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 16) {
                    ForEach(messages) { message in
                        MessageRow(message: message)
                            .id(message.id)
                    }

                    Color.clear
                        .frame(height: 1)
                        .id(ChatScrollAnchor.bottom)
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if scrollState.userHasScrolledUp {
                    Button {
                        scrollToBottom(proxy: proxy)
                    } label: {
                        Image(systemName: "arrow.down")
                    }
                    .buttonStyle(.borderedProminent)
                    .padding()
                }
            }
        }
    }
}
```

滚到底部：

```swift
private func scrollToBottom(
    proxy: ScrollViewProxy,
    animated: Bool = true
) {
    let action = {
        proxy.scrollTo(
            ChatScrollAnchor.bottom,
            anchor: .bottom
        )
    }

    if animated {
        withAnimation(.easeOut(duration: 0.2)) {
            action()
        }
    } else {
        action()
    }
}
```

不要使用过长动画跟随流式输出，否则内容增长速度高于动画速度时会出现拖拽感。

流式期间可以：

```swift
withAnimation(nil) {
    proxy.scrollTo(
        ChatScrollAnchor.bottom,
        anchor: .bottom
    )
}
```

或者采用非常短的动画。

---

# 二十一、检测用户是否位于底部

如果当前部署目标支持新的 Scroll Geometry API，优先根据滚动几何信息计算：

```swift
.onScrollGeometryChange(
    for: Bool.self
) { geometry in
    let distance =
        geometry.contentSize.height
        - geometry.contentOffset.y
        - geometry.containerSize.height

    return distance < 80
} action: { _, isNearBottom in
    scrollState.isNearBottom = isNearBottom

    if isNearBottom {
        scrollState.userHasScrolledUp = false
        scrollState.hasUnreadStreamingContent = false
    }
}
```

注意：

* 滚动几何变化频率很高
* 只提取一个简单的 `Bool`
* 不要把完整 Geometry 写入 Store
* 不要因此刷新整个聊天页面

如果部署目标不支持该 API，则使用底部 sentinel 加 `GeometryReader` 或 PreferenceKey 兼容实现。

---

# 二十二、流式滚动触发时机

滚动动作应绑定到 UI 批量更新，而不是绑定到网络 chunk。

正确链路：

```text
收到 20 个网络 delta
    ↓
StreamUpdateBuffer 合并
    ↓
一次 ChatStore 更新
    ↓
一次 SwiftUI 布局
    ↓
最多执行一次滚到底部
```

错误链路：

```text
收到一个 token
    ↓
更新 Store
    ↓
更新 Markdown
    ↓
滚动
    ↓
重复几百次
```

---

# 二十三、持久化策略

可以继续使用项目当前数据库。

如果项目使用 SwiftData，则建立 Repository，不要让 View 直接访问 `ModelContext`。

```swift
protocol ConversationRepository: Sendable {
    func saveUserMessage(
        _ message: ChatMessage
    ) async throws

    func saveAssistantSnapshot(
        _ message: ChatMessage
    ) async throws

    func finalizeAssistantMessage(
        _ message: ChatMessage
    ) async throws

    func loadMessages(
        conversationID: UUID,
        before: Date?,
        limit: Int
    ) async throws -> [ChatMessage]
}
```

不要每个 token 保存一次数据库。

推荐：

```text
用户消息：
立即保存

assistant 消息创建：
保存空消息记录

流式阶段：
每 750ms 保存一次快照

完成、停止或失败：
立即执行最终保存
```

保存节流器：

```swift
actor MessagePersistenceScheduler {
    private var saveTask: Task<Void, Never>?

    func schedule(
        operation: @escaping @Sendable () async -> Void
    ) {
        saveTask?.cancel()

        saveTask = Task {
            try? await Task.sleep(
                for: .milliseconds(750)
            )

            guard !Task.isCancelled else {
                return
            }

            await operation()
        }
    }

    func cancel() {
        saveTask?.cancel()
        saveTask = nil
    }
}
```

最终保存不能依赖节流任务：

```swift
await scheduler.cancel()
try await repository.finalizeAssistantMessage(message)
```

---

# 二十四、错误处理

## 用户取消

不是失败状态：

```text
已停止生成
[重新生成]
```

状态：

```swift
message.status = .stopped
```

## 网络中断

如果已有部分内容：

```text
已保留生成内容，但连接意外中断
[重试] [重新生成]
```

## 认证错误

```text
API Key 无效或没有访问权限
```

不要自动无限重试。

## 限流

```text
请求过于频繁，请稍后重试
```

如服务端返回重试时间，可以展示该信息。

## 解析错误

单个 SSE JSON 解析失败时：

* 记录脱敏日志
* 继续尝试处理后续事件
* 统计连续失败次数
* 连续多次失败后终止本次请求

日志不能记录：

* API Key
* Authorization Header
* 用户完整敏感对话
* 未脱敏工具参数

---

# 二十五、重新生成

重新生成不要覆盖旧回答。

推荐关系：

```swift
struct AssistantMessageVersion: Identifiable, Sendable {
    let id: UUID
    let parentUserMessageID: UUID
    let versionIndex: Int
}
```

UI 可以显示：

```text
‹ 1 / 3 ›
```

重新生成时：

1. 找到对应 user 消息。
2. 重新构造该位置以前的上下文。
3. 创建新的 assistant 消息版本。
4. 保留原版本。
5. 同一会话同时只能有一个 active generation。

第一阶段可以只实现重新生成。

“继续生成”容易出现重复文本，可以放到第二阶段。

---

# 二十六、应用生命周期

macOS 窗口关闭、会话切换或 View 消失时，需要明确决定是否取消请求。

禁止依赖：

```swift
.onDisappear {
    controller.stopGenerating()
}
```

因为 SwiftUI View 可能因导航或布局变化短暂消失。

建议：

* Controller 生命周期高于单个 Message View
* Controller 由窗口级或会话级容器持有
* 用户显式关闭会话时再决定是否取消
* 应用退出前保存当前 assistant 快照
* 会话切换时通过 conversationID 隔离事件

---

# 二十七、性能指标

增加调试指标：

```swift
struct ChatRenderMetrics: Sendable {
    var requestStartedAt: ContinuousClock.Instant?
    var firstChunkAt: ContinuousClock.Instant?
    var firstUIFlushAt: ContinuousClock.Instant?
    var completedAt: ContinuousClock.Instant?

    var receivedEventCount = 0
    var receivedCharacterCount = 0
    var uiFlushCount = 0
    var markdownParseCount = 0
    var codeHighlightCount = 0
}
```

必须观察：

* 首个流事件延迟
* 首次 UI 展示延迟
* 网络事件数
* UI flush 次数
* Markdown 解析次数
* 单次主线程更新时间
* 当前消息 body 重算次数
* 历史消息 body 重算次数
* 代码高亮次数
* 内存增长
* 会话切换后对象是否释放

基本要求：

```text
receivedEventCount 明显大于 uiFlushCount
```

例如：

```text
网络事件：1200
UI 更新：150
```

如果两者接近：

```text
网络事件：1200
UI 更新：1180
```

说明仍然接近逐 token 更新。

---

# 二十八、测试要求

## SSEEventParser

至少覆盖：

1. 单行 data。
2. 多行 data。
3. 连续多个事件。
4. 空行。
5. 注释行。
6. `[DONE]`。
7. 非法 JSON。
8. 中文字符。
9. 流突然结束。
10. 用户取消。

## StreamUpdateBuffer

至少覆盖：

1. 多个 delta 合并。
2. 不同 block 分别合并。
3. 32ms 内只 flush 一次。
4. 完成时立即 flush。
5. 停止时立即 flush。
6. cancel 后不再更新。
7. 旧 requestID 事件被忽略。

## ChatSessionController

至少覆盖：

1. 请求状态迁移。
2. 正常完成。
3. 主动停止。
4. 网络失败。
5. HTTP 401。
6. HTTP 429。
7. 流中断。
8. 重新生成。
9. 同时发送两次。
10. 迟到事件。

## Markdown

至少覆盖：

1. 普通段落。
2. 标题。
3. 列表。
4. 引用。
5. 表格。
6. 行内代码。
7. 完整代码块。
8. 未闭合代码块。
9. 超长代码块。
10. 含特殊字符的代码。
11. 流式代码围栏闭合。
12. 完成后重新解析。

## 滚动

至少覆盖：

1. 新消息发送后到底部。
2. 位于底部时自动跟随。
3. 用户上滑后停止跟随。
4. 新内容不会把用户拉回底部。
5. 点击按钮回到底部。
6. 代码块展开后位置稳定。
7. 加载历史消息后位置稳定。
8. 200 条消息正常滚动。

---

# 二十九、性能验收

## 长回复

使用至少 20,000 字符的模型回复测试。

要求：

* 输入框仍然可以正常输入
* 窗口拖动和滚动可用
* 不逐 token 更新 UI
* 流式阶段不反复高亮整个代码块
* 已完成段落不反复解析
* 只有当前 assistant 消息持续变化
* 历史消息不全部重绘
* 停止生成后内容完整保留

## 长会话

使用至少 200 条消息测试。

要求：

* 首次打开时间可接受
* 采用 LazyVStack
* 采用历史消息分页或窗口加载
* 加载更早消息时滚动位置稳定
* 当前消息生成时历史消息保持稳定
* 会话切换后旧消息对象可以释放
* 不存在持续增长的 Task 或监听器

## 长代码

使用至少 50,000 字符的代码块测试。

要求：

* 流式阶段使用纯文本
* 不阻塞主线程
* 超过阈值后关闭高亮
* 复制仍然可用
* 横向滚动正常

---

# 三十、实施顺序

> 2026-08-01 实施状态：第 1‑4 和第 6 阶段的 JCodeForge 适配项已落地；第 5 的异步高亮与第 8 的 Instruments 实机基线仍是后续任务。

## 第一阶段：协议和事件解耦（✅）

实现：

* Java provider adapter 和 Agent Core
* NDJSON `BridgeRuntime`
* typed Bridge payload
* 请求取消和错误映射

此阶段不改 UI 样式。

## 第二阶段：批量更新（✅）

实现：

* Java 源端合并 + Swift `BridgeEventCoalescer`
* subscription generation/requestID 隔离
* 32ms 展示 flush
* 完成前强制 flush
* 停止前强制 flush

这是最高优先级阶段。

## 第三阶段：消息模型（✅）

实现：

* `ChatMessageModel`
* `ContentBlock`
* 单消息更新
* 稳定 UUID
* 历史消息不重建

## 第四阶段：Markdown（✅ 基础版）

实现：

* `MarkdownSegmenter`
* 稳定 segment
* 活动 tail
* 未闭合代码块
* 完成后最终解析
* 渲染缓存

## 第五阶段：代码块（🚧）

实现：

* `CodeBlockView`
* 复制
* 折叠
* 横向滚动
* 自动换行
* 完成后异步高亮
* 大代码保护

## 第六阶段：滚动体验（✅）

实现：

* 底部距离检测
* 用户上滑检测
* 回到底部按钮
* 每次 flush 最多滚动一次
* 历史消息加载锚点

## 第七阶段：持久化（✅ 会话 JSONL，🚧 展示快照）

实现：

* Repository
* 流式快照节流
* 完成后最终保存
* 应用退出恢复
* 会话分页加载

## 第八阶段：测试和 Profiling（✅ 测试，⏳ Instruments）

使用：

* XCTest
* Instruments Time Profiler
* SwiftUI 更新分析
* Allocations
* Leaks
* Main Thread 检查

---

# 三十一、交给编码 AI 的执行要求

开始修改代码前，先完成以下检查：

1. 阅读 Java Core 与 Swift Package 的当前目录。
2. 确认最低 macOS 版本与可用的 SwiftUI scroll API。
3. 找到 Java provider 的模型请求入口。
4. 找到 provider stream → `AgentEventListener` → NDJSON 的完整路径。
5. 确认 `BridgeRuntime` 的后台解码、取消和 session 分发边界。
6. 找到 `SessionViewModel` 和 `ConversationItem` 状态入口。
7. 找到 Markdown 渲染组件。
8. 找到自动滚动代码。
9. 找到消息持久化代码。
10. 确认当前 Markdown 第三方依赖。
11. 确认 Anthropic/OpenAI-compatible 接口的真实流式响应样本与 Bridge 事件样本。
12. 输出当前实现的问题清单。
13. 输出计划修改的文件清单。
14. 再开始逐步编码。

修改要求：

* 不一次性推翻整个项目
* 每个阶段保持项目可以编译
* 优先复用现有 SwiftUI 组件
* 网络和解析代码不得放入 View
* UI 状态必须遵守 MainActor
* 网络、Markdown 和高亮不得阻塞主线程
* 不逐 token 更新 SwiftUI
* 不逐 token 写数据库
* 不在日志中暴露 API Key
* 不将 API Key硬编码进客户端源码
* 核心组件必须增加 XCTest
* 每次修改后运行编译和测试
* 修复全部 Swift Concurrency 警告
* 不通过关闭严格并发检查来掩盖问题

最终输出：

1. 当前架构问题。
2. 重构后的架构。
3. 修改文件列表。
4. 核心代码实现。
5. Swift Concurrency 隔离说明。
6. Markdown 渲染方案。
7. 自动滚动方案。
8. XCTest 测试结果。
9. Instruments 性能结果。
10. 尚未解决的风险。

---

# 三十二、最高优先级结论

本次重构最先完成以下四项：

```text
1. Java provider 流与 SwiftUI View 通过 Bridge 解耦
2. Bridge delta 按 32ms 合并后批量更新
3. 只有当前 assistant 消息发生状态变化
4. Markdown 只重解析活动尾部
```

不要先花大量时间更换 Markdown 库或调整视觉样式。

只要仍然存在以下代码：

```swift
for try await chunk in stream {
    message.content += chunk
}
```

并且 `message.content` 每次变化都会重新解析完整 Markdown，那么客户端在长回复下依然会逐渐卡顿。
