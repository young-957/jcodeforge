# Composer 2.0、Steer 与 Queue 后端实现说明

> 文档状态：已实现，对应 `codex/2026-07-31-macos-desktop` 工作分支。
>
> 阅读目标：理解 macOS Composer 如何把“运行中纠正”和“稍后执行”送进 Java Agent，
> 以及队列为什么在崩溃恢复时不会悄悄丢失或重复执行。

## 1. 先看结论

Composer 2.0 把发送动作拆成三种明确语义：

| 动作 | 何时使用 | 模型看到消息的时机 | 是否单独开启下一轮 |
| --- | --- | --- | --- |
| Submit | 当前会话空闲 | 立即 | 是 |
| Steer | 当前回合仍在运行 | 当前原子步骤完成后的安全边界 | 否，纠正当前回合 |
| Queue | 希望当前回合结束后再做 | 前面的回合成功结束后 | 是 |

这不是三个按钮调用同一个 `submit`。后端分别维护：

- `AgentSession` 内的临时 Steer inbox：只服务当前运行中的回合。
- `BridgeSession` 内的持久 Prompt queue：跨回合排队，可以编辑、删除、移动和恢复。
- `.jcodeforge/sessions/*.jsonl`：记录对话与队列事件，是崩溃恢复的事实来源。

最重要的两条不变量是：

1. Steer 绝不插在 assistant `tool_call` 和 user `tool_result` 之间，否则会破坏
   Anthropic/OpenAI 工具协议的消息顺序。
2. Queue 从“排队项”变成“用户消息”只写一个 `prompt_queue_started` 事件，避免崩溃时
   出现任务既不在队列、也不在对话历史中的空窗。

## 2. 总体数据流

```mermaid
flowchart LR
    C["SwiftUI Composer"] --> VM["SessionViewModel"]
    VM --> BC["BridgeClient"]
    BC -->|"NDJSON request"| BH["Java BridgeHost"]
    BH --> BS["BridgeSession"]
    BS -->|"Steer inbox"| AS["AgentSession"]
    BS -->|"Durable queue"| SJ["SessionJournal"]
    AS --> MC["ModelClient"]
    AS --> TR["ToolRegistry + Permission"]
    AS --> SJ
    SJ --> JL["JSONL transcript"]
    AS --> BEL["BridgeEventListener"]
    BS --> BEL
    BEL -->|"ordered NDJSON events"| VM
```

职责边界：

- `BridgeHost`：校验请求、路由协议，不做会话调度。
- `BridgeSession`：一个桌面会话的生命周期、串行执行器、Queue 和暂停策略。
- `AgentSession`：唯一的模型/工具循环，以及 Steer 的安全注入。
- `SessionJournal` / `JsonlSessionStore`：先落盘、后改内存的持久化边界。
- `SessionViewModel`：把 Bridge 事件映射为界面状态，不复制 Java 的执行规则。

## 3. Steer：纠正正在运行的回合

### 3.1 为什么不能收到后立刻追加 history

工具调用在模型协议中是成对的：

```text
assistant: tool_call(id = t1)
user:      tool_result(tool_call_id = t1)
```

如果另一个线程在两者之间直接插入一条用户纠正消息，Provider 可能拒绝请求，模型也可能
无法把工具结果和调用配对。因此 `BridgeSession.steerPrompt` 只调用
`AgentSession.offerSteer`，把不可变的 `SteeringPrompt` 放进 inbox；真正追加 history
仍由 Agent 的单线程循环完成。

### 3.2 安全边界

`AgentSession` 会在以下位置 drain inbox：

1. 发起下一次模型请求前。
2. 完整执行一组工具调用并追加全部 `tool_result` 后。
3. 模型准备结束当前回合时；如果发现新 Steer，则不结束，追加纠正并继续请求模型。

```mermaid
sequenceDiagram
    participant UI as Composer
    participant BS as BridgeSession
    participant AS as AgentSession
    participant M as Model
    participant T as Tools

    AS->>M: 当前 ModelRequest
    UI->>BS: prompt.steer
    BS->>AS: offerSteer(prompt)
    AS-->>BS: accepted
    M-->>AS: assistant + tool_call
    AS->>T: 完整执行工具组
    T-->>AS: tool_result
    AS->>AS: append tool_result, drain Steer
    AS-->>UI: prompt.steer.applied
    AS->>M: 历史 + 纠正消息
```

`prompt.steer.applied` 表示消息已经进入模型可见历史。SwiftUI 在收到这个事件后才把纠正
内容显示成 UserMessage，避免它在视觉上切断仍在流式增长的 assistant 消息。

### 3.3 回合结束竞态

用户点击 Steer 时，模型可能恰好结束。处理方式不是丢消息或报随机错误：

- `AgentSession.drainSteersOrCloseIntake()` 在同一把锁里完成“取走消息”或“关闭入口”。
- 若 `offerSteer` 返回 `false`，`BridgeSession` 自动把相同文本降级成 Queue。
- 返回给 Swift 的 `delivery` 是后端最终选择的 `steer` 或 `queue`，UI 不猜测。

### 3.4 失败与取消

后端一旦确认接受 Steer，就不能因为网络失败或取消而静默丢弃。
`AgentSession.runPendingTurn()` 的 `finally` 会调用 `persistUnappliedSteers()`：尚未到达安全
边界的 Steer 会作为待处理用户上下文写入历史，之后可以 Retry 继续。

Steer 的当前限制：它不会中断一个正在读取中的 HTTP/SSE 响应，也不会打断已经开始的
单个工具调用；它在下一个协议安全边界生效。这是有意保证工具协议与副作用确定性的选择。

## 4. Queue：可编辑、持久且顺序执行

### 4.1 会话状态机

每个 `BridgeSession` 使用一个单线程 executor。executor 的线程由 Java 21 虚拟线程工厂
创建；不同会话可并发，同一会话的回合严格串行。

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> Running: Submit / idle Enqueue
    Running --> Running: Steer accepted
    Running --> Queued: Enqueue
    Running --> Completed: current turn succeeds, queue empty
    Running --> Running: current turn succeeds, dequeue next
    Running --> Paused: cancel / error, queue remains
    Paused --> Running: Resume queue
    Completed --> Running: new Submit / Enqueue
```

Queue 最多保存 100 项。每项是 `QueuedPrompt(id, text, createdAt)`，ID 在编辑和移动时
保持不变，因此 SwiftUI 的列表 identity 和 JSONL 审计记录都稳定。

### 4.2 执行规则

- 运行中 Enqueue：追加到队尾，当前回合不受影响。
- 空闲时 Enqueue：仍然先持久化为队列项，然后立即调度第一项。
- 当前回合成功：自动取下一项，继续串行执行。
- 当前回合失败或取消：保留其余项并把队列标记为 paused。
- App 恢复含队列的历史会话：默认 paused，不会因为打开会话就自动产生模型调用或文件副作用。
- 用户点击 Resume queue：从队首继续。
- Clear：清空 conversation 和 Queue；JSONL 审计历史仍保留，只是 replay 状态被清空。

队列支持 `update`、`remove` 和 `move`。这些修改全部先调用 `SessionJournal` 成功落盘，
再替换内存队列并发出 `prompt.queue.changed` 快照。

### 4.3 崩溃安全的 dequeue

一个常见错误实现是：

```text
写“从队列删除”事件 → 进程崩溃 → 还没写用户消息
```

这样恢复后任务永久丢失。JCodeForge 使用单个 `prompt_queue_started` 事件同时表达：

```text
remove queue[promptId] + append ChatMessage.user(text)
```

内存调度可以先把队首移出，真正运行时由 `AgentSession.submitQueuedPrompt` 原子写入上述
事件，再修改 history。因而崩溃结果只有两种：

| 崩溃位置 | 恢复结果 |
| --- | --- |
| `prompt_queue_started` 落盘前 | 项目仍在持久队列中，不丢失 |
| `prompt_queue_started` 落盘后 | 项目已成为待处理 user turn，可 Retry，不重复入队 |

这保证的是“不会静默丢失”，而不是对任意 Shell/外部副作用做 exactly-once。工具执行中崩溃
仍沿用项目原有策略：结果记为未知失败，不自动重放有副作用的工具。

## 5. JSONL 事件

`JsonlSessionStore` replay 后同时得到 `history` 和 `queuedPrompts`。本功能增加：

| 事件 | 作用 |
| --- | --- |
| `prompt_queued` | 添加队列项 |
| `prompt_queue_updated` | 按 ID 修改文本 |
| `prompt_queue_removed` | 按 ID 删除 |
| `prompt_queue_reordered` | 保存完整 ID 顺序 |
| `prompt_queue_started` | 原子地移出队列并追加 user history |
| `cleared` | 清空 history 与 queue 的 replay 状态 |

日志继续使用 schema version 1；新增的是向后兼容事件类型，没有改变已有消息内容块编码。

## 6. Bridge 协议

### 6.1 Swift 发给 Java

| 请求 | 主要字段 | 结果/行为 |
| --- | --- | --- |
| `prompt.submit` | `sessionId`, `text` | 空闲时开始普通回合 |
| `prompt.steer` | `sessionId`, `text` | 返回最终 `delivery`；结束竞态时可为 queue |
| `prompt.enqueue` | `sessionId`, `text` | 返回 prompt ID 和队列位置 |
| `prompt.queue.update` | `sessionId`, `promptId`, `text` | 修改尚未开始的项 |
| `prompt.queue.remove` | `sessionId`, `promptId` | 删除尚未开始的项 |
| `prompt.queue.move` | `sessionId`, `promptId`, `index` | 移动并持久化完整顺序 |
| `prompt.queue.resume` | `sessionId` | 恢复暂停队列 |
| `session.list` | `projectId` | 返回可恢复会话摘要，不把 JSONL 解析放进 SwiftUI |
| `project.files.list` | `projectId`, `limit` | 返回有界的 workspace 相对文件路径 |

### 6.2 Java 发给 Swift

| 事件 | 意义 |
| --- | --- |
| `prompt.steer.applied` | Steer 已进入模型可见 history |
| `prompt.queue.changed` | 权威队列快照，包含 `paused` 和全部 prompts |
| `prompt.dequeued` | 某项已开始，Swift 可创建对应 UserMessage |

`session.create` 和 `session.resume` 的 result 也包含 `queuedPrompts` 与 `queuePaused`，
因此界面不依赖“恰好收到某个增量事件”才能显示恢复后的队列。

## 7. SwiftUI Composer 2.0

`Composer` 在运行中保持可输入，并显示 Steer / Queue 分段选择器：

- Steer：按钮发送纠正，等待 `prompt.steer.applied` 后进入时间线。
- Queue：加入可见队列；用户可以原地编辑、保存、上移、下移或删除。
- 暂停队列显示 Resume queue。
- `/steer <text>`、`/queue <text>`、`/stop`、`/retry`、`/clear`、`/help` 提供命令发现。
- 输入 `@` 后从当前 workspace 的有界文件索引中补全。
- 拖入文件或使用附件按钮，会插入 `@relative/path`；带空格路径编码为
  `@{relative/path with spaces}`。

`@` 当前是“工作区文本上下文引用”，不是把二进制文件上传给模型。系统提示会要求模型
把它当作路径并按需调用 `read_file`。真正的递归索引位于 Java
`WorkspaceIndexService`，Swift `WorkspaceFileIndex` 只校验文件选择器/拖放路径是否仍在
workspace 边界内。索引最多扫描 6000 项，忽略 `.git`、状态目录、构建目录、依赖目录、
隐藏目录、package 与 symlink 目录；工作区外文件会被拒绝。

macOS 的 Documents/File Provider 有时会让原生 `opendir()` 长时间阻塞。索引因此在两个
daemon platform thread 的有界执行器中运行，5 秒后返回明确错误；不会无限占用虚拟线程
carrier，也不会让 Bridge 的其他请求失去响应。AppState 保留最后一次成功快照，在侧栏、
Composer 和 Files 面板显示 Retry。重新选择同一个项目目录会刷新 security-scoped bookmark、
复用原项目 ID，并在 Bridge 启动前激活授权，使 Java 子进程继承访问权。

## 8. 推荐代码阅读顺序

明天读代码时建议按下面顺序，每一步只追一个问题：

1. `bridge/BridgeProtocol.java`：有哪些请求和事件？
2. `bridge/BridgeHost.java`：请求如何校验并路由？
3. `bridge/BridgeSession.java`：每会话串行、Queue 和暂停状态如何工作？
4. `agent/AgentSession.java`：Steer 在哪些安全边界进入 history？
5. `session/SessionJournal.java`：Agent 和存储之间的抽象边界是什么？
6. `session/JsonlSessionStore.java`：事件如何落盘和 replay？
7. `BridgeClient/BridgeClient.swift`：Swift 如何调用协议？
8. `Features/Sessions/SessionViewModel.swift`：事件如何成为 UI 状态？
9. `Features/Conversation/Composer.swift`：交互如何呈现？
10. `bridge/WorkspaceIndexService.java`：会话/文件索引如何做边界、数量和阻塞隔离？
11. `ConversationCore/ComposerInputParser.swift` 与 `WorkspaceFileIndex.swift`：纯解析和拖放
    路径校验为什么从 View 中拆出？

## 9. 测试对应关系

| 测试 | 证明什么 |
| --- | --- |
| `AgentSessionTest.appliesSteerAtAStableBoundaryAndContinuesTheSameRun` | Steer 在边界生效并继续同一 run |
| `JsonlSessionStoreTest` 的 queue round-trip | 添加、编辑、排序、删除可恢复 |
| `JsonlSessionStoreTest` 的 atomic start | started 事件同时移队列、进 history |
| `BridgeHostContractTest.queuedPromptWaitsForTheCurrentTurnThenStartsAutomatically` | Bridge 端真实等待、出队和顺序执行 |
| `BridgeHostContractTest.workspaceIndexesAreAvailableThroughTheBridge` | 会话与文件索引走正式 NDJSON 契约 |
| `WorkspaceIndexServiceTest` | 标题派生、忽略目录和相对路径 |
| `ComposerInputParserTests` | `@`、空格路径和 `/` 命令解析 |
| `BridgeClientTests` | Queue/Steer payload 解码与 delivery 语义 |

本地回归命令：

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 \
PATH=/opt/homebrew/opt/openjdk@21/bin:$PATH \
mvn test

cd macos/JCodeForgeDesktop
swift test
```

当前命令行工具链环境会完整编译 Swift 测试 target；在完整 Xcode 环境中可由 Xcode Test
执行 Swift Testing 用例。

## 10. 后续扩展时不要破坏的边界

- 想做“立即中断并 Steer”时，应新增显式 interrupt-and-steer 状态，而不是从 UI 线程改 history。
- 想并行执行 Queue 时，应先引入 worktree/资源隔离；不能直接把每会话 executor 改成并发池。
- 想上传图片/二进制附件时，应新增内容块与 Bridge attachment 协议，不要把 base64 塞进文本。
- 想把 Queue 扩成任务图时，可保留 `QueuedPrompt.id` 和 journal 事件模型，在其上增加依赖与状态。
- 任何新事件都应遵循“先持久化成功，再改变内存可观察状态”。
