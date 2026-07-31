package dev.jcodeforge.cli;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.tools.Tool;

import java.util.List;
import java.util.Objects;

public final class ConsolePermissionPrompter implements PermissionPrompter {
    private final TerminalIO terminal;

    public ConsolePermissionPrompter(TerminalIO terminal) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
    }

    @Override
    public PermissionResponse request(Tool tool, JsonNode input) {
        terminal.println("");
        terminal.println("Permission required [" + tool.risk() + "]");
        terminal.println("  " + abbreviate(tool.describeAction(input), 800));
        int selected = terminal.select(
                "Choose how JCodeForge should handle this request:",
                List.of(
                        "Allow once",
                        "Always allow " + tool.spec().name() + " until JCodeForge exits",
                        "Deny once — the agent may try another approach"
                ),
                2
        );
        return switch (selected) {
            case 0 -> PermissionResponse.ALLOW_ONCE;
            case 1 -> PermissionResponse.ALLOW_FOR_SESSION;
            default -> PermissionResponse.DENY_ONCE;
        };
    }

    private static String abbreviate(String value, int maximum) {
        return value.length() <= maximum ? value : value.substring(0, maximum) + "…";
    }
}
