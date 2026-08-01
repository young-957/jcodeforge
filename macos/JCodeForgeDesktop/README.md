# JCodeForge Desktop (macOS, SwiftUI)

Native macOS front-end for the JCodeForge Java 21 agent core. SwiftUI talks to
the agent through an NDJSON Bridge over the Java process's stdin/stdout — no JNI,
no local HTTP port, no CLI text parsing. See `docs/macos-desktop-design.md` for
the full design.

## Layout

```
macos/JCodeForgeDesktop/
├── Package.swift                 # SwiftPM workspace (macOS 14+, Swift 6)
├── Sources/
│   ├── BridgeClient/             # reusable library: NDJSON codec, BridgeRuntime,
│   │                             # coalescer, BridgeClient façade, RuntimeCoordinator
│   ├── ConversationCore/         # stable Markdown segments + mutable live tail
│   └── JCodeForgeDesktop/        # the app: shell, features, models, persistence
├── Sources/BridgeSmokeCheck/     # runnable verification harness (see Testing)
└── Tests/                        # Bridge and Markdown Swift Testing suites
```

The Java Bridge Host lives in the main Maven project at
`src/main/java/dev/jcodeforge/bridge/` and reuses the existing agent core. Its
desktop-specific orchestration adds cancellation, safe-boundary Steer and a
durable per-session Prompt Queue without moving provider or tool logic into Swift.

## Build

Java side (requires Java 21; the system default may be older):

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@21 mvn -q -DskipTests package
# → target/jcodeforge-0.1.0-SNAPSHOT-all.jar
```

Swift side (Command Line Tools are sufficient — no Xcode required):

```bash
cd macos/JCodeForgeDesktop
swift build
```

## Run

```bash
swift run JCodeForgeDesktop
```

On first launch open **Settings → Providers**, add a provider (API keys are
stored in Keychain), then **Open Folder** to add a project workspace. The app
launches `java -cp <bridge-jar> dev.jcodeforge.bridge.BridgeHost` and exchanges
NDJSON over its stdin/stdout. If Java 21 or the JAR can't be found, set the
paths in **Settings → Runtime**.

## Testing

`swift test` requires full Xcode (XCTest/Testing discovery). On a Command-Line-
Tools-only machine, run the executable smoke check instead — it exercises the
codec, typed accessors, runtime resolution, and a live round trip against the
real Java BridgeHost:

```bash
swift run BridgeSmokeCheck
```

The Java Bridge protocol is contract-tested in
`src/test/java/dev/jcodeforge/bridge/BridgeHostContractTest.java`, which drives
the host in-process with a stub model through `initialize → session.create →
prompt.submit → stream.text.delta → permission.requested → respond →
tool.completed → assistant.message.completed`.

## Status (Phase 1)

Working and wired to the Bridge: three-column shell, project add + security-
scoped bookmarks, session list/create/resume (CLI-compatible JSONL), streaming
Markdown with stable regions/live tail, bounded presentation snapshots, user-
respecting auto-scroll, windowed history, thinking disclosure, tool cards,
inline permission approval, model /
reasoning / thinking / permission-mode controls, unified Diff, tool-output
console, read-only file browser, Composer 2.0 with Steer/Queue, editable and
recoverable queued prompts, `@` workspace-file completion, `/` command discovery,
Keychain-backed provider settings, runtime diagnostics, menus + shortcuts,
light/dark.

Workspace files and session summaries are indexed by the Java Bridge through
`project.files.list` and `session.list`. Directory scans are bounded and time
limited so a blocked macOS File Provider cannot freeze the rest of the app;
re-opening the same project refreshes its security-scoped bookmark in place.

For the backend execution model and recommended code-reading order, see
`docs/composer-steer-queue-backend.md` at the repository root.

Deferred to Phase 2 (per design): git worktree isolation, parallel sessions,
side-by-side diff + line comments, PTY terminal, real file editor, PR creation.
