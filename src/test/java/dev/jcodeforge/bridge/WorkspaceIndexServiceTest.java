package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.session.JsonlSessionStore;
import dev.jcodeforge.session.StoredSession;
import dev.jcodeforge.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceIndexServiceTest {
    @TempDir
    Path root;

    @Test
    void indexesSessionTitlesAndRelevantWorkspaceFiles() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/Main.java"), "class Main {}\n");
        Files.createDirectories(root.resolve("target"));
        Files.writeString(root.resolve("target/generated.txt"), "ignored\n");

        Workspace workspace = new Workspace(root);
        String sessionId;
        try (StoredSession session = new JsonlSessionStore(workspace)
                .start("anthropic", "test-model")) {
            sessionId = session.state().id();
            session.journal().appendMessage(ChatMessage.userText("Explain this project\nplease"));
        }

        WorkspaceIndexService service = new WorkspaceIndexService(new ObjectMapper());
        var sessions = service.sessions(workspace);
        assertEquals(1, sessions.size());
        assertEquals(sessionId, sessions.getFirst().id());
        assertEquals("Explain this project", sessions.getFirst().title());

        var files = service.files(workspace, 6_000);
        assertTrue(files.contains("src/Main.java"));
        assertFalse(files.contains("target/generated.txt"));
        assertTrue(files.stream().noneMatch(path -> path.contains(".jcodeforge")));
    }
}
