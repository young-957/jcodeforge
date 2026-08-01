package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ModelCatalog;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelDescriptor;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelResponse;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.TokenUsage;
import dev.jcodeforge.model.ToolCallBlock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives {@link BridgeHost} over piped stdin/stdout with a stub model and
 * asserts the Phase 0 acceptance path: initialize -> session.create ->
 * prompt.submit -> stream.text.delta -> permission.requested -> respond ->
 * tool.completed -> assistant.message.completed -> state completed.
 */
class BridgeHostContractTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final BridgeCodec CODEC = new BridgeCodec();

    @TempDir
    Path workspace;

    private Harness harness;

    @AfterEach
    void tearDown() throws Exception {
        if (harness != null) {
            harness.stop();
        }
    }

    @Test
    void endToEndPromptStreamingPermissionAndCompletion() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();

        harness.send(BridgeProtocol.REQ_INITIALIZE, "r1", initializePayload());
        BridgeEnvelope init = harness.next();
        assertEquals(BridgeProtocol.EV_RESULT, init.type());
        assertEquals(BridgeProtocol.PROTOCOL_VERSION,
                init.payload().path("protocolVersion").asText());

        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "r2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        assertEquals(BridgeProtocol.EV_RESULT, harness.next().type());

        harness.send(BridgeProtocol.REQ_SESSION_CREATE, "r3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope created = harness.next();
        assertEquals(BridgeProtocol.EV_RESULT, created.type());
        String sessionId = created.payload().path(BridgeProtocol.FIELD_SESSION_ID).asText();
        assertTrue(sessionId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,95}"));

        harness.send(BridgeProtocol.REQ_PROMPT_SUBMIT, "r4",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_TEXT, "run echo"));

        List<BridgeEnvelope> events = new ArrayList<>();
        String permissionId = null;
        while (permissionId == null) {
            BridgeEnvelope ev = harness.next();
            events.add(ev);
            if (BridgeProtocol.EV_PERMISSION_REQUESTED.equals(ev.type())) {
                permissionId = ev.payload().path(BridgeProtocol.FIELD_PERMISSION_ID).asText();
            }
        }
        assertNotNull(permissionId, "expected a permission.requested event");

        List<String> beforeTypes = nonResultTypes(events);
        assertTrue(beforeTypes.contains(BridgeProtocol.EV_STREAM_TEXT_DELTA),
                "expected streamed text before permission: " + beforeTypes);
        assertTrue(beforeTypes.contains(BridgeProtocol.EV_SESSION_STATE_CHANGED),
                "expected a state change to running: " + beforeTypes);
        // The tool risk for bash is process_execution -> ASK in default mode.
        assertEquals("process_execution",
                events.stream().filter(e -> BridgeProtocol.EV_PERMISSION_REQUESTED.equals(e.type()))
                        .findFirst().orElseThrow().payload().path("tool").path("risk").asText());

        harness.send(BridgeProtocol.REQ_PERMISSION_RESPOND, "r5",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_PERMISSION_ID, permissionId)
                        .put(BridgeProtocol.FIELD_RESPONSE, "allow_once"));

        while (true) {
            BridgeEnvelope ev = harness.next();
            events.add(ev);
            if (BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED.equals(ev.type())) {
                break;
            }
            if (BridgeProtocol.EV_ERROR.equals(ev.type())
                    && "error".equals(ev.payload().path("severity").asText("error"))) {
                throw new AssertionError("Unexpected error event: " + ev.payload());
            }
        }

        List<String> types = nonResultTypes(events);
        int firstState = types.indexOf(BridgeProtocol.EV_SESSION_STATE_CHANGED);
        assertTrue(firstState >= 0);
        // First state change should be running.
        // Verify the full expected subsequence is present in order.
        assertSubsequence(types, List.of(
                BridgeProtocol.EV_SESSION_STATE_CHANGED,
                BridgeProtocol.EV_STREAM_TEXT_DELTA,
                BridgeProtocol.EV_PERMISSION_REQUESTED,
                BridgeProtocol.EV_PERMISSION_RESOLVED,
                BridgeProtocol.EV_TOOL_STARTED,
                BridgeProtocol.EV_TOOL_COMPLETED,
                BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED
        ));
        assertTrue(types.stream().anyMatch(BridgeProtocol.EV_TOOL_COMPLETED::equals),
                "expected tool.completed after permission allow");
        assertTrue(types.lastIndexOf(BridgeProtocol.EV_PERMISSION_REQUESTED)
                        < types.indexOf(BridgeProtocol.EV_PERMISSION_RESOLVED),
                "permission.requested must precede permission.resolved");
    }

    @Test
    void queuedPromptWaitsForTheCurrentTurnThenStartsAutomatically() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "q1", initializePayload());
        harness.next();
        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "q2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        harness.next();
        harness.send(BridgeProtocol.REQ_SESSION_CREATE, "q3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope created = harness.next();
        String sessionId = created.payload().path(BridgeProtocol.FIELD_SESSION_ID).asText();

        harness.send(BridgeProtocol.REQ_PROMPT_SUBMIT, "q4",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_TEXT, "first"));

        String permissionId = null;
        List<BridgeEnvelope> events = new ArrayList<>();
        while (permissionId == null) {
            BridgeEnvelope event = harness.next();
            events.add(event);
            if (BridgeProtocol.EV_PERMISSION_REQUESTED.equals(event.type())) {
                permissionId = event.payload().path(BridgeProtocol.FIELD_PERMISSION_ID).asText();
            }
        }

        harness.send(BridgeProtocol.REQ_PROMPT_ENQUEUE, "q5",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_TEXT, "second"));
        BridgeEnvelope enqueueResult = null;
        while (enqueueResult == null) {
            BridgeEnvelope event = harness.next();
            events.add(event);
            if (BridgeProtocol.EV_RESULT.equals(event.type()) && "q5".equals(event.requestId())) {
                enqueueResult = event;
            }
        }
        assertEquals("queue", enqueueResult.payload().path("delivery").asText());
        assertTrue(events.stream().anyMatch(event ->
                BridgeProtocol.EV_PROMPT_QUEUE_CHANGED.equals(event.type())
                        && event.payload().path("prompts").size() == 1));

        harness.send(BridgeProtocol.REQ_PERMISSION_RESPOND, "q6",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_PERMISSION_ID, permissionId)
                        .put(BridgeProtocol.FIELD_RESPONSE, "allow_once"));

        int completed = 0;
        while (completed < 2) {
            BridgeEnvelope event = harness.next();
            events.add(event);
            if (BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED.equals(event.type())) {
                completed++;
            }
        }

        List<String> types = nonResultTypes(events);
        assertEquals(2, types.stream()
                .filter(BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED::equals)
                .count());
        assertTrue(types.contains(BridgeProtocol.EV_PROMPT_DEQUEUED));
        assertTrue(types.indexOf(BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED)
                < types.indexOf(BridgeProtocol.EV_PROMPT_DEQUEUED));
        BridgeEnvelope dequeued = events.stream()
                .filter(event -> BridgeProtocol.EV_PROMPT_DEQUEUED.equals(event.type()))
                .findFirst()
                .orElseThrow();
        assertEquals("second", dequeued.payload().path(BridgeProtocol.FIELD_TEXT).asText());
    }

    @Test
    void modelListReturnsCatalog() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "r1", initializePayload());
        harness.next();

        harness.send(BridgeProtocol.REQ_MODEL_LIST, "r2", obj());
        BridgeEnvelope result = harness.next();
        assertEquals(BridgeProtocol.EV_RESULT, result.type());
        JsonNode models = result.payload().path("models");
        assertTrue(models.isArray() && models.size() >= 1,
                "expected at least one model from the stub catalog");
        assertEquals("stub-model", models.get(0).path("id").asText());
    }

    @Test
    void workspaceIndexesAreAvailableThroughTheBridge() throws Exception {
        java.nio.file.Files.writeString(
                workspace.resolve("README.md"),
                "# indexed\n",
                StandardCharsets.UTF_8
        );
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "i1", initializePayload());
        harness.next();
        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "i2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        harness.next();
        harness.send(BridgeProtocol.REQ_SESSION_CREATE, "i3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope created = harness.next();
        String sessionId = created.payload().path(BridgeProtocol.FIELD_SESSION_ID).asText();

        harness.send(BridgeProtocol.REQ_SESSION_LIST, "i4",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope listed = nextResult("i4");
        assertEquals(sessionId,
                listed.payload().path("sessions").get(0).path("sessionId").asText());

        harness.send(BridgeProtocol.REQ_PROJECT_FILES_LIST, "i5",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1").put("limit", 100));
        BridgeEnvelope files = nextResult("i5");
        assertTrue(java.util.stream.StreamSupport
                        .stream(files.payload().path("files").spliterator(), false)
                        .anyMatch(node -> "README.md".equals(node.asText())),
                "expected README.md in workspace file index: " + files.payload());
    }

    @Test
    void sessionDeleteClosesJournalRemovesTranscriptAndIndexEntry() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "d1", initializePayload());
        harness.next();
        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "d2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        harness.next();
        harness.send(BridgeProtocol.REQ_SESSION_CREATE, "d3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope created = nextResult("d3");
        String sessionId = created.payload().path(BridgeProtocol.FIELD_SESSION_ID).asText();
        Path transcript = workspace.resolve(".jcodeforge/sessions/" + sessionId + ".jsonl");
        assertTrue(java.nio.file.Files.isRegularFile(transcript));

        harness.send(BridgeProtocol.REQ_SESSION_DELETE, "d4",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_SESSION_ID, sessionId));
        BridgeEnvelope deleted = nextResult("d4");
        assertTrue(deleted.payload().path("deleted").asBoolean());
        assertTrue(java.nio.file.Files.notExists(transcript));

        harness.send(BridgeProtocol.REQ_SESSION_LIST, "d5",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope listed = nextResult("d5");
        assertEquals(0, listed.payload().path("sessions").size());
    }

    @Test
    void permissionModeSetUpdatesTheLiveSessionPolicy() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "m1", initializePayload());
        harness.next();
        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "m2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        harness.next();
        harness.send(BridgeProtocol.REQ_SESSION_CREATE, "m3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        String sessionId = nextResult("m3").payload()
                .path(BridgeProtocol.FIELD_SESSION_ID).asText();

        harness.send(BridgeProtocol.REQ_PERMISSION_MODE_SET, "m4",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_PERMISSION_MODE, "bypass"));
        assertTrue(nextResult("m4").payload().path("ok").asBoolean());

        harness.send(BridgeProtocol.REQ_PROMPT_SUBMIT, "m5",
                obj().put(BridgeProtocol.FIELD_SESSION_ID, sessionId)
                        .put(BridgeProtocol.FIELD_TEXT, "run echo without prompting"));
        boolean completed = false;
        boolean requestedPermission = false;
        while (!completed) {
            BridgeEnvelope event = harness.next();
            requestedPermission |= BridgeProtocol.EV_PERMISSION_REQUESTED.equals(event.type());
            completed = BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED.equals(event.type());
        }
        assertFalse(requestedPermission, "bypass mode must not ask for tool approval");
    }

    @Test
    void diffSnapshotReportsWorkingTree() throws Exception {
        java.nio.file.Files.writeString(workspace.resolve("README.md"),
                "# hello\n", StandardCharsets.UTF_8);
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "r1", initializePayload());
        harness.next();
        harness.send(BridgeProtocol.REQ_PROJECT_OPEN, "r2",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1")
                        .put(BridgeProtocol.FIELD_WORKSPACE, workspace.toString()));
        harness.next();

        harness.send(BridgeProtocol.REQ_DIFF_SNAPSHOT, "r3",
                obj().put(BridgeProtocol.FIELD_PROJECT_ID, "p1"));
        BridgeEnvelope result = harness.next();
        assertEquals(BridgeProtocol.EV_RESULT, result.type());
        // A freshly init'd repo or non-repo both yield a payload; just assert it
        // is an object with the expected keys.
        assertTrue(result.payload().has("isRepository") || result.payload().has("files"),
                "diff.snapshot should return a structured payload: " + result.payload());
    }

    @Test
    void diffSnapshotWithoutProjectReturnsAResponseInsteadOfCrashingDispatch() throws Exception {
        harness = new Harness(new StubModelFactory(), workspace);
        harness.start();
        harness.send(BridgeProtocol.REQ_INITIALIZE, "n1", initializePayload());
        harness.next();

        harness.send(BridgeProtocol.REQ_DIFF_SNAPSHOT, "n2", obj());
        BridgeEnvelope result = nextResult("n2");
        assertEquals("no workspace", result.payload().path("error").asText());
    }

    // ---- helpers --------------------------------------------------------

    private static List<String> nonResultTypes(List<BridgeEnvelope> events) {
        return events.stream()
                .filter(e -> !BridgeProtocol.EV_RESULT.equals(e.type()))
                .map(BridgeEnvelope::type)
                .toList();
    }

    private static void assertSubsequence(List<String> actual, List<String> expected) {
        int i = 0;
        for (String type : actual) {
            if (i < expected.size() && type.equals(expected.get(i))) {
                i++;
            }
        }
        assertEquals(expected.size(), i,
                "expected subsequence " + expected + " not found in " + actual);
    }

    private static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }

    private BridgeEnvelope nextResult(String requestId) throws Exception {
        while (true) {
            BridgeEnvelope envelope = harness.next();
            if (BridgeProtocol.EV_RESULT.equals(envelope.type())
                    && requestId.equals(envelope.requestId())) {
                return envelope;
            }
            if (BridgeProtocol.EV_ERROR.equals(envelope.type())
                    && requestId.equals(envelope.requestId())) {
                throw new AssertionError("Unexpected bridge error: " + envelope.payload());
            }
        }
    }

    private static ObjectNode initializePayload() {
        return obj()
                .put(BridgeProtocol.FIELD_PROVIDER, "anthropic")
                .put(BridgeProtocol.FIELD_API_KEY, "stub-key")
                .put(BridgeProtocol.FIELD_MODEL, "stub-model")
                .put(BridgeProtocol.FIELD_BASE_URL, "https://example.test")
                .put(BridgeProtocol.FIELD_AUTH_MODE, "api_key")
                .put(BridgeProtocol.FIELD_REASONING, "auto")
                .put(BridgeProtocol.FIELD_THINKING_VISIBLE, false)
                .put(BridgeProtocol.FIELD_PERMISSION_MODE, "default")
                .put(BridgeProtocol.FIELD_MAX_TURNS, 10)
                .put(BridgeProtocol.FIELD_MAX_TOKENS, 4096);
    }

    // ---- harness + stubs ------------------------------------------------

    private static final class Harness {
        private final PipedInputStream hostIn;
        private final PipedOutputStream testOut;
        private final PipedOutputStream hostOutPipe;
        private final PipedInputStream testIn;
        private final BufferedReader reader;
        private final ExecutorService readExec = Executors.newSingleThreadExecutor();
        private final BridgeHost host;

        Harness(StubModelFactory factory, Path workspace) throws IOException {
            this.hostIn = new PipedInputStream(65536);
            this.testOut = new PipedOutputStream(hostIn);
            this.hostOutPipe = new PipedOutputStream();
            this.testIn = new PipedInputStream(hostOutPipe);
            PrintStream hostOut = new PrintStream(hostOutPipe, true, StandardCharsets.UTF_8);
            this.reader = new BufferedReader(new InputStreamReader(testIn, StandardCharsets.UTF_8));
            this.host = new BridgeHost(factory, hostIn, hostOut);
        }

        void start() {
            Thread.ofVirtual().name("bridge-host-test").start(host::run);
        }

        void send(String type, String requestId, JsonNode payload) throws IOException {
            BridgeEnvelope env = new BridgeEnvelope(
                    BridgeProtocol.PROTOCOL_VERSION,
                    requestId,
                    null,
                    null,
                    null,
                    Instant.now().toString(),
                    type,
                    payload
            );
            testOut.write((CODEC.encode(env) + "\n").getBytes(StandardCharsets.UTF_8));
            testOut.flush();
        }

        BridgeEnvelope next() throws Exception {
            Future<String> future = readExec.submit(() -> {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(14);
                while (true) {
                    try {
                        return reader.readLine();
                    } catch (IOException error) {
                        // PipedInputStream tracks the most recent writer thread.
                        // A Bridge virtual thread may finish while another is
                        // about to write, producing a transient "write end dead"
                        // even though the PrintStream and host remain open.
                        if (!"Write end dead".equals(error.getMessage())
                                || System.nanoTime() >= deadline) {
                            throw error;
                        }
                        Thread.sleep(5);
                    }
                }
            });
            String line = future.get(15, TimeUnit.SECONDS);
            assertNotNull(line, "Bridge host closed stdout before the expected event");
            return CODEC.decode(line);
        }

        void stop() throws IOException {
            try {
                testOut.close();
            } catch (IOException ignored) {
            }
            readExec.shutdownNow();
        }
    }

    private static final class StubModelFactory implements ModelClientFactory {
        @Override
        public ModelClient create(BridgeConfig config) {
            return new StubModelClient();
        }
    }

    private static final class StubModelClient implements ModelClient, ModelCatalog {
        private final AtomicInteger turn = new AtomicInteger();

        @Override
        public ModelResponse complete(ModelRequest request) {
            return stream(request, ModelStreamListener.noop());
        }

        @Override
        public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
            int t = turn.incrementAndGet();
            if (t == 1) {
                listener.onTextDelta("Hel");
                listener.onTextDelta("lo");
                ObjectNode input = MAPPER.createObjectNode().put("command", "echo hello");
                return new ModelResponse(
                        List.of(
                                new TextBlock("Hello"),
                                new ToolCallBlock("call-1", "bash", input)
                        ),
                        StopReason.TOOL_USE,
                        new TokenUsage(10, 5)
                );
            }
            listener.onTextDelta("done");
            return new ModelResponse(
                    List.of(new TextBlock("done")),
                    StopReason.END_TURN,
                    new TokenUsage(20, 3)
            );
        }

        @Override
        public List<ModelDescriptor> listModels() {
            return List.of(new ModelDescriptor("stub-model", "Stub Model", 200_000, 0L));
        }
    }
}
