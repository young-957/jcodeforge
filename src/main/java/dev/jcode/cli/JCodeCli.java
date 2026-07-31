package dev.jcode.cli;

import dev.jcode.agent.AgentConfig;
import dev.jcode.agent.AgentRunResult;
import dev.jcode.agent.AgentSession;
import dev.jcode.agent.ProjectInstructionLoader;
import dev.jcode.agent.SystemPromptFactory;
import dev.jcode.cli.command.ClearCommand;
import dev.jcode.cli.command.CommandContext;
import dev.jcode.cli.command.CommandDisposition;
import dev.jcode.cli.command.ExitCommand;
import dev.jcode.cli.command.HelpCommand;
import dev.jcode.cli.command.ModelCommand;
import dev.jcode.cli.command.RetryCommand;
import dev.jcode.cli.command.SessionCommand;
import dev.jcode.cli.command.SlashCommandRegistry;
import dev.jcode.model.CachingModelCatalog;
import dev.jcode.model.ModelCatalog;
import dev.jcode.model.ModelClient;
import dev.jcode.model.ModelException;
import dev.jcode.model.RetryingModelClient;
import dev.jcode.model.StopReason;
import dev.jcode.permission.ModePermissionPolicy;
import dev.jcode.permission.PermissionMode;
import dev.jcode.permission.PermissionPrompter;
import dev.jcode.process.ProcessRunner;
import dev.jcode.provider.ModelProvider;
import dev.jcode.provider.anthropic.AnthropicConfig;
import dev.jcode.provider.anthropic.AnthropicHttpModelClient;
import dev.jcode.provider.openai.OpenAiCompatibleConfig;
import dev.jcode.provider.openai.OpenAiCompatibleModelClient;
import dev.jcode.session.JsonlSessionStore;
import dev.jcode.session.SessionState;
import dev.jcode.session.SessionStoreException;
import dev.jcode.session.StoredSession;
import dev.jcode.tools.ToolContext;
import dev.jcode.tools.ToolRegistry;
import dev.jcode.tools.builtin.BashTool;
import dev.jcode.tools.builtin.EditFileTool;
import dev.jcode.tools.builtin.GlobTool;
import dev.jcode.tools.builtin.GrepTool;
import dev.jcode.tools.builtin.ReadFileTool;
import dev.jcode.tools.builtin.WriteFileTool;
import dev.jcode.workspace.ReadLedger;
import dev.jcode.workspace.Workspace;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;

@Command(
        name = "jcode",
        description = "An educational Java coding-agent harness.",
        mixinStandardHelpOptions = true,
        version = "JCode 0.1.0-SNAPSHOT"
)
public final class JCodeCli implements Callable<Integer> {
    @Option(
            names = {"-m", "--model"},
            description = "Model ID. Defaults to the JCODE_MODEL environment variable."
    )
    private String model;

    @Option(
            names = "--provider",
            description = "Model protocol: anthropic or openai. Defaults to JCODE_PROVIDER or anthropic.",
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
        int exitCode = new CommandLine(new JCodeCli()).execute(args);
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
            Workspace workspace = new Workspace(workspacePath);
            JsonlSessionStore sessionStore = new JsonlSessionStore(workspace);
            boolean interactive = printPrompt == null;
            Path historyFile = workspace.root().resolve(".jcode/history");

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
                AgentSession session = new AgentSession(
                        new AgentConfig(launch.model(), maxTokens, maxTurns, systemPrompt),
                        modelClient,
                        tools,
                        toolContext,
                        new ModePermissionPolicy(permissionMode),
                        prompter,
                        new TerminalAgentEvents(terminal, debug),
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
                        sessionState,
                        launch.storedSession().resumed()
                );
            }
        } catch (IllegalArgumentException
                 | IllegalStateException
                 | ModelException
                 | SessionStoreException e) {
            System.err.println("JCode error: " + e.getMessage());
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
            SessionState sessionState,
            boolean resumed
    ) {
        SlashCommandRegistry commands = createSlashCommands(sessionState, resumed);
        CommandContext commandContext = new CommandContext(session, terminal, modelCatalog);
        terminal.println("JCode 0.1.0 — Java coding-agent learning project");
        terminal.println("Workspace: " + workspace.root());
        terminal.println(
                "Model: " + resolvedModel + " | provider: " + resolvedProvider.cliValue()
                        + " | permissions: " + permissionMode.cliValue()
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
            String line = terminal.readLine("\njcode> ");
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
        String resolvedModel = firstNonBlank(model, System.getenv("JCODE_MODEL"));
        if (resolvedModel == null) {
            throw new IllegalArgumentException(
                    "Missing model. Pass --model or set JCODE_MODEL."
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
        String configured = System.getenv("JCODE_PROVIDER");
        if (configured != null && !configured.isBlank()) {
            return ModelProvider.parse(configured);
        }
        return resumedProvider == null
                ? ModelProvider.ANTHROPIC
                : ModelProvider.parse(resumedProvider);
    }

    private static ModelClient createModelClient(ModelProvider provider) {
        ModelClient providerClient = switch (provider) {
            case ANTHROPIC -> new AnthropicHttpModelClient(AnthropicConfig.fromEnvironment());
            case OPENAI_COMPATIBLE ->
                    new OpenAiCompatibleModelClient(OpenAiCompatibleConfig.fromEnvironment());
        };
        return new RetryingModelClient(providerClient);
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        if (second != null && !second.isBlank()) {
            return second;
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
