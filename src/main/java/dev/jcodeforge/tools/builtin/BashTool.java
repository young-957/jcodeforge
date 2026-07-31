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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class BashTool implements Tool {
    private static final int MAX_OUTPUT_BYTES = 512 * 1024;
    private static final ToolSpec SPEC = createSpec();

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.PROCESS_EXECUTION;
    }

    @Override
    public ToolExecutionResult execute(JsonNode input, ToolContext context) {
        try {
            String command = JsonInputs.requiredText(input, "command");
            int defaultSeconds = Math.toIntExact(context.defaultCommandTimeout().toSeconds());
            int timeoutSeconds = JsonInputs.optionalInt(
                    input,
                    "timeout_seconds",
                    defaultSeconds,
                    1,
                    120
            );
            ProcessResult result = context.processRunner().run(
                    shellCommand(command),
                    context.workspace().root(),
                    Duration.ofSeconds(timeoutSeconds),
                    MAX_OUTPUT_BYTES
            );

            StringBuilder output = new StringBuilder();
            if (result.timedOut()) {
                output.append("Command timed out after ").append(timeoutSeconds).append(" seconds.\n");
            } else {
                output.append("Exit code: ").append(result.exitCode()).append('\n');
            }
            if (!result.stdout().isEmpty()) {
                output.append("\nstdout:\n").append(result.stdout());
                if (result.stdoutTruncated()) {
                    output.append("\n[stdout truncated]");
                }
                output.append('\n');
            }
            if (!result.stderr().isEmpty()) {
                output.append("\nstderr:\n").append(result.stderr());
                if (result.stderrTruncated()) {
                    output.append("\n[stderr truncated]");
                }
                output.append('\n');
            }
            if (result.stdout().isEmpty() && result.stderr().isEmpty()) {
                output.append("(no output)\n");
            }
            return result.timedOut()
                    ? ToolExecutionResult.error(output.toString())
                    : ToolExecutionResult.success(output.toString());
        } catch (RuntimeException e) {
            return ToolExecutionResult.error(e.getMessage());
        }
    }

    @Override
    public String describeAction(JsonNode input) {
        return "Run shell command: " + input.path("command").asText("<missing command>");
    }

    private static List<String> shellCommand(String command) {
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return List.of("cmd.exe", "/c", command);
        }
        String configuredShell = System.getenv("SHELL");
        String shell = configuredShell != null
                && Path.of(configuredShell).isAbsolute()
                && Files.isExecutable(Path.of(configuredShell))
                ? configuredShell
                : "/bin/sh";
        return List.of(shell, "-lc", command);
    }

    private static ToolSpec createSpec() {
        ObjectNode schema = ToolSchemas.objectSchema();
        ToolSchemas.addProperty(schema, "command", ToolSchemas.stringProperty(
                "Shell command to run from the workspace root."
        ));
        ToolSchemas.addProperty(schema, "timeout_seconds", ToolSchemas.integerProperty(
                "Optional timeout in seconds.", 1, 120
        ));
        ToolSchemas.require(schema, "command");
        return new ToolSpec(
                "bash",
                "Run a shell command in the workspace. This is a side-effecting tool and is permission-gated.",
                schema
        );
    }
}

