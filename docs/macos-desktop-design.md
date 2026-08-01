# JCodeForge Desktop for macOS 设计方案

## 1. 结论摘要

JCodeForge Desktop 定位为“原生 macOS Coding Agent 工作台”，而不是把终端输出塞进一个窗口。

推荐方案：

- 使用 SwiftUI 构建原生桌面界面，最低支持 macOS 14。
- 保留 Java 21 作为 Agent 核心，不在 Swift 中重写模型、工具、权限和会话逻辑。
- 新增稳定的 NDJSON Bridge 协议，SwiftUI 直接消费结构化事件，不解析 CLI 文本。
- 主界面采用可折叠三栏：项目与会话、对话工作区、上下文检查器。
- MVP 先完成单项目多会话、流式对话、权限审批、模型设置、会话恢复和改动预览。
- 第二阶段加入 Git worktree 隔离、并行 Agent、可交互终端、文件编辑器和 PR 状态。
- 第三阶段加入 Quick Entry、MCP、Skills、自动任务和应用预览。

产品暂用名为 **JCodeForge Desktop**。视觉和交互可以借鉴成熟产品的设计原则，但不复制 Codex、Claude Desktop 的品牌、图标、素材或具体界面。

## 2. 参考产品得到的设计启发

### 2.1 Codex

Codex Desktop 把产品定义成多个 Agent 的“指挥中心”：任务按项目和线程组织，可以并行运行，并通过 worktree 隔离不同 Agent 的代码改动。用户可以在会话内审查 diff、评论改动并跳转编辑器。

对 JCodeForge 的启发：

- 会话列表必须展示运行状态，而不只是聊天标题。
- 项目是一级对象，会话属于项目。
- 并行任务必须有 Git 隔离，不能让多个 Agent 直接修改同一工作区。
- Diff、审批和测试状态应该出现在会话上下文中，而不是藏在日志里。
- 桌面端应与 CLI 共用配置和会话记录。

### 2.2 Claude Desktop / Claude Code Desktop

Claude Code Desktop 使用侧边栏管理并行会话，并允许聊天、Diff、终端、文件编辑器和预览以面板形式组合。新会话在输入区附近选择环境、项目、模型和权限模式；运行中可以停止、追加纠正消息、审查行级 Diff，并监控 PR。

对 JCodeForge 的启发：

- Composer 不只是文本框，还承载模型、推理强度、权限模式和上下文附件。
- 工具调用应该渲染为结构化卡片，并支持折叠，而不是输出单行日志。
- 用户审批需要就地完成，选项必须清楚表达“仅本次”“本会话持续允许”“拒绝本次”。
- 右侧工作区应该可切换 Changes、Files、Terminal、Activity，而不是永久占用多个窗口。
- 快速入口适合 macOS，但应放到主工作流稳定之后。

### 2.3 macOS 原生体验

macOS 用户期待窗口可调整、侧边栏可隐藏、菜单命令完整、键盘操作高效，并支持多窗口和系统外观。主界面应使用系统材质、SF Symbols、原生 Toolbar 和 NavigationSplitView，避免照搬网页式固定布局。

## 3. 产品定位

### 3.1 目标用户

- 想用图形界面学习或使用 Coding Agent 的 Java 开发者。
- 不熟悉复杂 CLI 参数，但需要明确权限控制的用户。
- 同时管理多个项目、多个长任务的开发者。
- 希望保留本地工作区、会话审计和自定义模型入口的高级用户。

### 3.2 核心价值

1. **看得懂**：模型正在想什么、调用什么工具、修改什么文件、为何等待用户。
2. **管得住**：文件、Shell、网络和外部能力在确定性权限边界内执行。
3. **接得上**：CLI 与 Desktop 使用同一 Java 核心、项目指令、会话和 Provider 配置。
4. **并得起来**：未来通过 worktree 和会话调度安全地运行多个任务。
5. **符合 Mac**：窗口、菜单、快捷键、通知、Keychain 和系统辅助功能都采用原生能力。

### 3.3 非目标

- 第一版不做完整 IDE，不替代 Xcode、IntelliJ IDEA 或 VS Code。
- 第一版不做任意桌面应用控制和屏幕操作。
- 第一版不做云同步和多人协作。
- 不通过解析 ANSI 终端输出驱动 UI。
- 不在 Swift 中复制一套 Agent 业务逻辑。

## 4. 信息架构

~~~text
JCodeForge Desktop
├── Projects
│   ├── Project A
│   │   ├── Sessions
│   │   ├── Instructions
│   │   └── Git / Workspace
│   └── Project B
├── Session Workspace
│   ├── Conversation
│   ├── Changes
│   ├── Files
│   ├── Terminal
│   └── Activity
├── Quick Entry（后续）
└── Settings
    ├── Providers
    ├── Models
    ├── Permissions
    ├── Runtime
    ├── Appearance
    └── Advanced
~~~

## 5. 功能设计

## 5.1 首次启动与项目接入

首次启动使用四步轻量向导：

1. **选择工作目录**
   - 使用系统 NSOpenPanel 选择目录。
   - 显示目录是否为 Git 仓库、当前分支和工作区是否干净。
   - 保存 security-scoped bookmark，后续启动恢复授权。
2. **连接模型**
   - 默认提供 Volcengine Ark Coding、Anthropic 和 OpenAI-compatible。
   - API Key 存入 macOS Keychain，不写入项目、命令行参数或普通配置文件。
   - Base URL、认证方式和模型可编辑。
3. **检测模型**
   - 自动拉取支持工具调用的模型。
   - 默认选择当前配置模型，允许手动输入 ID 作为降级方案。
4. **设置默认权限**
   - 推荐 Default。
   - 用一句话解释 Plan、Default、Accept Edits 和 Bypass。
   - Bypass 使用警示色和二次确认。

完成后创建第一个本地会话，用户无需理解 Java、Maven 或环境变量。

### 运行时检测

状态页展示：

- Java 21 Runtime：Bundled / System / Missing。
- Git 与 ripgrep 可用性。
- Provider 连通性和模型目录状态。
- 项目路径权限。
- 会话目录可写性。

开发版允许使用系统 JDK 21；正式分发版建议在应用包中携带经过裁剪和签名的 Java 21 Runtime。

## 5.2 项目与会话

### 项目

每个项目保存：

- 显示名称与工作区路径。
- 安全书签。
- 最近打开时间。
- 默认 Provider、模型、推理强度和权限模式。
- 项目指令状态。
- Git 仓库与默认分支信息。

项目支持添加、重命名、归档和从侧边栏移除；移除只删除 Desktop 元数据，不删除源码和 .jcodeforge 会话。

### 会话

会话状态：

- Idle：等待输入。
- Running：模型或工具正在运行。
- Waiting Approval：等待权限选择。
- Needs Attention：失败、冲突或需要用户回答。
- Completed：本轮完成。
- Cancelled：用户终止。

侧边栏每行展示：

- 会话标题。
- 状态图标。
- 当前分支或 worktree。
- 最近活动时间。
- 未读完成或审批徽标。

支持：

- 新建会话。
- 恢复现有 JSONL 会话。
- 重命名、置顶、归档。
- 复制会话 ID。
- 在 Finder 中显示会话记录。
- 后续支持 Fork 会话和跨项目搜索。

## 5.3 对话与流式输出

### 消息类型

- UserMessage：用户输入和附件。
- AssistantMessage：Markdown 回答。
- ThinkingDisclosure：可折叠的 thinking 摘要，默认收起或隐藏。
- ToolCallCard：工具请求、参数摘要和执行状态。
- ToolResultCard：输出摘要、耗时和错误。
- PermissionCard：需要用户决策的高优先级卡片。
- SystemNotice：模型切换、会话恢复、重试和上下文状态。
- ErrorCard：可恢复与不可恢复错误。

### 流式体验

- 文本增量平滑追加，不让列表每个 token 都重新布局。
- Markdown 以完整段落或语法块批量提交。
- 正在生成时显示 Stop 按钮。
- 用户可在运行中选择 Steer 或 Queue：Steer 在当前协议安全边界纠正本回合，Queue 在前序
  回合成功后开启新回合。
- Queue 可编辑、移动和删除；失败、取消或恢复历史会话后暂停，用户确认后继续。
- 失败后提供 Retry，不重复追加用户消息。
- 长工具输出默认显示头尾摘要，可展开、复制或保存。

### Markdown

支持：

- 标题、段落、列表、引用。
- 行内代码和代码块。
- 表格和删除线。
- 链接、图片附件说明。
- 可复制代码块和“在编辑器中打开”。

推荐使用 Apple swift-markdown 解析 AST，再以 SwiftUI 原生组件渲染。核心聊天区不依赖 WKWebView。

## 5.4 Composer 输入区

Composer 固定在会话底部，包含：

- 自适应高度多行输入。
- 添加文件、图片和上下文。
- @ 文件搜索。
- / 命令建议。
- 模型选择。
- 推理强度 Auto / Low / Medium / High。
- Thinking 显示开关。
- 权限模式选择。
- Send / Stop。

交互规则：

- Enter 发送，Shift+Enter 换行；在设置中可切换。
- 拖入文件自动变成附件 Chip。
- 输入 @ 后搜索当前项目文件。
- 输入 / 后展示 Steer、Queue、Stop、Retry、Clear、Help 等当前 Composer 命令。
- 运行中保持输入可用，并通过 Steer / Queue 分段选择器明确发送语义。
- 模型或权限切换立即作用于下一次模型请求，并在时间线加入轻量 SystemNotice。

## 5.5 工具与权限

### Tool 卡片

按风险使用不同图标，而不是大面积颜色：

- Read Only：文档或放大镜图标。
- Workspace Write：铅笔图标。
- Process Execution：终端图标。

卡片标题示例：

- Read README.md
- Search “ReasoningEffort”
- Edit AgentSession.java
- Run mvn test

卡片展开后显示：

- 工具名称与参数。
- 工作目录。
- 开始、结束和耗时。
- 输出或错误。
- 对文件的影响。

### Permission 卡片

PermissionCard 必须保持在当前会话可见区域，并在侧边栏显示等待徽标。

~~~text
┌──────────────────────────────────────────────────────┐
│  Terminal permission required                       │
│  mvn -q clean verify                                │
│  Working directory: …/jcodeforge                    │
│                                                      │
│  [Allow once] [Always allow this tool] [Deny once]  │
└──────────────────────────────────────────────────────┘
~~~

规则：

- Allow once：只批准当前调用。
- Always allow this tool：只在本次 App 运行或当前会话内生效，作用域必须写清。
- Deny once：只拒绝当前调用；模型可以尝试其他只读方法。
- 危险命令展示完整命令、路径和风险解释。
- Bypass 不隐藏审计记录。
- App 在后台等待审批时发送本地通知，点击通知回到对应会话。

## 5.6 Changes 与 Diff

Changes Inspector 显示：

- 变更文件树。
- 新增、删除行数。
- Untracked、Modified、Deleted 状态。
- 当前会话产生的变更与会话开始前已有变更的区分。

Diff Viewer：

- MVP 使用 unified diff。
- 支持按文件跳转、折叠未变化区、复制路径和在外部编辑器打开。
- 第二阶段支持 Side-by-side。
- 第三阶段支持行级评论，评论作为下一条纠正消息发送给 Agent。

关键安全原则：用户原有修改不能被标成 Agent 修改。会话开始时记录 Git 状态与文件指纹，Diff 层单独标识 pre-existing changes。

## 5.7 Files

第一版只做只读浏览：

- 项目文件树。
- 模糊搜索。
- 语法高亮预览。
- 跳转到 Finder 或外部编辑器。

第二阶段增加轻量编辑器，但不追求 IDE 级语言服务。所有保存仍经过 Java Workspace 和 ReadLedger，保证“先读后改”约束一致。

## 5.8 Terminal

第一版 Terminal 是 Tool Output Console：

- 显示 Agent 执行过的 Shell 命令和输出。
- 支持搜索、复制和清屏。
- 不接受任意交互输入。

第二阶段增加真正的 PTY Terminal：

- 独立于 Agent 工具调用。
- 明确区分“用户终端”和“Agent 命令”。
- 可通过 SwiftTerm 或自研 AppKit PTY View 集成。
- 用户终端操作不写入 Agent 历史，除非用户显式添加为上下文。

## 5.9 Git 与并行 Agent

MVP：

- 展示仓库、分支和脏状态。
- 会话默认直接使用选定工作区。
- 同一工作区同一时间只允许一个写会话，其他会话自动进入只读或提示创建 worktree。

第二阶段：

- 新会话默认创建 Git worktree。
- worktree 分支名称带日期，例如 codex/2026-07-31-task-name。
- 侧边栏展示分支和隔离状态。
- 支持 Apply to Local、Open in Editor、Create PR。
- 会话结束后先确认再清理 worktree。

## 5.10 设置

### Providers

- Provider 类型、名称、Base URL、认证模式。
- Keychain 中的 API Key 新增、替换和删除。
- Test Connection。
- 自动模型目录与缓存刷新。

### Defaults

- 默认模型。
- 推理强度。
- Thinking 展示。
- 权限模式。
- 最大回合、最大 token 和超时。

### Runtime

- Java Runtime 来源和版本。
- Shell 路径与 PATH 预览。
- Git、Maven、ripgrep 诊断。
- 打开日志目录。

### Appearance

- 跟随系统、浅色、深色。
- 字号和等宽字体。
- 侧边栏密度。
- Reduce Motion。

### Security

- 已授权项目目录。
- 会话级持续允许项。
- Keychain 状态。
- 清除会话、缓存和日志。
- Bypass 警示与禁用选项。

## 5.11 macOS 专属功能

P0：

- Menu Bar 完整命令。
- Dock 最近项目。
- 本地完成和审批通知。
- Quick Look / Finder / 外部编辑器跳转。
- 系统浅色、深色和强调色。

P1：

- Quick Entry 全局快捷键。
- 从 Quick Entry 选择最近项目并创建会话。
- Services / Share Extension 接收文件或选中文本。

P2：

- 截图和窗口附件。
- 语音输入。
- Menu Bar 轻量任务状态。

Quick Entry 和截图需要额外的辅助功能、屏幕录制或语音权限，必须按功能延迟申请，不在首次启动一次性索取。

## 6. UI 设计

## 6.1 主窗口

推荐默认尺寸 1280 × 820，最小尺寸 920 × 620。使用 NavigationSplitView 加可隐藏 Inspector。

~~~text
┌──────────────────────────────────────────────────────────────────────────────┐
│ ◀︎ ▶︎  JCodeForge   Project / Branch     Model · Medium   ◉ Default   ⓘ      │
├──────────────────┬───────────────────────────────────┬───────────────────────┤
│ Projects         │ Session: 修复权限交互             │ Changes  Files  Log   │
│  ▾ JCodeForge    │                                   │                       │
│    ● 修复权限…   │  你：修复权限菜单                 │  3 changed files      │
│    ◐ Java 21…    │                                   │  M Permission…java    │
│    ○ 架构分析    │  JCodeForge                       │  M TerminalIO.java    │
│                  │  我先查看当前权限实现…            │  A …Test.java         │
│ Archived         │                                   │                       │
│                  │  ▸ Read ConsolePermission…        │  Diff preview         │
│                  │  ▾ Edit TerminalIO.java           │                       │
│                  │    completed · 24 ms              │                       │
│                  │                                   │                       │
│                  │  ┌ Permission required ─────────┐  │                       │
│                  │  │ Run mvn test                │  │                       │
│                  │  │ Allow once  Always  Deny    │  │                       │
│                  │  └──────────────────────────────┘  │                       │
│ ＋ New session   ├───────────────────────────────────┤                       │
│                  │  Ask JCodeForge…                  │                       │
│                  │  ＋  @  /     Model  Mode   ➤     │                       │
└──────────────────┴───────────────────────────────────┴───────────────────────┘
~~~

### 三栏职责

- 左栏 230–300 pt：项目和会话导航。
- 中栏最小 480 pt：对话与审批主流程。
- 右栏 320–520 pt：Changes、Files、Terminal、Activity。
- Inspector 默认在宽窗口显示，窗口变窄时自动隐藏，可通过 Toolbar 或快捷键恢复。

## 6.2 Toolbar

Leading：

- Sidebar Toggle。
- 返回 / 前进会话历史。
- 项目名、分支和工作区状态。

Center：

- 当前会话标题。
- Running / Waiting Approval 状态。

Trailing：

- Model / Reasoning 快捷菜单。
- Permission Mode。
- Inspector Toggle。
- More。

所有 Toolbar 核心操作必须同时存在于 macOS Menu Bar，避免 Toolbar 隐藏后无法访问。

## 6.3 视觉语言

- 使用系统背景、quaternary fill 和 separator，不自定义整套重色背景。
- 主强调色使用用户系统 Accent Color。
- 成功、警告、危险颜色只用于图标、徽标和边线，不用于大块聊天气泡。
- 用户消息可使用弱强调填充；Assistant 消息保持内容式排版。
- 代码使用用户可选等宽字体，默认 SF Mono。
- 普通文本使用系统字体，默认 13–14 pt。
- 卡片圆角 8–10 pt，内边距 10–12 pt。

### 状态颜色

- Running：系统蓝 + 动画进度。
- Waiting Approval：系统橙。
- Completed：系统绿。
- Failed：系统红。
- Idle：secondary。

颜色不能成为唯一状态表达，必须同时提供图标和文字。

## 6.4 空状态

### 无项目

- 标题：Open a project to start building。
- 主按钮：Open Folder。
- 次按钮：Clone Repository（后续）。
- 最近项目列表。

### 项目无会话

- 显示项目名、分支和运行时状态。
- 中央大 Composer。
- 提供三个模板：Explain this project、Fix a bug、Plan a feature。

### 会话运行中

- Composer Send 变为 Stop。
- 侧边栏状态持续更新。
- 关闭窗口时任务仍可运行；退出 App 前提示仍在运行的任务。

## 6.5 快捷键

- Command+N：新会话。
- Command+Shift+O：打开项目。
- Command+1：聚焦侧边栏。
- Command+2：聚焦对话。
- Command+3：切换 Inspector。
- Command+Shift+D：Changes。
- Command+Option+T：Terminal。
- Command+Enter：发送或提交 Diff 评论。
- Command+.：停止当前运行。
- Command+K：命令面板。
- Command+,：设置。

快捷键支持菜单发现和 VoiceOver 描述。

## 6.6 Accessibility

- 全部图标有 Accessibility Label。
- 流式输出不按 token 触发 VoiceOver，只在语义块完成后通知。
- PermissionCard 获得高优先级焦点，但不强制抢走正在输入的文本焦点。
- 支持 Full Keyboard Access、Reduce Motion、Increase Contrast。
- Diff 的新增和删除同时用 + / -、文字和颜色表达。
- 点击区域不少于 28 × 28 pt，核心按钮建议 32 × 32 pt。

## 7. 技术架构

## 7.1 总体结构

~~~text
SwiftUI App
├── App Shell
│   ├── Project / Session Navigation
│   ├── Conversation Renderer
│   ├── Permission UI
│   ├── Diff / Files / Console
│   └── Settings / Keychain / Notifications
├── Desktop Domain
│   ├── ProjectStore
│   ├── SessionViewModel
│   ├── RuntimeCoordinator
│   └── GitPresentation
└── BridgeClient
    ⇅ NDJSON over stdin/stdout
Java 21 Bridge Host
├── AgentSession
├── ModelClient / ModelCatalog
├── ToolRegistry
├── PermissionPolicy
├── SessionJournal
└── Workspace / ReadLedger
~~~

### 核心决策

不使用 JNI，也不启动本地 HTTP 端口。Swift App 通过 Process 启动 Java Bridge Host，并用 stdin/stdout 传输 NDJSON：

- 比 JNI 更容易调试和版本化。
- 没有本地端口发现、鉴权和防火墙问题。
- Java 崩溃不会直接拖垮 SwiftUI 进程。
- 协议可以被集成测试和录制回放。
- CLI 与 Desktop 仍可共享同一套 Agent 核心。

## 7.2 Java Bridge

新增 app-neutral 的 Bridge 模块，不依赖 picocli 或 JLine。

### 命令

- initialize
- project.open / project.close
- session.create / session.list / session.resume / session.cancel
- prompt.submit / prompt.steer / prompt.enqueue
- prompt.queue.update / prompt.queue.remove / prompt.queue.move / prompt.queue.resume
- permission.respond
- model.list / model.select
- reasoning.set / thinking.set
- diff.snapshot
- runtime.diagnose
- project.files.list

### 事件

- session.state.changed
- stream.text.delta
- stream.thinking.delta
- assistant.message.completed
- tool.requested / started / output / completed
- permission.requested / resolved
- file.changed
- diff.changed
- usage.updated
- prompt.steer.applied / prompt.queue.changed / prompt.dequeued
- error

每条消息包含：

- protocolVersion
- requestId
- projectId
- sessionId
- sequence
- timestamp
- type
- payload

### 并发

Java 21 使用虚拟线程处理不同会话的阻塞模型请求和工具执行，但每个会话内部保持严格顺序：

- 一个 Workspace Bridge Host 管理多个 Session。
- Session 内模型回合串行。
- 只读工具未来可受控并行。
- 写工具和 Shell 保持确定性顺序。
- 同一非 worktree 工作区最多一个写会话。

## 7.3 Swift 模块

~~~text
JCodeForgeApp
├── App
├── Features
│   ├── Onboarding
│   ├── Projects
│   ├── Sessions
│   ├── Conversation
│   ├── Permissions
│   ├── Changes
│   ├── Files
│   ├── Console
│   └── Settings
├── Core
│   ├── Bridge
│   ├── Models
│   ├── Persistence
│   ├── Security
│   ├── Git
│   └── Diagnostics
└── DesignSystem
~~~

推荐：

- Swift 6 Concurrency。
- Observation 的 @Observable 管理界面状态。
- BridgeActor 负责进程、编码、序列和重连。
- MainActor ViewModel 只接收已归一化事件。
- SwiftData 仅保存 Desktop 项目索引、书签和 UI 偏好。
- .jcodeforge JSONL 仍是会话内容的权威来源，避免 Desktop 与 CLI 双写不同数据库。

## 7.4 会话兼容

- Java Bridge 通过 `session.list` 索引工作区内 `.jcodeforge/sessions` 和兼容的
  `.jcode/sessions`；SwiftUI 不直接递归扫描项目目录。
- 恢复时遵守现有文件锁。
- CLI 打开的会话显示为 In Use，Desktop 不强行接管。
- Desktop 新增的事件必须保持向后兼容；未知事件由旧 CLI 忽略。
- Provider、模型切换和 Clear 继续写入同一 SessionJournal。

## 7.5 密钥与配置

- API Key 仅存 Keychain。
- Swift 启动 Java 后通过初始化消息把凭证写入进程 stdin，不放进命令行参数。
- Bridge 不把初始化凭证写入日志、事件或会话。
- Base URL、模型名等非秘密配置保存在 Application Support。
- Debug 导出前统一脱敏。

## 7.6 文件权限与分发

推荐先发布 Developer ID 签名和 notarized 的站外版本，不以 Mac App Store 为第一目标。Coding Agent 需要启动 Java、Git、Shell 和项目工具，App Sandbox 会显著限制这些能力。

即使不启用 App Sandbox，仍然：

- 只允许访问用户显式添加的项目。
- 所有路径经过 Java Workspace 边界验证。
- 保存 security-scoped bookmark，为未来沙箱化做准备。
- 启动 Java 子进程前激活所有已保存 bookmark；用户重新选择同一路径时刷新 bookmark，
  不重复添加项目。
- File Provider 目录索引使用有界线程和 5 秒超时，失败时保留上次快照并提供重试。
- 使用 Hardened Runtime、签名 Java Runtime 和 Bridge JAR。
- 校验内置 Runtime 与 JAR 的版本和摘要。

## 7.7 崩溃与恢复

- Swift App 崩溃：Java Bridge 收到 pipe EOF 后停止接受新任务，完成或中止策略可配置。
- Java Bridge 崩溃：会话显示 Needs Attention，提供 Restart Runtime 和 Resume。
- 工具执行中崩溃：沿用现有“结果未知且失败，不自动重放”语义。
- App 重启：从 JSONL 和 Desktop 项目索引恢复。
- 运行中的会话写入 heartbeat，过期后标记 Interrupted。

## 8. 分阶段实施

## Phase 0：Bridge 基础

- 把 AgentEventListener 扩展为稳定事件模型。
- 新增 NDJSON Bridge Host。
- 新增协议版本、序列和错误模型。
- Java 协议契约测试。
- Swift BridgeClient 原型和事件回放测试。

验收：Swift 测试窗口可以启动 Java，发送 prompt，流式显示文本，并完成一次 permission round trip。

## Phase 1：可用 MVP

- SwiftUI App Shell 与三栏布局。
- 项目添加和安全书签。
- Keychain Provider 配置。
- 模型自动发现与选择。
- 新建、恢复、清空、重试会话。
- 流式 Markdown、Thinking 展示。
- Tool 和 Permission 卡片。
- Changes unified diff。
- Runtime Diagnostics。
- 系统菜单、快捷键、通知和深浅色。
- Composer 2.0：Steer、持久 Queue、`@` 工作区文件引用与 `/` 命令发现。

验收：普通用户不打开终端即可完成“打开项目—提出任务—审批工具—查看改动—恢复会话”的完整流程。

## Phase 2：开发工作台

- Git worktree 自动隔离。
- 多会话并行。
- Files 浏览器与只读编辑器。
- PTY Terminal。
- Side-by-side Diff 与行级反馈。
- 在 IntelliJ IDEA、VS Code、Finder 中打开。
- Commit、Push、PR 创建和状态。

验收：两个会话可在同一仓库并行修改而不互相污染，并能分别审查和发布。

## Phase 3：Agent 平台

- MCP 与图形化连接器管理。
- Skills 管理。
- Quick Entry。
- Scheduled Tasks。
- App Preview。
- 子 Agent 和任务树。
- 会话 Fork、搜索和上下文压缩。

## 9. MVP 优先级

| 优先级 | 功能 |
|---|---|
| P0 | 项目、会话、流式聊天、权限审批、模型选择、Reasoning、Thinking、会话恢复 |
| P0 | Keychain、目录访问、Java Runtime 诊断、错误恢复 |
| P0 | Tool 卡片、统一 Diff、Stop、Retry |
| P1 | 多会话状态、通知、文件浏览、外部编辑器跳转 |
| P1 | worktree、并行运行、PTY、PR 状态 |
| P2 | Quick Entry、截图、语音、MCP、Skills、自动任务、预览 |

## 10. 关键验收指标

- 首次启动到发送第一条消息不超过 3 分钟。
- 常规启动无需用户配置环境变量。
- 流式文本首屏更新延迟不超过 150 ms。
- 10 万字符会话滚动保持流畅。
- 权限请求在主窗口和侧边栏都有明确状态。
- API Key 不出现在日志、会话、命令行或崩溃报告。
- CLI 创建的会话可以在 Desktop 恢复，反向亦然。
- Java Bridge 异常退出后不会自动重放有副作用的工具。
- VoiceOver 可以完成项目选择、发送消息和权限审批。

## 11. 建议先做的技术验证

在正式铺 UI 前先做一个两周 Spike：

1. Swift Process + Pipe 与 Java NDJSON 双向流式通信。
2. 取消请求和权限等待期间的状态机。
3. 10 万字符增量 Markdown 的渲染性能。
4. Keychain 到 Java stdin 的安全凭证传递。
5. security-scoped bookmark 与子进程访问项目目录。
6. Java 21 Runtime 随 .app 打包、签名和 notarization。

这六项决定了后续架构是否稳固，优先级高于先画大量页面或实现完整文件编辑器。

## 12. 公开参考资料

- [OpenAI：Introducing the Codex app](https://openai.com/index/introducing-the-codex-app/)
- [Anthropic：Claude Code Desktop quickstart](https://code.claude.com/docs/en/desktop-quickstart)
- [Anthropic：Claude Code Desktop reference](https://code.claude.com/docs/en/desktop)
- [Anthropic：Quick Entry on macOS](https://support.claude.com/en/articles/12626668-use-quick-entry-with-claude-desktop-on-mac)
- [Apple Human Interface Guidelines：Designing for macOS](https://developer.apple.com/design/human-interface-guidelines/designing-for-macos/)
- [Apple Human Interface Guidelines：Sidebars](https://developer.apple.com/design/human-interface-guidelines/sidebars)
- [Apple：NavigationSplitView](https://developer.apple.com/documentation/swiftui/navigationsplitview)
- [Apple：Keychain Services](https://developer.apple.com/documentation/security/keychain-services)
- [Apple：Accessing files from the macOS App Sandbox](https://developer.apple.com/documentation/security/accessing-files-from-the-macos-app-sandbox)
