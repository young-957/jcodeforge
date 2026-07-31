# 公开资料研究记录

本项目采用 clean-room 实现。这里记录设计信息的来源、证据强度和采用方式。

## 来源分层

### 一级：官方契约

- [Claude Code 官方仓库](https://github.com/anthropics/claude-code)
- [Claude Code 官方文档](https://code.claude.com/docs/en/overview)
- [Anthropic Tool Use 文档](https://platform.claude.com/docs/en/agents-and-tools/tool-use/how-tool-use-works)
- [Anthropic Messages API](https://platform.claude.com/docs/en/api/messages/create)
- [Anthropic Messages 流式事件](https://platform.claude.com/docs/en/build-with-claude/streaming)
- [OpenAI Chat Completions 流式辅助接口](https://github.com/openai/openai-python/blob/main/helpers.md#streaming-helpers)
- [Java 17 `HttpResponse.BodyHandlers`](https://docs.oracle.com/en/java/javase/17/docs/api/java.net.http/java/net/http/HttpResponse.BodyHandlers.html)
- [CommonMark 规范](https://spec.commonmark.org/)
- [commonmark-java](https://github.com/commonmark/commonmark-java)
- [JLine AttributedString API](https://jline.org/docs/api/overview/)
- [火山方舟 Coding Plan Chat API 文档](https://www.volcengine.com/docs/82379/1494384?lang=zh)

官方资料用于确认公开功能、API 消息结构和工具调用契约。

方舟 Coding Plan 的公开接入材料进一步确认：

- Anthropic 兼容入口是 `https://ark.cn-beijing.volces.com/api/coding`，
  使用 `ANTHROPIC_AUTH_TOKEN`。
- OpenAI 兼容入口是
  `https://ark.cn-beijing.volces.com/api/coding/v3`。
- Coding Plan 支持 `ark-code-latest`，由控制台配置决定实际路由模型。

参考：[Coding Plan 接入示例](https://www.volcengine.com/article/37512)、
[API 网关与鉴权说明](https://www.volcengine.com/article/37839)、
[Coding Plan 模型接入指南](https://developer.volcengine.com/articles/7615528054736945158)。

### 模型目录行为验证

2026-07-31 使用项目已配置的 Coding Plan 凭证进行只读验证：

- Anthropic 入口的 `/api/coding/v1/models` 与 OpenAI-compatible 入口的
  `/api/coding/v3/models` 均返回 OpenAI 风格的 `data` 数组。
- 方舟条目包含状态、任务类型、工具调用能力和上下文窗口等扩展元数据。
- 目录中的可调用名称可能与历史配置别名不同，例如版本号分隔符可能由点号变为连字符；
  使用目录返回的 `name` 完成了最小 Anthropic Messages 请求。
- 带 `stream: true` 的 Anthropic Messages 请求通过 Coding Plan 网关返回 SSE，
  JCodeForge 的增量读取、结束标记校验和终端展示完成了真实请求验证。

这个接口是网关模型目录，不等同于需要控制面登录的精确套餐权益清单。因此 JCodeForge
把它用于候选模型发现和能力过滤，但不预先声称每个候选项都属于当前套餐；实际权限
仍以网关调用结果为准。

### 二级：运行时行为研究

- [Yuyz0112/claude-code-reverse](https://github.com/Yuyz0112/claude-code-reverse)

该项目主要通过运行时 API 交互观察 Agent 循环、上下文压缩、Todo 和子 Agent 行为。JCodeForge 只采用可独立验证的行为模式，不复制其中记录的提示词文本。

### 三级：社区架构分析

- [VILA-Lab/Dive-into-Claude-Code](https://github.com/VILA-Lab/Dive-into-Claude-Code)
- [ShareAI-Lab 相关分析归档](https://github.com/DanielElite/analysis_claude_code-by-shareAI-lab)

这些资料有助于形成研究假设，但其版本、统计数字和函数命名不能视为官方事实。关键结论必须通过官方文档、多个独立来源或我们自己的行为测试确认。

### 四级：独立开源实现

- [shareAI-lab/learn-claude-code](https://github.com/shareAI-lab/learn-claude-code)
- [shareAI-lab/Kode-Agent](https://github.com/shareAI-lab/Kode-Agent)
- [openai/codex](https://github.com/openai/codex)
- [google-gemini/gemini-cli](https://github.com/google-gemini/gemini-cli)

这些项目用于比较不同实现选择，例如工具注册、权限、会话存储和终端交互。

## 已采用的设计结论

| 结论 | 证据 | JCodeForge 实现 |
|---|---|---|
| Agent 核心是围绕 `tool_use` 的循环 | Anthropic 官方 Tool Use 文档；多个开源 Agent | `AgentSession` |
| 模型决定调用何种工具，Harness 决定能否执行 | 官方 Tool Use 契约 | `ToolRegistry` + `PermissionPolicy` |
| 厂商协议应隔离在 Agent 循环之外 | Anthropic 与 OpenAI 公共 API 契约 | 两个 `ModelClient` 适配器 |
| 模型发现也应与 CLI 解耦 | 标准 `/models` 契约；方舟网关行为测试 | `ModelCatalog` + 5 分钟缓存 |
| 会话记录应追加写且能独立重放 | 多个开源 Agent；通用事件日志设计 | `SessionJournal` + JSONL event store |
| 推理块不能当作普通回答展示，工具回合中又必须保留 | Anthropic 内容块契约；方舟兼容接口行为测试 | `ThinkingBlock` / `RedactedThinkingBlock` |
| 推理强度应是请求级、Provider 中立的设置 | Anthropic `output_config.effort`；OpenAI `reasoning_effort`；方舟 Coding 网关实测 | `ReasoningEffort` + `/reasoning` |
| 流式工具调用必须先累积参数片段再解析完整 JSON | Anthropic 流式事件契约；OpenAI 官方流式辅助实现 | `ModelClient.stream` + 两个 provider accumulator |
| 已展示部分输出后不应静默自动重放 | 通用流式交互一致性；故障注入测试 | `RetryingModelClient` + `/retry` |
| Markdown 应先形成语法树，再映射到具体展示介质 | CommonMark 规范；commonmark-java 与 JLine 官方 API | `StreamingMarkdownRenderer` + `TerminalMarkdownRenderer` |
| 文件编辑必须防止覆盖过期状态 | 社区行为研究；通用并发安全原则 | `ReadLedger` |
| 只读操作和有副作用操作需要不同权限 | 官方 Claude Code 权限文档；多个开源实现 | `ToolRisk` 与四种权限模式 |
| 子 Agent 的重要价值之一是上下文隔离 | 多个社区分析与开源实现 | 后续里程碑 |
| 上下文压缩应是渐进式退化而非简单截断 | 社区分析；通用上下文工程 | 后续里程碑 |

## 明确不采用

- 反混淆文件中的原始函数体、变量命名和代码布局。
- 社区导出的 Claude Code 内部系统提示词全文。
- 未经验证的性能数字或精确内部阈值。
- Anthropic 商标、产品名称或造成官方关联印象的界面。
