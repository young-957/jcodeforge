import Foundation

/// Supported UI languages. The English string literal is used as the lookup key,
/// so the table only needs to carry Chinese translations; English falls back to
/// the key itself. Switching `AppSettings.language` re-renders every view that
/// reads it through `AppState.tr(_:)`.
enum Language: String, CaseIterable, Codable, Identifiable, Sendable {
    case zh
    case en

    var id: String { rawValue }
    var label: String { self == .zh ? "中文" : "English" }
}

/// Bilingual string table. Keys are the English literals used in views.
enum L10n {
    static let zh: [String: String] = [
        // Toolbar / common buttons
        "New session": "新建会话",
        "New Session": "新建会话",
        "Stop": "停止",
        "Send": "发送",
        "Model": "模型",
        "Reasoning": "推理",
        "Permission": "权限",
        "Inspector": "检查器",
        "Settings": "设置",
        "Open Folder": "打开文件夹",
        "Open Project…": "打开项目…",
        "OK": "好",
        "Retry": "重试",
        "Clear": "清空",
        "Copy": "复制",
        "Session not connected": "会话未连接",
        "Rename": "重命名",
        "New name": "新名称",
        "Pin": "置顶",
        "Unpin": "取消置顶",
        "Archive": "归档",
        "Unarchive": "取消归档",
        "Archived": "已归档",
        "Delete": "删除",
        "Delete session": "删除会话",
        "Delete failed": "删除失败",
        "Dismiss": "忽略",
        "Delete this session? The transcript file will be removed.": "删除此会话？将移除会话记录文件。",
        "Cancel": "取消",

        // Session states
        "Running": "运行中",
        "Waiting approval": "等待审批",
        "Completed": "已完成",
        "Needs attention": "需要关注",
        "Cancelled": "已取消",
        "Idle": "空闲",

        // Sidebar
        "Reveal workspace": "在工作区中显示",
        "Remove from sidebar": "从侧边栏移除",
        "Reveal transcript in Finder": "在 Finder 中显示会话记录",
        "Copy session ID": "复制会话 ID",
        "approval": "待审批",
        "History index unavailable": "历史索引暂不可用",

        // Conversation
        "Ask JCodeForge": "向 JCodeForge 提问",
        "Describe a task, then approve tool calls as they arrive.": "描述一个任务，工具调用到来时审批即可。",
        "Thinking": "思考",
        "You": "你",
        "Load earlier": "加载更早记录",
        "Jump to latest": "回到最新位置",
        "Reference workspace files": "引用工作区文件",
        "Reference": "引用",
        "Delivery": "发送方式",
        "Steer": "插话",
        "Queue": "排队",
        "Steer changes the current run; Queue starts after it.": "插话会修正当前任务；排队会在当前轮完成后启动。",
        "Workspace file": "工作区文件",
        "Workspace index unavailable": "工作区索引暂不可用",
        "Only files inside the current workspace can be referenced.": "只能引用当前工作区内的文件。",
        "Queued prompts": "已排队消息",
        "Steering updates": "待应用的插话",
        "Resume queue": "继续队列",
        "Correct the current run": "修正当前任务",
        "Run after the current turn": "在当前轮完成后执行",
        "Stop the current run": "停止当前任务",
        "Retry an interrupted turn": "重试中断的任务",
        "Clear conversation and queue": "清空对话和队列",
        "Show composer commands": "显示输入框命令",

        // Tool card
        "Arguments": "参数",
        "Output": "输出",
        "Copy output": "复制输出",
        "Reply to selection": "回复所选内容",
        "Copy table": "复制表格",
        "Copy arguments": "复制参数",
        "%@ completed": "%@ 已完成",

        // Permission card
        "%@ permission required": "%@ 需要权限",
        "Allow once": "仅本次允许",
        "Always allow this tool": "本会话持续允许",
        "Deny once": "本次拒绝",

        // Inspector tabs
        "Changes": "变更",
        "Files": "文件",
        "Console": "控制台",
        "Activity": "活动",
        "%d changed": "%d 个文件变更",
        "Refresh diff": "刷新 diff",
        "Not a git repository": "不是 Git 仓库",
        "No changes loaded": "未加载变更",
        "Refresh to see the working-tree diff.": "刷新以查看工作区 diff。",
        "No textual changes.": "没有文本变更。",
        "No project": "无项目",
        "Select a project to browse files.": "选择项目以浏览文件。",
        "No session": "无会话",
        "Select a session to see tool output.": "选择会话以查看工具输出。",
        "Select a session to inspect activity.": "选择会话以查看活动。",
        "No tool output yet.": "暂无工具输出。",
        "State": "状态",
        "Usage": "用量",
        "Items": "条目",
        "shown": "显示",
        "hidden": "隐藏",

        // Empty states
        "Open a project to start building": "打开项目开始构建",
        "Use \u{201C}Open Folder\u{201D} to add a project workspace.": "用\u{201C}打开文件夹\u{201D}添加项目工作区。",
        "Select a session or create a new one in the sidebar.": "在侧边栏选择或新建会话。",

        // Settings tabs
        "Providers": "提供商",
        "Defaults": "默认值",
        "Runtime": "运行时",
        "Appearance": "外观",
        "Security": "安全",

        // Providers pane
        "Configured providers": "已配置的提供商",
        "No providers yet. Add one below.": "还没有提供商，在下方添加。",
        "Default": "默认",
        "Test": "测试",
        "Add provider": "添加提供商",
        "Display name": "显示名称",
        "Protocol": "协议",
        "Anthropic-compatible": "Anthropic 兼容",
        "OpenAI-compatible": "OpenAI 兼容",
        "DeepSeek API": "DeepSeek API",
        "Base URL": "基础 URL",
        "Auth mode": "认证方式",
        "Bearer (auth token)": "Bearer（auth token）",
        "x-api-key": "x-api-key",
        "Default model": "默认模型",
        "API key (stored in Keychain)": "API Key（存入 Keychain）",
        "Update provider API key": "更新提供商 API Key",
        "Provider": "提供商",
        "Select provider": "选择提供商",
        "Save API key": "保存 API Key",
        "Add": "添加",
        "Volcengine Ark preset": "火山引擎 Ark 预设",
        "Anthropic preset": "Anthropic 预设",
        "DeepSeek preset": "DeepSeek 预设",
        "Connected - %d model(s) listed.": "已连接 - 列出 %d 个模型。",
        "Failed: %@": "失败：%@",
        "Testing %@…": "正在测试 %@…",

        // Defaults pane
        "Default reasoning": "默认推理强度",
        "Show thinking by default": "默认显示思考",
        "Default permission mode": "默认权限模式",
        "Plan": "计划",
        "Accept edits": "接受编辑",
        "Bypass": "跳过",
        "Max turns: %d": "最大轮数：%d",
        "Max tokens: %d": "最大 token：%d",

        // Runtime pane
        "Java & Bridge": "Java 与 Bridge",
        "Java path (blank = auto)": "Java 路径（留空=自动）",
        "Bridge JAR path (blank = auto)": "Bridge JAR 路径（留空=自动）",
        "Restart bridge": "重启 Bridge",
        "Diagnostics": "诊断",
        "Run diagnostics": "运行诊断",
        "missing": "缺失",
        "not found": "未找到",
        "Logs": "日志",
        "Open Application Support": "打开 Application Support",

        // Appearance pane
        "Follow system": "跟随系统",
        "Light": "浅色",
        "Dark": "深色",
        "Font size": "字号",
        "Monospaced font": "等宽字体",
        "Language": "语言",

        // Security pane
        "Authorized project directories": "已授权的项目目录",
        "None": "无",
        "Data": "数据",
        "Reveal session logs in workspace": "在工作区中显示会话日志",
        "Bypass permission mode skips approval but keeps audit records in the session journal.":
            "Bypass 权限模式跳过审批，但仍在会话日志中保留审计记录。",

        // Menus
        "Terminal / Console": "终端 / 控制台",
        "Focus Sidebar": "聚焦侧边栏",
        "Focus Conversation": "聚焦对话",
        "Toggle Inspector": "切换检查器",
        "JCodeForge Help": "JCodeForge 帮助",
    ]

    static func tr(_ key: String, _ language: Language) -> String {
        language == .zh ? (zh[key] ?? key) : key
    }
}
