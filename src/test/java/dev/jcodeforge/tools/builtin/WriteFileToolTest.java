package dev.jcodeforge.tools.builtin;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WriteFileToolTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void createsANewFile() throws IOException {
        try (ProcessRunner runner = new ProcessRunner()) {
            ToolContext context = context(runner);
            var input = JsonNodeFactory.instance.objectNode()
                    .put("path", "new.txt")
                    .put("content", "created\n");

            var result = new WriteFileTool().execute(input, context);

            assertTrue(result.success(), result.output());
            assertEquals("created\n", Files.readString(temporaryDirectory.resolve("new.txt")));
        }
    }

    @Test
    void requiresReadingBeforeOverwriting() throws IOException {
        Path file = Files.writeString(temporaryDirectory.resolve("existing.txt"), "original\n");

        try (ProcessRunner runner = new ProcessRunner()) {
            ToolContext context = context(runner);
            var input = JsonNodeFactory.instance.objectNode()
                    .put("path", "existing.txt")
                    .put("content", "replacement\n");

            var denied = new WriteFileTool().execute(input, context);
            assertFalse(denied.success());
            assertEquals("original\n", Files.readString(file));

            assertTrue(new ReadFileTool().execute(
                    JsonNodeFactory.instance.objectNode().put("path", "existing.txt"),
                    context
            ).success());
            var allowed = new WriteFileTool().execute(input, context);
            assertTrue(allowed.success(), allowed.output());
            assertEquals("replacement\n", Files.readString(file));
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
}

