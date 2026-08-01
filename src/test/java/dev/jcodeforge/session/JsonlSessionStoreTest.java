package dev.jcodeforge.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.RedactedThinkingBlock;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.ThinkingBlock;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonlSessionStoreTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void usesTheJCodeForgeStateDirectoryForANewWorkspace() throws IOException {
        JsonlSessionStore store = store();

        assertEquals(
                temporaryDirectory.resolve(".jcodeforge").toRealPath(),
                store.stateDirectory()
        );
    }

    @Test
    void reusesLegacyJCodeStateWithoutMovingAnActiveWorkspace() throws IOException {
        Path legacyState = temporaryDirectory.resolve(".jcode");
        Path legacySessions = legacyState.resolve("sessions");
        Files.createDirectories(legacySessions);
        Files.writeString(
                legacySessions.resolve("legacy.jsonl"),
                "legacy",
                StandardCharsets.UTF_8
        );

        JsonlSessionStore store = store();

        assertEquals(
                legacyState.toRealPath(),
                store.stateDirectory()
        );
        assertTrue(Files.notExists(temporaryDirectory.resolve(".jcodeforge")));
    }

    @Test
    void roundTripsEveryContentBlockAndModelChanges() {
        JsonlSessionStore store = store();
        String sessionId;
        JsonNode input = JsonNodeFactory.instance.objectNode()
                .put("path", "README.md")
                .put("line", 3);
        List<ChatMessage> expected = List.of(
                ChatMessage.userText("你好\nresume"),
                ChatMessage.assistant(List.of(
                        new ThinkingBlock("reasoning", "signature"),
                        new RedactedThinkingBlock("opaque"),
                        new TextBlock(""),
                        new ToolCallBlock("tool-1", "read_file", input)
                )),
                ChatMessage.toolResults(List.of(
                        new ToolResultBlock("tool-1", "", false)
                ))
        );

        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            for (ChatMessage message : expected) {
                created.journal().appendMessage(message);
            }
            created.journal().modelChanged("model-b");
        }

        try (StoredSession resumed = store.resume(sessionId)) {
            assertTrue(resumed.resumed());
            assertEquals("anthropic", resumed.state().provider());
            assertEquals("model-b", resumed.state().model());
            assertEquals(expected, resumed.state().history());
        }
    }

    @Test
    void clearEventRemovesEarlierHistoryDuringReplay() {
        JsonlSessionStore store = store();
        String sessionId;
        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            created.journal().appendMessage(ChatMessage.userText("discard me"));
            created.journal().cleared();
            created.journal().appendMessage(ChatMessage.userText("keep me"));
        }

        try (StoredSession resumed = store.resume(sessionId)) {
            assertEquals(List.of(ChatMessage.userText("keep me")), resumed.state().history());
        }
    }

    @Test
    void roundTripsQueuedPromptEditsOrderAndRemovalWithoutAddingChatHistory() {
        JsonlSessionStore store = store();
        String sessionId;
        QueuedPrompt first = new QueuedPrompt(
                "queue-1",
                "run tests",
                Instant.parse("2026-08-01T01:00:00Z")
        );
        QueuedPrompt second = new QueuedPrompt(
                "queue-2",
                "write docs",
                Instant.parse("2026-08-01T01:01:00Z")
        );

        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            created.journal().queuedPromptAdded(first);
            created.journal().queuedPromptAdded(second);
            created.journal().queuedPromptUpdated(first.withText("run all tests"));
            created.journal().queuedPromptsReordered(List.of("queue-2", "queue-1"));
            created.journal().queuedPromptRemoved("queue-2");
        }

        try (StoredSession resumed = store.resume(sessionId)) {
            assertEquals(List.of(first.withText("run all tests")), resumed.state().queuedPrompts());
            assertTrue(resumed.state().history().isEmpty());
        }
    }

    @Test
    void startingAQueuedPromptAtomicallyMovesItIntoConversationHistory() {
        JsonlSessionStore store = store();
        String sessionId;
        QueuedPrompt prompt = new QueuedPrompt(
                "queue-start",
                "continue with tests",
                Instant.parse("2026-08-01T02:00:00Z")
        );

        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            created.journal().queuedPromptAdded(prompt);
            created.journal().queuedPromptStarted(prompt);
        }

        try (StoredSession resumed = store.resume(sessionId)) {
            assertTrue(resumed.state().queuedPrompts().isEmpty());
            assertEquals(List.of(ChatMessage.userText("continue with tests")), resumed.state().history());
        }
    }

    @Test
    void truncatesAnIncompleteFinalEventBeforeAppendingMore() throws IOException {
        JsonlSessionStore store = store();
        String sessionId;
        Path transcript;
        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            transcript = created.state().transcript();
            created.journal().appendMessage(ChatMessage.userText("survives"));
        }
        Files.writeString(
                transcript,
                "{\"version\":1,\"type\":\"message\"",
                StandardCharsets.UTF_8,
                StandardOpenOption.APPEND
        );

        try (StoredSession resumed = store.resume(sessionId)) {
            assertEquals(List.of(ChatMessage.userText("survives")), resumed.state().history());
            resumed.journal().appendMessage(ChatMessage.userText("after repair"));
        }

        try (StoredSession resumedAgain = store.resume(sessionId)) {
            assertEquals(
                    List.of(
                            ChatMessage.userText("survives"),
                            ChatMessage.userText("after repair")
                    ),
                    resumedAgain.state().history()
            );
        }
    }

    @Test
    void terminatesACompleteFinalEventThatLostItsNewline() throws IOException {
        JsonlSessionStore store = store();
        String sessionId;
        Path transcript;
        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            transcript = created.state().transcript();
            created.journal().appendMessage(ChatMessage.userText("first"));
        }
        String content = Files.readString(transcript, StandardCharsets.UTF_8);
        Files.writeString(
                transcript,
                content.substring(0, content.length() - 1),
                StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING
        );

        try (StoredSession resumed = store.resume(sessionId)) {
            resumed.journal().appendMessage(ChatMessage.userText("second"));
        }
        try (StoredSession resumedAgain = store.resume(sessionId)) {
            assertEquals(
                    List.of(ChatMessage.userText("first"), ChatMessage.userText("second")),
                    resumedAgain.state().history()
            );
        }
    }

    @Test
    void recordsInterruptedToolCallsAsUnknownInsteadOfReplayingThem() {
        JsonlSessionStore store = store();
        String sessionId;
        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            created.journal().appendMessage(ChatMessage.assistant(List.of(
                    new ToolCallBlock(
                            "tool-1",
                            "bash",
                            JsonNodeFactory.instance.objectNode().put("command", "touch marker")
                    )
            )));
        }

        try (StoredSession resumed = store.resume(sessionId)) {
            assertEquals(2, resumed.state().history().size());
            ToolResultBlock recovery = assertInstanceOf(
                    ToolResultBlock.class,
                    resumed.state().history().get(1).content().get(0)
            );
            assertEquals("tool-1", recovery.toolUseId());
            assertTrue(recovery.error());
            assertTrue(recovery.content().contains("inspect state before retrying"));
        }

        try (StoredSession resumedAgain = store.resume(sessionId)) {
            assertEquals(2, resumedAgain.state().history().size());
        }
    }

    @Test
    void preventsTraversalAndConcurrentResume() {
        JsonlSessionStore store = store();
        assertThrows(SessionStoreException.class, () -> store.resume("../outside"));

        try (StoredSession created = store.start("anthropic", "model-a")) {
            SessionStoreException failure = assertThrows(
                    SessionStoreException.class,
                    () -> store.resume(created.state().id())
            );
            assertTrue(failure.getMessage().contains("already open"));
        }
    }

    @Test
    void deleteRejectsTraversalAndAnOpenTranscriptThenSucceedsAfterClose() {
        JsonlSessionStore store = store();
        assertThrows(SessionStoreException.class, () -> store.delete("../outside"));

        StoredSession created = store.start("anthropic", "model-a");
        String sessionId = created.state().id();
        Path transcript = created.state().transcript();
        SessionStoreException locked = assertThrows(
                SessionStoreException.class,
                () -> store.delete(sessionId)
        );
        assertTrue(locked.getMessage().contains("already open"));
        assertTrue(Files.isRegularFile(transcript));

        created.close();
        assertTrue(store.delete(sessionId));
        assertTrue(Files.notExists(transcript));
    }

    @Test
    void rejectsCorruptionBeforeTheFinalLine() throws IOException {
        JsonlSessionStore store = store();
        String sessionId;
        Path transcript;
        try (StoredSession created = store.start("anthropic", "model-a")) {
            sessionId = created.state().id();
            transcript = created.state().transcript();
        }
        Files.writeString(
                transcript,
                "{broken}\n"
                        + "{\"version\":1,\"type\":\"cleared\","
                        + "\"timestamp\":\"2026-07-31T00:00:00Z\"}\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.APPEND
        );

        assertThrows(SessionStoreException.class, () -> store.resume(sessionId));
    }

    private JsonlSessionStore store() {
        return new JsonlSessionStore(
                new Workspace(temporaryDirectory),
                new ObjectMapper(),
                java.time.Clock.systemUTC()
        );
    }
}
