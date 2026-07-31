package dev.jcodeforge.tools.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.process.ProcessResult;
import dev.jcodeforge.tools.JsonInputs;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class GrepTool implements Tool {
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
            String pattern = JsonInputs.requiredText(input, "pattern");
            String userPath = JsonInputs.optionalText(input, "path", ".");
            String glob = JsonInputs.optionalText(input, "glob", "");
            int maxResults = JsonInputs.optionalInt(input, "max_results", 100, 1, 1_000);
            var searchRoot = context.workspace().resolveExisting(userPath);

            List<String> command = new ArrayList<>(List.of(
                    "rg", "--line-number", "--column", "--no-heading", "--color=never"
            ));
            if (!glob.isBlank()) {
                command.add("-g");
                command.add(glob);
            }
            command.add("--");
            command.add(pattern);
            command.add(context.workspace().display(searchRoot));

            ProcessResult result = context.processRunner().run(
                    command,
                    context.workspace().root(),
                    Duration.ofSeconds(20),
                    1024 * 1024
            );
            if (result.timedOut()) {
                return ToolExecutionResult.error("Search timed out after 20 seconds");
            }
            if (result.exitCode() == 1) {
                return ToolExecutionResult.success("No matches.");
            }
            if (result.exitCode() != 0) {
                return ToolExecutionResult.error(
                        "ripgrep failed with exit code " + result.exitCode() + ":\n" + result.stderr()
                );
            }

            List<String> lines = Arrays.stream(result.stdout().split("\\R"))
                    .filter(line -> !line.isBlank())
                    .toList();
            int count = Math.min(lines.size(), maxResults);
            StringBuilder output = new StringBuilder();
            for (int index = 0; index < count; index++) {
                output.append(lines.get(index)).append('\n');
            }
            if (lines.size() > maxResults || result.stdoutTruncated()) {
                output.append("… results truncated at ").append(maxResults).append('\n');
            }
            return ToolExecutionResult.success(output.toString());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Search for " + input.path("pattern").asText("<missing pattern>");
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "pattern", ToolSchemas.stringProperty(
                "Regular expression accepted by ripgrep."
        ));
        ToolSchemas.addProperty(schema, "path", ToolSchemas.stringProperty(
                "Optional file or directory relative to the workspace."
        ));
        ToolSchemas.addProperty(schema, "glob", ToolSchemas.stringProperty(
                "Optional ripgrep file glob, for example *.java."
        ));
        ToolSchemas.addProperty(schema, "max_results", ToolSchemas.integerProperty(
                "Maximum matching lines to return.", 1, 1_000
        ));
        ToolSchemas.require(schema, "pattern");
        return new ToolSpec(
                "grep",
                "Search text in workspace files with ripgrep and return file, line, column, and matching text.",
                schema
        );
    }
}

