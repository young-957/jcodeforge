package dev.jcodeforge.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.tools.JsonInputs;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;
import dev.jcodeforge.workspace.AtomicFileWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WriteFileTool implements Tool {
    private static final int MAX_CONTENT_BYTES = 5 * 1024 * 1024;
    private static final ToolSpec SPEC = createSpec();

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.WORKSPACE_WRITE;
    }

    @Override
    public ToolExecutionResult execute(JsonNode input, ToolContext context) {
        try {
            String userPath = JsonInputs.requiredText(input, "path");
            String content = JsonInputs.requiredString(input, "content");
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_CONTENT_BYTES) {
                return ToolExecutionResult.error(
                        "Content is too large to write safely (" + bytes.length + " bytes)"
                );
            }

            Path path = context.workspace().resolveFileForWrite(userPath);
            boolean existed = Files.exists(path);
            if (existed) {
                context.readLedger().requireCurrent(path);
            }
            AtomicFileWriter.write(path, bytes);
            context.readLedger().record(path, bytes);
            return ToolExecutionResult.success(
                    (existed ? "Rewrote " : "Created ") + context.workspace().display(path)
                            + " (" + bytes.length + " bytes)."
            );
        } catch (IllegalArgumentException | IOException e) {
            return ToolExecutionResult.error(e.getMessage());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Write " + input.path("path").asText("<missing path>");
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "path", ToolSchemas.stringProperty(
                "File path relative to the workspace. The parent directory must already exist."
        ));
        ToolSchemas.addProperty(schema, "content", ToolSchemas.stringProperty(
                "Complete UTF-8 file content."
        ));
        ToolSchemas.require(schema, "path", "content");
        return new ToolSpec(
                "write_file",
                "Create a new text file or rewrite an existing file atomically. Existing files must be read first.",
                schema
        );
    }
}

