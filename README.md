# JCodeForge

JCodeForge 是一个用 Java 从零实现的终端 coding-agent。项目目标是通过原创实现学习 Claude Code 等生产级 Agent Harness 的优秀设计，而不是复制其名称、源码或内部提示词。

当前版本是可运行的 MVP，重点包括：

- 单一、可测试的 Agent 工具调用循环
- 与模型厂商解耦的消息和模型接口
- 自动模型目录、能力过滤、缓存与交互式模型切换
- Anthropic、OpenAI-compatible 与 DeepSeek 的文本、thinking 和工具调用流式响应
- thinking 摘要的可切换展示，以及 `auto/low/medium/high` 推理强度
- CommonMark/GFM 回答解析与终端 ANSI 渲染，非交互输出自动回退为干净文本
- 瞬时网络错误自动重试，以及不会重复追加输入的 `/retry`
- 追加式 JSONL 会话记录与崩溃安全恢复
- macOS Composer 2.0：运行中 Steer、持久 Queue、队列编辑与恢复
- 工作区 `@` 文件补全、拖放引用和 `/` 命令发现
- Anthropic Messages API 与 OpenAI-compatible Chat Completions 适配器
- Anthropic `thinking` / `redacted_thinking` 内容块的透明保留与回传
- `read_file`、`glob`、`grep`、`edit_file`、`write_file`、`bash` 基础工具
- 工作区路径隔离
- “先读取、后编辑”以及文件变更检测
- `plan`、`default`、`accept_edits`、`bypass` 权限模式
- 支持 Unicode、光标编辑和历史记录的交互模式，以及一次性 `--print` 模式

## 环境

- Java 21+
- Maven 3.9+
- ripgrep（供 `grep` 工具使用）
- 可用的模型 API 凭证

## 构建

```bash
mvn verify
```

构建可执行 fat jar：

```bash
mvn package
java -jar target/jcodeforge-0.1.0-SNAPSHOT-all.jar --help
```

## 使用方舟 Coding Plan

当前建议使用 Anthropic 兼容协议。方舟公开的 Anthropic Base URL 是
`https://ark.cn-beijing.volces.com/api/coding`，JCodeForge 会在其后拼接
`/v1/messages`，并通过 Bearer Token 鉴权。

直接启动：

```bash
./jforge
```

首次运行只需按提示输入一次新的 API Key，输入内容不会显示。启动器会：

1. 自动采用方舟 Anthropic 地址和 `doubao-seed-2.1-turbo`。
2. 把本地密钥保存到权限为 `600`、被 Git 忽略的 `.env`。
3. 源码变化时自动构建最新的可执行 JAR。
4. 从 `.jcodeforge/runtime` 中的不可变临时 JAR 启动，避免运行期间重新构建
   `target` 导致类加载失败。
5. 启动交互式 JCodeForge，并在退出时删除本次运行副本。

以后始终只需执行 `./jforge`。所有 CLI 参数也可以直接透传，例如：

```bash
./jforge --permission-mode plan --print "解释这个项目的结构"
```

每次启动默认创建一个新会话。接着最近一次会话只需：

```bash
./jforge --continue
```

也可以通过 `/session` 看到会话 ID，再恢复指定会话：

```bash
./jforge --resume 20260731-150000-a1b2c3d4
```

消息、工具调用、工具结果、模型切换和 `/clear` 都会立即追加到
`.jcodeforge/sessions/<session-id>.jsonl`。记录文件被 Git 忽略，并在 POSIX
文件系统上限制为当前用户可读写。

### 手动配置（可选）

如果不使用一键启动器，也可以配置环境变量：

```bash
export ANTHROPIC_BASE_URL="https://ark.cn-beijing.volces.com/api/coding"
export ANTHROPIC_AUTH_TOKEN="your-coding-plan-api-key"
export JFORGE_MODEL="doubao-seed-2.1-turbo"
export JFORGE_REASONING_EFFORT="auto"
export JFORGE_SHOW_THINKING="false"

java -jar target/jcodeforge-0.1.0-SNAPSHOT-all.jar
```

密钥不要写入源码、命令行参数或 Git 仓库。

一次性执行：

```bash
./jforge --permission-mode plan --print "解释这个项目的结构"
```

项目仍附带不含真实密钥的 [`.env.example`](.env.example)，可用于了解配置项。
`./jforge` 会自动加载 `.env`，不需要再执行 `export` 或 `source`。

从旧版 JCode 升级时不需要重写本地密钥：JCodeForge 优先读取新的 `JFORGE_*`
变量，同时兼容旧的 `JCODE_*` 变量。新工作区把历史和会话写入 `.jcodeforge/`；
如果现有工作区只有 `.jcode/` 持久化数据，则继续安全复用该目录，不移动正在使用的
会话文件。

如果使用通用变量 `JFORGE_API_KEY`，方舟 `/api/coding` 地址会自动选择
Bearer 模式；也可以显式设置 `JFORGE_AUTH_MODE=bearer`。

## 其他模型入口

直连 Anthropic 时，默认发送 `x-api-key`：

```bash
export JFORGE_PROVIDER="anthropic"
export ANTHROPIC_API_KEY="your-anthropic-api-key"
export JFORGE_MODEL="your-model-id"
```

方舟同时提供 OpenAI-compatible 入口。它保留为可选适配器，便于学习和比较
两种工具调用协议：

```bash
export JFORGE_PROVIDER="openai"
export JFORGE_BASE_URL="https://ark.cn-beijing.volces.com/api/coding/v3"
export JFORGE_API_KEY="your-coding-plan-api-key"
export JFORGE_MODEL="doubao-seed-2.1-turbo"
```

DeepSeek 是一等 Provider，使用官方 OpenAI-compatible Chat Completions 入口。
截至 2026-08，当前模型为 `deepseek-v4-flash` 和 `deepseek-v4-pro`；已弃用的
`deepseek-chat`、`deepseek-reasoner` 不作为默认值：

```bash
export JFORGE_PROVIDER="deepseek"
export DEEPSEEK_API_KEY="your-deepseek-api-key"
export JFORGE_MODEL="deepseek-v4-flash"
```

默认 Base URL 为 `https://api.deepseek.com`。也可通过 `DEEPSEEK_BASE_URL` 或
通用的 `JFORGE_BASE_URL` 覆盖。显式选择推理强度时，JCodeForge 会按 DeepSeek
协议同时发送 `thinking.type=enabled` 与 `reasoning_effort`；`auto` 保留模型默认值。
思考模式下的工具调用会把 `reasoning_content` 与工具调用一起保存并回传。

交互命令：

- `/help`：显示所有已注册命令
- `/clear`：清空当前会话上下文
- `/model`：自动拉取可用模型，并通过编号选择
- `/model <model-id>`：直接切换当前会话使用的模型
- `/reasoning`：通过菜单选择 `auto`、`low`、`medium` 或 `high`
- `/reasoning <level>`：直接修改下一次请求的推理强度
- `/thinking on|off`：显示或隐藏 Provider 返回的 thinking 摘要
- `/retry`：重试失败或中断的上一轮，不重复写入用户消息
- `/session`：显示当前会话 ID、记录文件和消息数
- `/exit`：退出；`/quit` 是别名

交互输入支持左右方向键、Home、End、Delete，以及用上下方向键浏览本工作区的
历史命令。历史保存在 `.jcodeforge/history`，在 POSIX 文件系统上仅允许当前用户读写；
权限确认和 `/model` 的编号选择不会写入历史。通过管道或 `--print` 非交互运行时，
JCodeForge 会自动退回普通行输入，便于脚本调用。

模型回答默认通过 SSE 边生成边显示。Anthropic 的文本、thinking 签名和分段工具
JSON，以及 OpenAI-compatible 的文本、`reasoning_content` 和 function tool call
增量，都会先在协议适配器内组装成同一套内容块，再交给 Agent 循环。thinking 默认
隐藏；`/thinking on` 只改变显示，不删除历史中的 thinking 块。Provider 可能只返回
thinking 摘要，也可能在简单任务或不支持该能力的模型上完全不返回。

`/reasoning` 是请求级运行时设置：`auto` 不发送强度字段，保留当前模型默认行为；
`low`、`medium`、`high` 会分别映射为 Anthropic 的 `output_config.effort` 和
OpenAI-compatible 的 `reasoning_effort`。并非每个模型都支持每个档位，若 Provider
返回参数错误，可切回 `auto`。命令修改只在当前 JCodeForge 进程内有效；也可以用
`JFORGE_REASONING_EFFORT`、`JFORGE_SHOW_THINKING` 或启动参数
`--reasoning-effort`、`--show-thinking` 设置默认值。

回答中的 Markdown 不会作为 `#`、`**`、反引号和表格分隔线等源码直接打印。
JCodeForge 使用 CommonMark 加 GFM 表格/删除线扩展解析完整语法块，再由 JLine 转为
终端样式。当前支持标题、粗体、斜体、删除线、行内/围栏代码、列表、引用、链接、
图片说明、分隔线和表格；中文表格按终端显示宽度对齐，过宽单元格会截断。流式增量
会在段落空行等安全边界刷新，避免模型分片恰好切在 `**` 或代码围栏中间时破坏格式。
终端不支持 ANSI 或使用 `--print`/管道重定向时，只输出不含控制序列的干净文本。

EOF、连接重置、超时以及 HTTP 408、429、部分 5xx 等瞬时错误默认最多自动重试
两次，并采用带抖动的指数退避；401、403 和请求参数错误不会重试。若流已经显示了
部分文本或 thinking，JCodeForge 不会自动重放，以免终端出现重复内容。失败回合会保持为待处理状态，
输入 `/retry` 可以继续该回合，或用 `/clear` 丢弃它。

例如：

```text
jforge> /model
Current model: doubao-seed-2.1-turbo
Fetching available tool-capable models...
Available models:
  1) doubao-seed-2.1-turbo  [current] — Current configuration
  2) ark-code-latest — Ark console-managed latest model
  ...
  m) Enter a model ID manually
Select a model (press Enter to keep current): 2
Model switched: doubao-seed-2.1-turbo -> ark-code-latest
Conversation history was preserved.
```

模型目录由当前 provider 的 `/models` 接口加载，并缓存 5 分钟。JCodeForge 会过滤掉
已停用、非文本生成或不支持 function calling 的方舟模型。目录不可用或返回空列表时，
仍可手动输入模型 ID。方舟网关目录表示网关当前公布的候选模型；账号套餐是否有权调用，
最终仍由网关在请求时校验。

模型切换会保留当前对话历史，并在下一次模型请求时生效。它不会切换协议：
Anthropic、OpenAI-compatible 与 DeepSeek 之间的切换仍需重新启动并指定
`--provider`。
当前会话内的选择不会改写 `.env`，重新启动后仍使用 `JFORGE_MODEL` 的默认值。
但通过 `--continue` 或 `--resume` 恢复会话时，会继续使用该会话最后记录的模型；
显式传入 `--model` 可以覆盖它。

## 会话恢复语义

- 会话日志是追加式事件流，不保存 API Key，也不保存旧系统提示词；恢复时会重新加载
  当前项目指令、工具和权限策略。
- 同一个会话不能被两个 JCodeForge 进程同时打开，避免并发写坏记录。
- 如果进程在写最后一条 JSON 事件时退出，恢复会截掉不完整的尾行。
- 如果进程在有副作用的工具执行期间退出，恢复会把对应结果标记为“未知且失败”，
  不会自动重放工具。继续工作前应先检查实际文件或进程状态。
- `/clear` 通过追加清空事件清除后续模型上下文，不会删除审计记录。
- 会话可能包含用户消息、源码片段和工具输出；`.jcodeforge` 应当和密钥文件一样只保留在
  可信的本地工作区。

## 权限模式

| 模式 | 读取工具 | 文件编辑 | Shell |
|---|---:|---:|---:|
| `plan` | 自动允许 | 拒绝 | 拒绝 |
| `default` | 自动允许 | 每次询问 | 每次询问 |
| `accept_edits` | 自动允许 | 自动允许 | 每次询问 |
| `bypass` | 自动允许 | 自动允许 | 自动允许 |

交互式权限提示使用编号菜单：支持方向键和 Enter，也可以直接按 `1`—`3`。
“仅拒绝这次”只拒绝当前工具调用，模型仍可尝试其他方法。还可以只在当前进程内始终
允许某一种工具，该授权不会写入配置或会话文件。

`bypass` 只适合完全可信、可恢复的隔离环境。

## 设计资料

- [架构说明](docs/architecture.md)
- [Composer 2.0、Steer 与 Queue 后端实现说明](docs/composer-steer-queue-backend.md)
- [macOS Desktop 功能与 UI 设计](docs/macos-desktop-design.md)
- [对话渲染与流式展示方案](docs/messageShow.md)
- [公开资料研究记录](docs/research-notes.md)

## 项目原则

1. 只使用公开资料、公开接口与可观察行为。
2. 社区逆向结论必须与其他资料或行为测试交叉验证。
3. 不复制反混淆后的受限代码或 Claude Code 内部提示词。
4. Java 实现保持独立、可测试、可替换模型提供方。

## 密钥安全

- `.env`、`.env.*` 和本地覆盖文件默认被 Git 忽略。
- `.jcodeforge/` 中的会话记录和运行副本默认被 Git 忽略。
- 异常响应在输出前会移除当前凭证值。
- 如果密钥曾出现在聊天记录、终端历史或日志中，应在控制台轮换后再继续使用。
