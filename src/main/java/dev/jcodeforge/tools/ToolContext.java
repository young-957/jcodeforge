package dev.jcodeforge.tools;

import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;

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

