package dev.jcodeforge.cli;

import dev.jcodeforge.agent.AgentConfig;
import dev.jcodeforge.agent.AgentRunResult;
import dev.jcodeforge.agent.AgentSession;
import dev.jcodeforge.agent.ProjectInstructionLoader;
import dev.jcodeforge.agent.SystemPromptFactory;
import dev.jcodeforge.cli.command.ClearCommand;
import dev.jcodeforge.cli.command.CommandContext;
import dev.jcodeforge.cli.command.CommandDisposition;
import dev.jcodeforge.cli.command.ExitCommand;
import dev.jcodeforge.cli.command.HelpCommand;
import dev.jcodeforge.cli.command.ModelCommand;
import dev.jcodeforge.cli.command.ReasoningCommand;
import dev.jcodeforge.cli.command.RetryCommand;
import dev.jcodeforge.cli.command.SessionCommand;
import dev.jcodeforge.cli.command.SlashCommandRegistry;
import dev.jcodeforge.cli.command.ThinkingCommand;
import dev.jcodeforge.model.CachingModelCatalog;
import dev.jcodeforge.model.ModelCatalog;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelException;
import dev.jcodeforge.model.RetryingModelClient;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.permission.ModePermissionPolicy;
import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.provider.ModelProvider;
import dev.jcodeforge.provider.anthropic.AnthropicConfig;
import dev.jcodeforge.provider.anthropic.AnthropicHttpModelClient;
import dev.jcodeforge.provider.openai.OpenAiCompatibleConfig;
import dev.jcodeforge.provider.openai.OpenAiCompatibleModelClient;
import dev.jcodeforge.session.JsonlSessionStore;
import dev.jcodeforge.session.SessionState;
import dev.jcodeforge.session.SessionStoreException;
import dev.jcodeforge.session.StoredSession;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolRegistry;
import dev.jcodeforge.tools.builtin.BashTool;
import dev.jcodeforge.tools.builtin.EditFileTool;
import dev.jcodeforge.tools.builtin.GlobTool;
import dev.jcodeforge.tools.builtin.GrepTool;
import dev.jcodeforge.tools.builtin.ReadFileTool;
import dev.jcodeforge.tools.builtin.WriteFileTool;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;

@Command(
        name = "jforge",
        description = "An educational Java coding-agent harness.",
        mixinStandardHelpOptions = true,
        version = "JCodeForge 0.1.0-SNAPSHOT"
)
public final class JCodeForgeCli implements Callable<Integer> {
    @Option(
            names = {"-m", "--model"},
            description = "Model ID. Defaults to JFORGE_MODEL (or legacy JCODE_MODEL)."
    )
    private String model;

    @Option(
            names = "--provider",
            description = "Model protocol: anthropic, openai, or deepseek. "
                    + "Defaults to JFORGE_PROVIDER (or legacy JCODE_PROVIDER).",
            converter = ModelProviderConverter.class
    )
    private ModelProvider provider;

    @Option(
            names = {"-C", "--workspace"},
            description = "Workspace directory.",
            defaultValue = "."
    )
    private Path workspacePath;

    @Option(
            names = "--permission-mode",
            description = "plan, default, accept_edits, or bypass.",
            converter = PermissionModeConverter.class,
            defaultValue = "default"
    )
    private PermissionMode permissionMode;

    @Option(
            names = "--max-turns",
            description = "Maximum model turns for one user request.",
            defaultValue = "30"
    )
    private int maxTurns;

    @Option(
            names = "--max-tokens",
            description = "Maximum output tokens per model request.",
            defaultValue = "8192"
    )
    private int maxTokens;

    @Option(
            names = "--reasoning-effort",
            description = "Reasoning effort: auto, low, medium, or high.",
            converter = ReasoningEffortConverter.class
    )
    private ReasoningEffort reasoningEffort;

    @Option(
            names = "--show-thinking",
            negatable = true,
            description = "Show provider-supplied thinking summaries."
    )
    private Boolean showThinking;

    @Option(
            names = {"-p", "--print"},
            description = "Run one non-interactive request and exit."
    )
    private String printPrompt;

    @Option(
            names = "--debug",
            description = "Print model turns and full tool results."
    )
    private boolean debug;

    @Option(
            names = {"-c", "--continue"},
            description = "Resume the most recently updated session in this workspace."
    )
    private boolean continueLatest;

    @Option(
            names = "--resume",
            paramLabel = "SESSION_ID",
            description = "Resume a specific session ID."
    )
    private String resumeSessionId;

    public static void main(String[] args) {
        int exitCode = new CommandLine(new JCodeForgeCli()).execute(args);
        System.exit(exitCode);
    }

    @Override
    public Integer call() {
        if (maxTurns <= 0 || maxTokens <= 0) {
            System.err.println("--max-turns and --max-tokens must be positive.");
            return 2;
        }
        if (continueLatest && resumeSessionId != null) {
            System.err.println("--continue and --resume cannot be used together.");
            return 2;
        }

        try {
            ReasoningEffort resolvedReasoningEffort = resolveReasoningEffort();
            boolean resolvedShowThinking = resolveShowThinking();
            Workspace workspace = new Workspace(workspacePath);
            JsonlSessionStore sessionStore = new JsonlSessionStore(workspace);
            boolean interactive = printPrompt == null;
            Path historyFile = sessionStore.stateDirectory().resolve("history");

            try (TerminalIO terminal = interactive
                    ? TerminalIO.system(historyFile)
                    : TerminalIO.basicSystem();
                 SessionLaunch launch = prepareSession(sessionStore);
                 ProcessRunner processRunner = new ProcessRunner();
                 ModelClient modelClient = createModelClient(launch.provider())) {
                String projectInstructions = new ProjectInstructionLoader().load(workspace);
                String systemPrompt = new SystemPromptFactory()
                        .create(workspace, permissionMode, projectInstructions);
                ToolRegistry tools = createTools();
                ToolContext toolContext = new ToolContext(
                        workspace,
                        new ReadLedger(),
                        processRunner,
                        Duration.ofSeconds(30)
                );
                PermissionPrompter prompter = interactive
                        ? new ConsolePermissionPrompter(terminal)
                        : PermissionPrompter.denyAll();
                SessionState sessionState = launch.storedSession().state();
                TerminalAgentEvents terminalEvents = new TerminalAgentEvents(
                        terminal,
                        debug,
                        resolvedShowThinking
                );
                AgentSession session = new AgentSession(
                        new AgentConfig(
                                launch.model(),
                                maxTokens,
                                maxTurns,
                                systemPrompt,
                                resolvedReasoningEffort
                        ),
                        modelClient,
                        tools,
                        toolContext,
                        new ModePermissionPolicy(permissionMode),
                        prompter,
                        terminalEvents,
                        sessionState.history(),
                        launch.storedSession().journal()
                );

                if (!interactive) {
                    AgentRunResult result = session.submit(printPrompt);
                    return result.stopReason() == StopReason.MAX_TURNS ? 1 : 0;
                }
                ModelCatalog modelCatalog = modelClient instanceof ModelCatalog catalog
                        ? new CachingModelCatalog(catalog, Duration.ofMinutes(5))
                        : ModelCatalog.empty();
                return runInteractive(
                        session,
                        terminal,
                        workspace,
                        launch.model(),
                        launch.provider(),
                        modelCatalog,
                        terminalEvents,
                        sessionState,
                        launch.storedSession().resumed()
                );
            }
        } catch (IllegalArgumentException
                 | IllegalStateException
                 | ModelException
                 | SessionStoreException e) {
            System.err.println("JCodeForge error: " + e.getMessage());
            return 1;
        }
    }

    private int runInteractive(
            AgentSession session,
            TerminalIO terminal,
            Workspace workspace,
            String resolvedModel,
            ModelProvider resolvedProvider,
            ModelCatalog modelCatalog,
            ThinkingDisplayControl thinkingDisplay,
            SessionState sessionState,
            boolean resumed
    ) {
        SlashCommandRegistry commands = createSlashCommands(sessionState, resumed);
        CommandContext commandContext = new CommandContext(
                session,
                terminal,
                modelCatalog,
                thinkingDisplay
        );
        terminal.println("JCodeForge 0.1.0 — Java coding-agent learning project");
        terminal.println("Workspace: " + workspace.root());
        terminal.println(
                "Model: " + resolvedModel + " | provider: " + resolvedProvider.cliValue()
                        + " | permissions: " + permissionMode.cliValue()
        );
        terminal.println(
                "Reasoning: " + session.reasoningEffort().apiValue()
                        + " | thinking: "
                        + (thinkingDisplay.thinkingVisible() ? "shown" : "hidden")
        );
        terminal.println(
                "Session: " + sessionState.id()
                        + (resumed ? " | resumed " + session.messageCount() + " messages" : "")
        );
        terminal.println("Type /help for commands.");
        if (session.hasPendingTurn()) {
            terminal.println(
                    "A failed or interrupted turn is pending. Type /retry to continue it "
                            + "or /clear to discard it."
            );
        }

        while (true) {
            String line = terminal.readLine("\njforge> ");
            if (line == null) {
                terminal.println("");
                return 0;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                if (trimmed.startsWith("/")) {
                    CommandDisposition disposition = commands.execute(trimmed, commandContext);
                    if (disposition == CommandDisposition.EXIT) {
                        return 0;
                    }
                } else {
                    session.submit(line);
                }
            } catch (ModelException e) {
                terminal.println("[error] " + e.getMessage());
                printPendingTurnHint(session, terminal);
            } catch (RuntimeException e) {
                terminal.println("[error] Unexpected failure: " + e.getMessage());
                printPendingTurnHint(session, terminal);
            }
        }
    }

    private static void printPendingTurnHint(AgentSession session, TerminalIO terminal) {
        if (session.hasPendingTurn()) {
            terminal.println(
                    "The turn is still pending. Type /retry to try again "
                            + "or /clear to discard it."
            );
        }
    }

    private static SlashCommandRegistry createSlashCommands(
            SessionState sessionState,
            boolean resumed
    ) {
        SlashCommandRegistry commands = new SlashCommandRegistry();
        return commands
                .register(new HelpCommand(commands))
                .register(new ClearCommand())
                .register(new ModelCommand())
                .register(new ReasoningCommand())
                .register(new ThinkingCommand())
                .register(new RetryCommand())
                .register(new SessionCommand(
                        sessionState.id(),
                        sessionState.transcript(),
                        resumed
                ))
                .register(new ExitCommand());
    }

    private static ToolRegistry createTools() {
        return new ToolRegistry()
                .register(new ReadFileTool())
                .register(new GlobTool())
                .register(new GrepTool())
                .register(new EditFileTool())
                .register(new WriteFileTool())
                .register(new BashTool());
    }

    private SessionLaunch prepareSession(JsonlSessionStore sessionStore) {
        if (continueLatest || resumeSessionId != null) {
            StoredSession storedSession = continueLatest
                    ? sessionStore.resumeLatest()
                    : sessionStore.resume(resumeSessionId);
            try {
                SessionState state = storedSession.state();
                ModelProvider resolvedProvider = resolveProvider(state.provider());
                if (!state.provider().equals(resolvedProvider.cliValue())) {
                    throw new IllegalArgumentException(
                            "Session " + state.id() + " uses provider " + state.provider()
                                    + ", but the current provider is "
                                    + resolvedProvider.cliValue()
                    );
                }
                String resolvedModel = model == null || model.isBlank()
                        ? state.model()
                        : model.trim();
                if (!resolvedModel.equals(state.model())) {
                    storedSession.journal().modelChanged(resolvedModel);
                }
                return new SessionLaunch(storedSession, resolvedProvider, resolvedModel);
            } catch (RuntimeException e) {
                storedSession.close();
                throw e;
            }
        }

        ModelProvider resolvedProvider = resolveProvider(null);
        String resolvedModel = firstNonBlank(
                model,
                System.getenv("JFORGE_MODEL"),
                System.getenv("JCODE_MODEL")
        );
        if (resolvedModel == null) {
            throw new IllegalArgumentException(
                    "Missing model. Pass --model or set JFORGE_MODEL."
            );
        }
        StoredSession storedSession = sessionStore.start(
                resolvedProvider.cliValue(),
                resolvedModel
        );
        return new SessionLaunch(storedSession, resolvedProvider, resolvedModel);
    }

    private ModelProvider resolveProvider(String resumedProvider) {
        if (provider != null) {
            return provider;
        }
        String configured = firstNonBlank(
                System.getenv("JFORGE_PROVIDER"),
                System.getenv("JCODE_PROVIDER")
        );
        if (configured != null && !configured.isBlank()) {
            return ModelProvider.parse(configured);
        }
        return resumedProvider == null
                ? ModelProvider.ANTHROPIC
                : ModelProvider.parse(resumedProvider);
    }

    private ReasoningEffort resolveReasoningEffort() {
        if (reasoningEffort != null) {
            return reasoningEffort;
        }
        String configured = firstNonBlank(
                System.getenv("JFORGE_REASONING_EFFORT"),
                System.getenv("JCODE_REASONING_EFFORT")
        );
        return configured == null ? ReasoningEffort.AUTO : ReasoningEffort.parse(configured);
    }

    private boolean resolveShowThinking() {
        if (showThinking != null) {
            return showThinking;
        }
        String configured = firstNonBlank(
                System.getenv("JFORGE_SHOW_THINKING"),
                System.getenv("JCODE_SHOW_THINKING")
        );
        if (configured == null) {
            return false;
        }
        return switch (configured.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "1", "true", "yes", "on" -> true;
            case "0", "false", "no", "off" -> false;
            default -> throw new IllegalArgumentException(
                    "JFORGE_SHOW_THINKING must be true/false, yes/no, on/off, or 1/0"
            );
        };
    }

    private static ModelClient createModelClient(ModelProvider provider) {
        ModelClient providerClient = switch (provider) {
            case ANTHROPIC -> new AnthropicHttpModelClient(AnthropicConfig.fromEnvironment());
            case OPENAI_COMPATIBLE ->
                    new OpenAiCompatibleModelClient(OpenAiCompatibleConfig.fromEnvironment());
            case DEEPSEEK -> new OpenAiCompatibleModelClient(
                    OpenAiCompatibleConfig.deepSeekFromEnvironment()
            );
        };
        return new RetryingModelClient(providerClient);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private record SessionLaunch(
            StoredSession storedSession,
            ModelProvider provider,
            String model
    ) implements AutoCloseable {
        @Override
        public void close() {
            storedSession.close();
        }
    }
}
