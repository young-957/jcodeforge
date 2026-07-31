package dev.jcode.tools;

import dev.jcode.process.ProcessRunner;
import dev.jcode.workspace.ReadLedger;
import dev.jcode.workspace.Workspace;

import java.time.Duration;
import java.util.Objects;

public record ToolContext(
        Workspace workspace,
        ReadLedger readLedger,
        ProcessRunner processRunner,
        Duration defaultCommandTimeout
) {
    public ToolContext {
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(readLedger, "readLedger");
        Objects.requireNonNull(processRunner, "processRunner");
        Objects.requireNonNull(defaultCommandTimeout, "defaultCommandTimeout");
    }
}

