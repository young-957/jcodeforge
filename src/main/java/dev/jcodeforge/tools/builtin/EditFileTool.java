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

public final class EditFileTool implements Tool {
    private static final int MAX_FILE_BYTES = 5 * 1024 * 1024;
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
            String oldText = JsonInputs.requiredText(input, "old_text");
            String newText = JsonInputs.requiredString(input, "new_text");
            boolean replaceAll = JsonInputs.optionalBoolean(input, "replace_all", false);
            Path path = context.workspace().resolveExistingFile(userPath);

            if (Files.size(path) > MAX_FILE_BYTES) {
                return ToolExecutionResult.error("File is too large to edit safely: " + userPath);
            }
            context.readLedger().requireCurrent(path);
            String current = Files.readString(path, StandardCharsets.UTF_8);
            int occurrences = countOccurrences(current, oldText);
            if (occurrences == 0) {
                return ToolExecutionResult.error(
                        "old_text was not found in " + context.workspace().display(path)
                );
            }
            if (!replaceAll && occurrences != 1) {
                return ToolExecutionResult.error(
                        "old_text occurs " + occurrences + " times; provide a more specific match "
                                + "or set replace_all=true"
                );
            }

            String updated = replaceAll
                    ? current.replace(oldText, newText)
                    : replaceFirstLiteral(current, oldText, newText);
            byte[] updatedBytes = updated.getBytes(StandardCharsets.UTF_8);
            AtomicFileWriter.write(path, updatedBytes);
            context.readLedger().record(path, updatedBytes);
            return ToolExecutionResult.success(
                    "Updated " + context.workspace().display(path) + " ("
                            + (replaceAll ? occurrences : 1) + " replacement"
                            + ((replaceAll ? occurrences : 1) == 1 ? "" : "s") + ")."
            );
        } catch (IllegalArgumentException | IOException e) {
            return ToolExecutionResult.error(e.getMessage());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Edit " + input.path("path").asText("<missing path>");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        int index;
        while ((index = text.indexOf(needle, from)) >= 0) {
            count++;
            from = index + needle.length();
        }
        return count;
    }

    private static String replaceFirstLiteral(String text, String oldText, String newText) {
        int index = text.indexOf(oldText);
        return text.substring(0, index) + newText + text.substring(index + oldText.length());
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "path", ToolSchemas.stringProperty(
                "Existing UTF-8 file relative to the workspace. It must have been read with read_file."
        ));
        ToolSchemas.addProperty(schema, "old_text", ToolSchemas.stringProperty(
                "Exact non-empty text to replace. It must be unique unless replace_all is true."
        ));
        ToolSchemas.addProperty(schema, "new_text", ToolSchemas.stringProperty(
                "Replacement text. Use an empty string to delete old_text."
        ));
        ToolSchemas.addProperty(schema, "replace_all", ToolSchemas.booleanProperty(
                "Replace every exact occurrence instead of requiring a unique match."
        ));
        ToolSchemas.require(schema, "path", "old_text", "new_text");
        return new ToolSpec(
                "edit_file",
                "Apply an exact text replacement atomically. The file must be read first and unchanged since reading.",
                schema
        );
    }
}
