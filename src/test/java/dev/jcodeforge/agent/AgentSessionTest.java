package dev.jcodeforge.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ContentBlock;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelException;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelResponse;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.TokenUsage;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.permission.ModePermissionPolicy;
import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.session.SessionJournal;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRegistry;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSessionTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void executesToolCallsAndFeedsResultsBackToTheModel() {
        JsonNode input = JsonNodeFactory.instance.objectNode().put("value", "hello");
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(
                                new TextBlock("I will inspect it.\n"),
                                new ToolCallBlock("tool-1", "echo", input)
                        ),
                        StopReason.TOOL_USE,
                        new TokenUsage(10, 4)
                ),
                new ModelResponse(
                        List.of(new TextBlock("Inspection complete.")),
                        StopReason.END_TURN,
                        new TokenUsage(20, 3)
                )
        ));
        AtomicInteger executions = new AtomicInteger();
        ToolRegistry tools = new ToolRegistry().register(new EchoTool(executions));

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("test-model", 1_000, 5, "system"),
                    model,
                    tools,
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    AgentEventListener.noop()
            );

            AgentRunResult result = session.submit("inspect");

            assertEquals("Inspection complete.", result.finalText());
            assertEquals(StopReason.END_TURN, result.stopReason());
            assertEquals(2, result.turns());
            assertEquals(new TokenUsage(30, 7), result.usage());
            assertEquals(1, executions.get());
            assertEquals(2, model.requests.size());

            List<ChatMessage> history = session.history();
            assertEquals(4, history.size());
            ContentBlock resultBlock = history.get(2).content().get(0);
            ToolResultBlock toolResult = assertInstanceOf(ToolResultBlock.class, resultBlock);
            assertEquals("tool-1", toolResult.toolUseId());
            assertEquals("echo:hello", toolResult.content());
            assertFalse(toolResult.error());
        }
    }

    @Test
    void deniedToolIsReportedWithoutExecutingIt() {
        JsonNode input = JsonNodeFactory.instance.objectNode().put("command", "touch forbidden");
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new ToolCallBlock("tool-1", "dangerous", input)),
                        StopReason.TOOL_USE,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new TextBlock("I could not run it.")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));
        AtomicInteger executions = new AtomicInteger();
        ToolRegistry tools = new ToolRegistry().register(new DangerousTool(executions));

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("test-model", 1_000, 5, "system"),
                    model,
                    tools,
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.PLAN),
                    (tool, toolInput) -> PermissionResponse.ALLOW_ONCE,
                    AgentEventListener.noop()
            );

            session.submit("run it");

            assertEquals(0, executions.get());
            ToolResultBlock result = assertInstanceOf(
                    ToolResultBlock.class,
                    session.history().get(2).content().get(0)
            );
            assertTrue(result.error());
            assertTrue(result.content().contains("Permission denied"));
        }
    }

    @Test
    void denyingOnceLetsTheModelContinueButDoesNotExecuteTheTool() {
        JsonNode input = JsonNodeFactory.instance.objectNode().put("command", "ls");
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new ToolCallBlock("tool-1", "dangerous", input)),
                        StopReason.TOOL_USE,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new TextBlock("I used another approach.")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));
        AtomicInteger executions = new AtomicInteger();

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("test-model", 1_000, 5, "system"),
                    model,
                    new ToolRegistry().register(new DangerousTool(executions)),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    (tool, toolInput) -> PermissionResponse.DENY_ONCE,
                    AgentEventListener.noop()
            );

            AgentRunResult result = session.submit("inspect");

            assertEquals(StopReason.END_TURN, result.stopReason());
            assertEquals(2, model.requests.size());
            assertEquals(0, executions.get());
            ToolResultBlock denied = assertInstanceOf(
                    ToolResultBlock.class,
                    session.history().get(2).content().get(0)
            );
            assertTrue(denied.content().contains("tool call only"));
        }
    }

    @Test
    void allowsTheSameToolWithoutRepromptingForTheRestOfTheProcess() {
        JsonNode input = JsonNodeFactory.instance.objectNode().put("command", "safe test");
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new ToolCallBlock("tool-1", "dangerous", input)),
                        StopReason.TOOL_USE,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new ToolCallBlock("tool-2", "dangerous", input)),
                        StopReason.TOOL_USE,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new TextBlock("done")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));
        AtomicInteger prompts = new AtomicInteger();
        AtomicInteger executions = new AtomicInteger();

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("test-model", 1_000, 5, "system"),
                    model,
                    new ToolRegistry().register(new DangerousTool(executions)),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    (tool, toolInput) -> {
                        prompts.incrementAndGet();
                        return PermissionResponse.ALLOW_FOR_SESSION;
                    },
                    AgentEventListener.noop()
            );

            AgentRunResult result = session.submit("run twice");

            assertEquals(StopReason.END_TURN, result.stopReason());
            assertEquals(1, prompts.get());
            assertEquals(2, executions.get());
        }
    }

    @Test
    void switchesModelWithoutDiscardingConversationHistory() {
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new TextBlock("first")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new TextBlock("second")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("model-a", 1_000, 5, "system"),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    AgentEventListener.noop()
            );

            session.submit("first turn");
            session.switchModel("model-b");
            session.submit("second turn");

            assertEquals("model-b", session.model());
            assertEquals("model-a", model.requests.get(0).model());
            assertEquals("model-b", model.requests.get(1).model());
            assertEquals(4, session.history().size());
        }
    }

    @Test
    void changesReasoningEffortForTheNextRequestWithoutDiscardingHistory() {
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new TextBlock("first")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                ),
                new ModelResponse(
                        List.of(new TextBlock("second")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig(
                            "model-a",
                            1_000,
                            5,
                            "system",
                            ReasoningEffort.LOW
                    ),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    AgentEventListener.noop()
            );

            session.submit("first turn");
            session.switchReasoningEffort(ReasoningEffort.HIGH);
            session.submit("second turn");

            assertEquals(ReasoningEffort.HIGH, session.reasoningEffort());
            assertEquals(ReasoningEffort.LOW, model.requests.get(0).reasoningEffort());
            assertEquals(ReasoningEffort.HIGH, model.requests.get(1).reasoningEffort());
            assertEquals(4, session.history().size());
        }
    }

    @Test
    void appendsProviderNeutralEventsAndCanStartFromRestoredHistory() {
        QueueModelClient model = new QueueModelClient(List.of(
                new ModelResponse(
                        List.of(new TextBlock("continued")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                )
        ));
        RecordingJournal journal = new RecordingJournal();

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("model-a", 1_000, 5, "system"),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    AgentEventListener.noop(),
                    List.of(
                            ChatMessage.userText("restored"),
                            ChatMessage.assistant(List.of(new TextBlock("restored answer")))
                    ),
                    journal
            );

            assertEquals(2, session.messageCount());
            session.submit("next");
            session.switchModel("model-b");
            session.clear();

            assertEquals(
                    List.of("message:user", "message:assistant", "model:model-b", "cleared"),
                    journal.events
            );
            assertEquals(0, session.messageCount());
            assertEquals(3, model.requests.get(0).messages().size());
        }
    }

    @Test
    void retriesAPendingTurnWithoutAppendingTheUserInputTwice() {
        RecordingJournal journal = new RecordingJournal();
        AtomicInteger requests = new AtomicInteger();
        ModelClient model = request -> {
            if (requests.getAndIncrement() == 0) {
                throw new ModelException("temporary failure");
            }
            return new ModelResponse(
                    List.of(new TextBlock("recovered")),
                    StopReason.END_TURN,
                    TokenUsage.EMPTY
            );
        };

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("model-a", 1_000, 5, "system"),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    AgentEventListener.noop(),
                    List.of(),
                    journal
            );

            assertThrows(ModelException.class, () -> session.submit("unstable turn"));
            assertTrue(session.hasPendingTurn());
            assertEquals(1, session.history().size());
            assertThrows(ModelException.class, () -> session.submit("duplicate"));

            AgentRunResult result = session.retry();

            assertEquals("recovered", result.finalText());
            assertFalse(session.hasPendingTurn());
            assertEquals(2, session.history().size());
            assertEquals(2, requests.get());
            assertEquals(List.of("message:user", "message:assistant"), journal.events);
        }
    }

    @Test
    void appliesSteerAtAStableBoundaryAndContinuesTheSameRun() throws Exception {
        CountDownLatch firstRequestStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstResponse = new CountDownLatch(1);
        List<ModelRequest> requests = new ArrayList<>();
        List<SteeringPrompt> applied = new ArrayList<>();
        AtomicInteger call = new AtomicInteger();
        ModelClient model = new ModelClient() {
            @Override
            public ModelResponse complete(ModelRequest request) {
                throw new AssertionError("stream entry point expected");
            }

            @Override
            public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
                requests.add(request);
                if (call.incrementAndGet() == 1) {
                    firstRequestStarted.countDown();
                    try {
                        assertTrue(releaseFirstResponse.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ModelException("test interrupted", e);
                    }
                    return new ModelResponse(
                            List.of(new TextBlock("initial answer")),
                            StopReason.END_TURN,
                            TokenUsage.EMPTY
                    );
                }
                return new ModelResponse(
                        List.of(new TextBlock("corrected answer")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                );
            }
        };
        AgentEventListener events = new AgentEventListener() {
            @Override
            public void onSteerApplied(SteeringPrompt prompt) {
                applied.add(prompt);
            }
        };

        try (ProcessRunner runner = new ProcessRunner();
             ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("model-a", 1_000, 5, "system"),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    events
            );

            assertFalse(session.offerSteer(new SteeringPrompt("too-early", "not running")));
            Future<AgentRunResult> running = executor.submit(() -> session.submit("start"));
            assertTrue(firstRequestStarted.await(5, TimeUnit.SECONDS));
            SteeringPrompt steer = new SteeringPrompt("steer-1", "focus on the parser");
            assertTrue(session.offerSteer(steer));
            releaseFirstResponse.countDown();

            AgentRunResult result = running.get(5, TimeUnit.SECONDS);

            assertEquals("corrected answer", result.finalText());
            assertEquals(2, requests.size());
            assertEquals(3, requests.get(1).messages().size());
            ChatMessage correction = requests.get(1).messages().get(2);
            assertEquals("focus on the parser", ((TextBlock) correction.content().get(0)).text());
            assertEquals(List.of(steer), applied);
            assertFalse(session.offerSteer(new SteeringPrompt("too-late", "already done")));
        }
    }

    @Test
    void forwardsStreamingDeltasAndCompletesTheRenderedLineOnce() {
        StringBuilder streamed = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        AtomicInteger completed = new AtomicInteger();
        ModelClient model = new ModelClient() {
            @Override
            public ModelResponse complete(ModelRequest request) {
                throw new AssertionError("The agent should use the streaming entry point");
            }

            @Override
            public ModelResponse stream(
                    ModelRequest request,
                    ModelStreamListener listener
            ) {
                listener.onThinkingDelta("先想");
                listener.onTextDelta("你");
                listener.onTextDelta("好");
                return new ModelResponse(
                        List.of(new TextBlock("你好")),
                        StopReason.END_TURN,
                        TokenUsage.EMPTY
                );
            }
        };
        AgentEventListener events = new AgentEventListener() {
            @Override
            public void onAssistantThinkingDelta(String delta) {
                thinking.append(delta);
            }

            @Override
            public void onAssistantTextDelta(String text) {
                streamed.append(text);
            }

            @Override
            public void onAssistantTextComplete() {
                completed.incrementAndGet();
            }
        };

        try (ProcessRunner runner = new ProcessRunner()) {
            AgentSession session = new AgentSession(
                    new AgentConfig("model-a", 1_000, 5, "system"),
                    model,
                    new ToolRegistry(),
                    context(runner),
                    new ModePermissionPolicy(PermissionMode.DEFAULT),
                    PermissionPrompter.denyAll(),
                    events
            );

            AgentRunResult result = session.submit("stream");

            assertEquals("你好", streamed.toString());
            assertEquals("先想", thinking.toString());
            assertEquals("你好", result.finalText());
            assertEquals(1, completed.get());
        }
    }

    private ToolContext context(ProcessRunner runner) {
        return new ToolContext(
                new Workspace(temporaryDirectory),
                new ReadLedger(),
                runner,
                Duration.ofSeconds(2)
        );
    }

    private static final class QueueModelClient implements ModelClient {
        private final Deque<ModelResponse> responses;
        private final List<ModelRequest> requests = new ArrayList<>();

        private QueueModelClient(List<ModelResponse> responses) {
            this.responses = new ArrayDeque<>(responses);
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            requests.add(request);
            return responses.removeFirst();
        }
    }

    private static final class EchoTool implements Tool {
        private final AtomicInteger executions;
        private final ToolSpec spec;

        private EchoTool(AtomicInteger executions) {
            this.executions = executions;
            var schema = ToolSchemas.objectSchema();
            ToolSchemas.addProperty(schema, "value", ToolSchemas.stringProperty("Value to echo."));
            ToolSchemas.require(schema, "value");
            this.spec = new ToolSpec("echo", "Echo a value.", schema);
        }

        @Override
        public ToolSpec spec() {
            return spec;
        }

        @Override
        public ToolRisk risk() {
            return ToolRisk.READ_ONLY;
        }

        @Override
        public ToolExecutionResult execute(JsonNode input, ToolContext context) {
            executions.incrementAndGet();
            return ToolExecutionResult.success("echo:" + input.path("value").asText());
        }
    }

    private static final class DangerousTool implements Tool {
        private final AtomicInteger executions;
        private final ToolSpec spec = new ToolSpec(
                "dangerous",
                "A dangerous test tool.",
                ToolSchemas.objectSchema()
        );

        private DangerousTool(AtomicInteger executions) {
            this.executions = executions;
        }

        @Override
        public ToolSpec spec() {
            return spec;
        }

        @Override
        public ToolRisk risk() {
            return ToolRisk.PROCESS_EXECUTION;
        }

        @Override
        public ToolExecutionResult execute(JsonNode input, ToolContext context) {
            executions.incrementAndGet();
            return ToolExecutionResult.success("unexpected");
        }
    }

    private static final class RecordingJournal implements SessionJournal {
        private final List<String> events = new ArrayList<>();

        @Override
        public void appendMessage(ChatMessage message) {
            events.add("message:" + message.role().apiValue());
        }

        @Override
        public void modelChanged(String model) {
            events.add("model:" + model);
        }

        @Override
        public void cleared() {
            events.add("cleared");
        }
    }
}
