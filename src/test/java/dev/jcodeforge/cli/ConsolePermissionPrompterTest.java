package dev.jcodeforge.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsolePermissionPrompterTest {
    @Test
    void mapsAllNumberedChoicesAndTreatsEndOfInputAsDenial() {
        StringWriter output = new StringWriter();
        TerminalIO terminal = new TerminalIO(
                new BufferedReader(new StringReader("1\n2\n3\n")),
                new PrintWriter(output, true)
        );
        ConsolePermissionPrompter prompter = new ConsolePermissionPrompter(terminal);
        Tool tool = new TestTool();
        JsonNode input = JsonNodeFactory.instance.objectNode();

        assertEquals(PermissionResponse.ALLOW_ONCE, prompter.request(tool, input));
        assertEquals(PermissionResponse.ALLOW_FOR_SESSION, prompter.request(tool, input));
        assertEquals(PermissionResponse.DENY_ONCE, prompter.request(tool, input));
        assertEquals(PermissionResponse.DENY_ONCE, prompter.request(tool, input));
        assertTrue(output.toString().contains("the agent may try another approach"));
    }

    private static final class TestTool implements Tool {
        private final ToolSpec spec = new ToolSpec(
                "bash",
                "Run a command",
                ToolSchemas.objectSchema()
        );

        @Override
        public ToolSpec spec() {
            return spec;
        }

        @Override
        public ToolRisk risk() {
            return ToolRisk.PROCESS_EXECUTION;
        }

        @Override
        public ToolExecutionResult execute(JsonNode input, ToolContext context) {
            throw new AssertionError("The prompt test must not execute a tool");
        }
    }
}
