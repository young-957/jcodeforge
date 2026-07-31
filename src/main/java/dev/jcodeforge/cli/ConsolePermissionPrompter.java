package dev.jcodeforge.cli;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.tools.Tool;

import java.util.Locale;
import java.util.Objects;

public final class ConsolePermissionPrompter implements PermissionPrompter {
    private final TerminalIO terminal;

    public ConsolePermissionPrompter(TerminalIO terminal) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
    }

    @Override
    public boolean approve(Tool tool, JsonNode input) {
        terminal.println("");
        terminal.println("Permission required [" + tool.risk() + "]");
        terminal.println("  " + abbreviate(tool.describeAction(input), 800));
        String answer = terminal.readLineWithoutHistory("Allow once? [y/N] ");
        if (answer == null) {
            return false;
        }
        String normalized = answer.trim().toLowerCase(Locale.ROOT);
        return normalized.equals("y") || normalized.equals("yes");
    }

    private static String abbreviate(String value, int maximum) {
        return value.length() <= maximum ? value : value.substring(0, maximum) + "…";
    }
}
