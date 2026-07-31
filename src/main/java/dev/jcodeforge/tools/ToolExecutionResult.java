package dev.jcodeforge.tools;

import java.util.Objects;

public record ToolExecutionResult(boolean success, String output) {
    public ToolExecutionResult {
        Objects.requireNonNull(output, "output");
    }

    public static ToolExecutionResult success(String output) {
        return new ToolExecutionResult(true, output);
    }

    public static ToolExecutionResult error(String output) {
        return new ToolExecutionResult(false, output);
    }
}

