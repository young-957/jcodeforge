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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ReadFileTool implements Tool {
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LINE_CHARS = 2_000;
    private static final ToolSpec SPEC = createSpec();

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.READ_ONLY;
    }

    @Override
    public ToolExecutionResult execute(JsonNode input, ToolContext context) {
        try {
            String userPath = JsonInputs.requiredText(input, "path");
            int offset = JsonInputs.optionalInt(input, "offset", 1, 1, Integer.MAX_VALUE);
            int limit = JsonInputs.optionalInt(input, "limit", 200, 1, 2_000);
            Path path = context.workspace().resolveExistingFile(userPath);

            long size = Files.size(path);
            if (size > MAX_FILE_BYTES) {
                return ToolExecutionResult.error(
                        "File is too large to read safely (" + size + " bytes; limit "
                                + MAX_FILE_BYTES + "): " + context.workspace().display(path)
                );
            }

            byte[] bytes = Files.readAllBytes(path);
            String text = decodeUtf8(bytes);
            context.readLedger().record(path, bytes);

            String[] lines = text.split("\\R", -1);
            if (offset > lines.length) {
                return ToolExecutionResult.success(
                        "File: " + context.workspace().display(path) + "\n"
                                + "Requested line " + offset + " but the file has " + lines.length + " lines."
                );
            }

            int endExclusive = Math.min(lines.length, offset - 1 + limit);
            StringBuilder output = new StringBuilder();
            output.append("File: ")
                    .append(context.workspace().display(path))
                    .append(" (lines ")
                    .append(offset)
                    .append('-')
                    .append(endExclusive)
                    .append(" of ")
                    .append(lines.length)
                    .append(")\n");
            for (int index = offset - 1; index < endExclusive; index++) {
                String line = lines[index];
                if (line.length() > MAX_LINE_CHARS) {
                    line = line.substring(0, MAX_LINE_CHARS) + "… [line truncated]";
                }
                output.append(index + 1).append(" | ").append(line).append('\n');
            }
            if (endExclusive < lines.length) {
                output.append("… ").append(lines.length - endExclusive).append(" more lines\n");
            }
            return ToolExecutionResult.success(output.toString());
        } catch (IllegalArgumentException | IOException e) {
            return ToolExecutionResult.error(e.getMessage());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Read " + input.path("path").asText("<missing path>");
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("File is not valid UTF-8 or appears to be binary");
        }
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "path", ToolSchemas.stringProperty(
                "File path relative to the workspace. Read a file before attempting to edit it."
        ));
        ToolSchemas.addProperty(schema, "offset", ToolSchemas.integerProperty(
                "Optional 1-based first line to return.", 1, Integer.MAX_VALUE
        ));
        ToolSchemas.addProperty(schema, "limit", ToolSchemas.integerProperty(
                "Optional maximum number of lines to return.", 1, 2_000
        ));
        ToolSchemas.require(schema, "path");
        return new ToolSpec(
                "read_file",
                "Read a UTF-8 text file with line numbers. Paths are confined to the workspace.",
                schema
        );
    }
}

