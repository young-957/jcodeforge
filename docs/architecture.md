# JCodeForge 架构

## 核心判断

Coding Agent 的核心循环很薄：

1. 汇集系统指令、历史消息和工具定义。
2. 调用模型。
3. 如果模型返回工具调用，经过权限检查后执行工具。
4. 把工具结果作为下一条用户消息送回模型。
5. 直到模型结束当前回合或达到安全上限。

真正的工程复杂度在循环周围：上下文、工具契约、权限、工作区隔离、恢复、持久化和可观察性。

## 模块边界

```text
CLI
 ├─ TerminalIO
 │   ├─ JLine Unicode 行编辑与工作区历史
 │   ├─ StreamingMarkdownRenderer
 │   │   └─ CommonMark/GFM AST → JLine AttributedString
 │   └─ 非交互式 BufferedReader 与纯文本回退
 ├─ SlashCommandRegistry
 │   ├─ help / clear / model / retry / session / exit
 │   └─ CommandContext → SessionControl
 └─ AgentSession
     ├─ ModelClient
     │   ├─ RetryingModelClient
     │   ├─ AnthropicHttpModelClient
     │   └─ OpenAiCompatibleModelClient
     ├─ ModelCatalog
     │   ├─ ModelCatalogParser
     │   └─ CachingModelCatalog
     ├─ ToolRegistry
     │   ├─ read_file / glob / grep
     │   └─ edit_file / write_file / bash
     ├─ PermissionPolicy
     ├─ SessionJournal
     │   └─ JsonlSessionStore
     └─ Workspace
         ├─ PathGuard
         └─ ReadLedger
```

### `model`

定义与厂商无关的消息、内容块、工具调用和停止原因。Agent 核心不依赖
Anthropic/OpenAI SDK 或任何厂商的 HTTP JSON 形状。

### `provider`

协议差异被限制在适配器边界：

- `AnthropicHttpModelClient` 映射 Messages API 的 `tool_use` /
  `tool_result` 内容块，同时支持 `x-api-key` 与 Bearer 两种认证。模型返回的
  `thinking` / `redacted_thinking` 会原样保留在历史中，以满足后续工具回合的协议
  连续性；是否把 Provider 返回的 thinking 摘要展示到终端由 CLI 独立控制。流式模式
  解析 SSE 的 message/content block 生命周期，并在 `content_block_stop` 后把分段
  工具 JSON 解析为对象。
- `OpenAiCompatibleModelClient` 映射 Chat Completions 的
  `tool_calls` / `tool` 消息；流式模式累积 text、`reasoning_content` delta 和
  function call 的名称、ID 与参数片段。

两者都转换为同一套 `ModelRequest`、`ModelResponse` 和 `ContentBlock`，
并通过同一个 `ModelCatalog` 暴露 provider 的 `/models` 目录，因此工具循环、
权限和工作区代码不需要知道当前模型网关。

`ReasoningEffort` 是厂商无关的 `auto/low/medium/high` 请求设置。Anthropic
适配器将非 auto 值映射为 `output_config.effort`，OpenAI-compatible 适配器映射为
`reasoning_effort`。不支持该档位的模型由 Provider 返回明确错误，用户可切回 auto。

`ModelClient.stream` 和 `ModelStreamListener` 是厂商无关的文本与 thinking 增量边界。
不能原生流式的测试或适配器可使用默认实现，将一次性响应作为单个增量发出。
`RetryingModelClient` 包装具体 provider，对 EOF、超时、连接失败和可恢复 HTTP
状态执行带抖动的指数退避。若当前尝试已经发出文本或 thinking，则不自动重试，避免重复
展示；HTTP 错误分类和 `Retry-After` 解析由 provider 共用。

`ModelCatalogParser` 将厂商响应规整为 `ModelDescriptor`。对于带方舟能力元数据的
目录，它只保留未停用、支持文本生成和 function calling 的模型；普通兼容服务若
没有这些扩展字段，则保留标准 `/models` 条目。`CachingModelCatalog` 在 CLI
边界提供 5 分钟缓存，避免每次打开 `/model` 都访问网络。

### `agent`

维护消息历史并实现唯一的 Agent 循环。该层只做调度，不包含具体文件和 Shell 逻辑。
`SessionControl` 是供交互命令使用的窄接口，允许读取/切换模型和推理强度、清空会话、
查询消息数，以及继续待处理回合。

用户消息写入日志后、最终 assistant 消息写入前的状态称为“待处理回合”。模型请求
失败或流中断时保留这个状态；`/retry` 从现有历史继续，不会再次追加用户输入。
此约束也适用于恢复后以 user/tool-result 消息结尾的会话。

每次历史变更先写入厂商无关的 `SessionJournal`，成功后再修改内存状态。默认测试构造器
使用 no-op journal；CLI 注入工作区本地的 JSONL journal。因此模型调用循环不依赖
Jackson、文件格式或具体存储位置。

Desktop 运行中的纠正消息通过 `offerSteer` 进入线程安全 inbox，并且只由 Agent 单线程循环
在模型请求前、完整工具结果后或回合结束前的安全边界追加。它不会插入 assistant
`tool_call` 与 user `tool_result` 之间。回合结束与 Steer 到达的竞态通过同一把锁关闭；
来得太晚的 Steer 由 Bridge 自动降级为下一轮 Queue，已经确认接收的 Steer 在失败或取消时
也会先持久化，避免丢失。

### `cli.command`

所有 `/...` 命令实现同一个 `SlashCommand` 接口，并通过
`SlashCommandRegistry` 注册名称与别名。命令只接触 `CommandContext`，
不会依赖模型厂商适配器或具体工具。

新增命令时只需实现 `SlashCommand` 并注册，无需修改交互循环。`/model`
通过 `CommandContext` 中的 `ModelCatalog` 获取编号菜单，再更新 `AgentSession`
的运行时模型；下一次构造厂商无关的 `ModelRequest` 时自然生效，因此 Anthropic
和 OpenAI-compatible 共用同一套发现与切换逻辑。目录加载失败时，命令退回手动
输入，不影响 Agent 主循环。

`/reasoning` 只更新 `SessionControl` 中的运行时推理强度，下一次构造 `ModelRequest`
时生效；`/thinking` 通过 `ThinkingDisplayControl` 更新终端展示策略，不改变消息历史。

### `cli`

交互终端在 CLI 边界使用 JLine，支持按 Unicode 码点移动光标、Home/End/Delete
和上下翻阅历史；历史文件位于工作区的 `.jcodeforge/history`。权限确认、模型菜单等
辅助输入不写入历史。标准输入不是终端或终端能力不可用时，`TerminalIO` 自动回退
到普通 UTF-8 行输入，因此管道和一次性模式不依赖终端控制序列。

JCodeForge 新工作区使用 `.jcodeforge` 保存历史、会话和运行副本。状态目录选择在
`JsonlSessionStore` 集中完成：若升级工作区尚无新目录的持久化数据，但旧 `.jcode`
中已有历史或会话，则继续使用旧目录，避免重命名时移动被运行中进程锁定的日志。

模型文本的展示也是 CLI 边界职责。`StreamingMarkdownRenderer` 只在空行等完整
块边界刷新增量，代码围栏内的空行不会触发刷新；响应结束时再冲刷剩余内容。
`TerminalMarkdownRenderer` 使用 CommonMark AST 和 GFM 表格/删除线扩展生成
JLine `AttributedString`，不会把模型文本转换为 HTML。真实终端按能力生成 ANSI，
非交互输出调用同一个渲染器但只取纯文本，因此重定向结果没有转义序列。模型提供的
控制字符在进入输出前被移除，避免回答注入终端控制序列。

### `tools`

工具是具名、带 JSON Schema 的能力单元。每个工具声明风险等级，权限系统在执行前统一裁决。

### `workspace`

所有本地路径都必须经过工作区解析器。编辑工具要求文件之前被读取，并检查读取后的内容指纹是否仍然一致，从而避免基于过期上下文覆盖用户改动。

### `permission`

策略层采用 deny/ask/allow 三态决策；交互层把 ask 细分为允许一次、当前进程允许该工具、
仅拒绝当前调用。拒绝结果会明确告诉模型只拒绝了这一次调用，因此模型可以选择其他方法。
权限不是提示词建议，而是模型无法绕过的确定性执行边界。

### `session`

会话采用 `.jcodeforge/sessions/<id>.jsonl` 追加事件流。`session_started` 记录版本、
工作区、provider 和初始模型，后续追加 `message`、`model_changed`、`cleared` 以及
`prompt_queued`、`prompt_queue_updated`、`prompt_queue_removed`、
`prompt_queue_reordered`、`prompt_queue_started` 等队列事件。所有内容块都有显式编解码，
不启用不安全的通用多态反序列化。

队列项独立于模型可见历史。`prompt_queue_started` 在一个事件中同时表达“移出队列”和
“追加 user 消息”，关闭 dequeue 与 history 写入之间的崩溃窗口。恢复含有待执行 Queue 的
会话时默认暂停，必须由用户显式恢复；当前回合取消或失败也会暂停剩余项。不同 Desktop
会话可使用 Java 21 虚拟线程并发，但每个 `BridgeSession` 内由单线程 executor 保证回合
和工具的确定性顺序。完整设计见
[Composer 2.0、Steer 与 Queue 后端实现说明](composer-steer-queue-backend.md)。

每个打开的记录持有排他文件锁并在追加后强制刷盘。加载器会验证 schema 版本、会话 ID、
工作区和消息结构；只允许修复最后一条未写完的 JSON。若日志终止于带工具调用的
assistant 消息，恢复器追加一组“执行结果未知”的失败结果，而不是重放可能有副作用的
工具。系统提示词、项目指令、权限和工具定义不写入日志，恢复时始终使用当前版本。

## 第一阶段取舍

- HTTP 调用仍为同步控制流，但响应体通过 SSE 增量读取并立即展示。
- Markdown 以完整块为粒度流式渲染；尚未实现可回写已输出行的全屏 TUI。
- 同一轮的多个工具调用按顺序执行，先保证确定性。
- 同一会话的 Prompt Queue 严格串行；尚未引入 worktree 前不并发执行写任务。
- 会话已经追加写入本地 JSONL；暂未实现跨工作区索引和自动压缩。
- 模型协议通过 CLI/环境变量选择，但同一会话只使用一个适配器。
- Shell 使用工作区作为当前目录，输出和执行时长均有上限。
- MCP、上下文压缩和子 Agent 放在后续阶段。

## 后续演进

1. 会话 fork、跨工作区索引和历史管理命令。
2. 分层上下文削减和模型摘要压缩。
3. 可中断 HTTP 流的 interrupt-and-steer，以及只读工具并行调度器。
4. 二进制附件内容块和多模态 Bridge 协议。
5. MCP 客户端和延迟工具加载。
6. 隔离上下文的子 Agent。
7. 操作系统级 Shell 沙箱与可配置策略。
