package dev.jcodeforge.tools.builtin;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditFileToolTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void requiresAReadBeforeEditing() throws IOException {
        Path file = temporaryDirectory.resolve("Example.java");
        Files.writeString(file, "class Example {}\n", StandardCharsets.UTF_8);

        try (ProcessRunner runner = new ProcessRunner()) {
            ToolContext context = context(runner);
            var input = JsonNodeFactory.instance.objectNode()
                    .put("path", "Example.java")
                    .put("old_text", "Example")
                    .put("new_text", "Renamed");

            var result = new EditFileTool().execute(input, context);

            assertFalse(result.success());
            assertTrue(result.output().contains("read_file must read it first"));
            assertEquals("class Example {}\n", Files.readString(file));
        }
    }

    @Test
    void editsTheExactVersionThatWasRead() throws IOException {
        Path file = temporaryDirectory.resolve("Example.java");
        Files.writeString(file, "class Example {}\n", StandardCharsets.UTF_8);

        try (ProcessRunner runner = new ProcessRunner()) {
            ToolContext context = context(runner);
            var readInput = JsonNodeFactory.instance.objectNode().put("path", "Example.java");
            assertTrue(new ReadFileTool().execute(readInput, context).success());

            var editInput = JsonNodeFactory.instance.objectNode()
                    .put("path", "Example.java")
                    .put("old_text", "Example")
                    .put("new_text", "Renamed");
            var result = new EditFileTool().execute(editInput, context);

            assertTrue(result.success(), result.output());
            assertEquals("class Renamed {}\n", Files.readString(file));
        }
    }

    @Test
    void refusesToOverwriteAnExternalChange() throws IOException {
        Path file = temporaryDirectory.resolve("Example.java");
        Files.writeString(file, "class Example {}\n", StandardCharsets.UTF_8);

        try (ProcessRunner runner = new ProcessRunner()) {
            ToolContext context = context(runner);
            var readInput = JsonNodeFactory.instance.objectNode().put("path", "Example.java");
            assertTrue(new ReadFileTool().execute(readInput, context).success());
            Files.writeString(file, "class UserChanged {}\n", StandardCharsets.UTF_8);

            var editInput = JsonNodeFactory.instance.objectNode()
                    .put("path", "Example.java")
                    .put("old_text", "Example")
                    .put("new_text", "Renamed");
            var result = new EditFileTool().execute(editInput, context);

            assertFalse(result.success());
            assertTrue(result.output().contains("changed after it was read"));
            assertEquals("class UserChanged {}\n", Files.readString(file));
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

